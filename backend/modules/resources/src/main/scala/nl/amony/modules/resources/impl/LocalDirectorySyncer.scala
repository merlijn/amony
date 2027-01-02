package nl.amony.modules.resources.impl

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

import cats.data.{EitherT, OptionT}
import cats.effect.IO
import fs2.Stream
import fs2.concurrent.SignallingRef

import nl.amony.modules.auth.api.UserId
import nl.amony.modules.resources.api.{
  BucketId,
  LocalDirectoryStorageConfig,
  ResourceAdded,
  ResourceBucketConfig,
  ResourceDeleted,
  ResourceEvent,
  ResourceFileMetaChanged,
  ResourceInfo,
  ResourceModified,
  ResourceMoved,
  ResourceMovedAndModified,
  ResourcePath,
  VideoProperties,
  Visibility
}
import nl.amony.modules.resources.dal.ResourceDatabase
import nl.amony.modules.resources.util.PartialHash
import nl.amony.platform.files.FileInfo
import nl.amony.platform.files.sync.*

/** Synchronizes a local directory with the database state. */
final class LocalDirectorySyncer(
  bucketConfig: ResourceBucketConfig,
  config: LocalDirectoryStorageConfig,
  parallelFactor: Int,
  db: ResourceDatabase,
  ops: ResourceOperations,
  bucket: ResourceBucketImpl
):

  private val logger             = scribe.Logger("LocalResourceSyncer")
  private val bucketId: BucketId = BucketId(bucketConfig.id)

  private def relativizePath(path: Path): ResourcePath                      = ResourcePath(config.resourcePath.relativize(path).toString)
  private def mapFileEvent(fileEvent: FileEvent): IO[Option[ResourceEvent]] = {

    def withRequireResource(partialHash: String, path: Path)(fn: ResourceInfo => ResourceEvent): IO[Option[ResourceEvent]] =
      for
        resources <- db.getResourceByPartialHash(bucketId, partialHash)
        result    <- resources.find(_.path == relativizePath(path)) match
                       case None    => IO(logger.warn(s"Dropping file event, no such file in database: $path ($partialHash)")).as(None)
                       case Some(r) => IO.pure(Some(fn(r)))
      yield result

    fileEvent match {

      case FileMetaChanged(f) =>
        withRequireResource(f.partialHash, f.path)(r => ResourceFileMetaChanged(bucketId, r.resourceId, f.modifiedTime, f.fileKey))

      case FileModified(f) => refreshResource(f, relativizePath(f.path)).map(_.map(ResourceModified(_)))

      case FileDeleted(f) => withRequireResource(f.partialHash, f.path)(r => ResourceDeleted(r))

      case FileAdded(f) =>
        db.isStagedUpload(bucketId, relativizePath(f.path)).flatMap {
          case true  => IO.pure(None)
          case false =>
            (for
              resource <- EitherT(newResource(f, config.sync.newFilesOwner))
            yield ResourceAdded(resource)).foldF(
              e => IO(logger.error(s"Skipping unreadable file: ${f.path}", e.cause)).as(None),
              r => IO.pure(Some(r))
            )
        }

      case FileMoved(file, oldFilePath) =>
        val newPath = relativizePath(file.path)
        val oldPath = relativizePath(oldFilePath)

        withRequireResource(file.partialHash, oldFilePath)(r => ResourceMoved(bucketId, r.resourceId, oldPath, newPath))

      case FileMovedAndModified(file, oldFilePath) =>
        val newPath = relativizePath(file.path)
        val oldPath = relativizePath(oldFilePath)

        refreshResource(file, oldPath).map(_.map(r => ResourceMovedAndModified(r.resourceId, oldPath, newPath, r.copy(path = newPath))))
    }
  }

  private def newResource(f: FileInfo, userId: UserId): IO[Either[ContentUnreadable, ResourceInfo]] =
    ops.contentMeta(ContentLocation.Resource(relativizePath(f.path))).map { contentMeta =>
      ResourceInfo(
        bucketId           = bucketId,
        resourceId         = bucketConfig.generateId(),
        userId             = userId,
        path               = relativizePath(f.path),
        partialHash        = f.partialHash,
        fileKey            = f.fileKey,
        size               = f.size,
        contentMeta        = contentMeta,
        timeAdded          = Some(Instant.now().toEpochMilli),
        timeLastModified   = Some(f.modifiedTime),
        thumbnailTimestamp = None,
        visibility         = Visibility.Public
      )
    }.value

  /**
   * Refreshes the stored resource for an in-place content change, keeping its identity (and user metadata).
   * Returns None when the database row is gone, in which case the event is dropped.
   */
  private def refreshResource(f: FileInfo, lookupPath: ResourcePath): IO[Option[ResourceInfo]] =
    OptionT(db.getResourceByPath(bucketId, lookupPath)).foldF(
      IO(logger.warn(s"Dropping content-changed event, no such file in database: ${f.path}")).as(Option.empty[ResourceInfo])
    )(existing =>
      ops.contentMeta(ContentLocation.Resource(relativizePath(f.path))).foldF(
        e => IO(logger.error(s"Skipping content-changed event, failed to read ${f.path}", e.cause)).as(Option.empty[ResourceInfo]),
        fresh =>
          val durationInMillis   = fresh.mediaProperties.collect { case video: VideoProperties => video.durationInMillis }
          // a pinned thumbnail timestamp beyond the new duration would yield broken previews
          val thumbnailTimestamp = existing.thumbnailTimestamp.filter(ts => durationInMillis.forall(ts <= _))
          val contentMeta        = existing.contentMeta.updatedWith(fresh)

          IO.pure(Some(existing.copy(
            partialHash        = f.partialHash,
            fileKey            = f.fileKey.orElse(existing.fileKey),
            size               = f.size,
            contentMeta        = contentMeta,
            timeLastModified   = Some(f.modifiedTime),
            thumbnailTimestamp = thumbnailTimestamp
          )))
      )
    )

  private def toFileStore(): IO[FileStore] =
    db.getAll(bucketId).map { resources =>
      val initialFiles: Seq[FileInfo] = resources
        .map(r => FileInfo(config.resourcePath.resolve(Path.of(r.path)), r.partialHash, r.size, r.timeLastModified.getOrElse(0), r.fileKey))
      InMemoryFileStore(initialFiles)
    }

  /**
   * Verifies that the bucket identity file matches the expected bucket id.
   * If the database is empty, the identity file is created.
   * Returns true if scanning may proceed, false otherwise.
   */
  private def verifyBucketIdentity(dbIsEmpty: Boolean): Boolean = {
    if dbIsEmpty then {
      Files.createDirectories(config.amonyPath)
      Files.writeString(config.bucketIdPath, bucketId)
      true
    } else if !Files.exists(config.bucketIdPath) then {
      logger.error(
        s"""No Bucket identity file found at ${config.bucketIdPath}
           |This may indicate the wrong directory was mounted. To prevent data loss, scanning will not proceed.
           |To bypass this create a file with the content '$bucketId' at ${config.bucketIdPath}
           |Make sure to verify the following directory is mounted correctly and contains the expected resources before doing so: ${config.resourcePath.toAbsolutePath}
           |""".stripMargin
      )
      false
    } else {
      val storedId = Files.readString(config.bucketIdPath).strip()
      if storedId == bucketId then true
      else {
        logger.error(
          s"""Bucket identity mismatch: expected '$bucketId' but found '$storedId' in ${config.bucketIdPath}.
             |This may indicate the wrong directory was mounted, or that the bucket identity file was modified. To prevent data loss, scanning will not proceed.
             |To bypass this create a file at ${config.bucketIdPath} with the content '$bucketId'.
             |Make sure to verify the following directory is mounted correctly and contains the expected resources before doing so: ${config.resourcePath.toAbsolutePath}
             |""".stripMargin
        )
        false
      }
    }
  }

  private def singleScan(): Stream[IO, ResourceEvent] =
    Stream.eval(toFileStore()).flatMap { fileStore =>
      if verifyBucketIdentity(dbIsEmpty = fileStore.size() == 0) then {
        logger.info(s"Scanning directory: ${config.resourcePath}")
        LocalDirectoryScanner
          .scanDirectory(
            config.resourcePath,
            fileStore,
            config.filterDirectory,
            config.filterFiles,
            PartialHash.createHash,
            parallelFactor
          )
          .parEvalMap(parallelFactor)(mapFileEvent).unNone
      } else {
        Stream.empty
      }
    }

  /**
   * Given an initial state, this method will poll the directory for changes and emit events for new, deleted and moved resources.
   *
   * The state will be kept in memory and is not persisted.
   */
  private def pollingResourceEventStream(): Stream[IO, ResourceEvent] = Stream.eval(toFileStore()).flatMap: fileStore =>
    LocalDirectoryScanner.pollingStream(
      config.resourcePath,
      fileStore,
      config.sync.pollInterval,
      config.filterDirectory,
      config.filterFiles,
      PartialHash.createHash,
      parallelFactor
    ).parEvalMap(parallelFactor)(mapFileEvent).unNone

  private def startSync(interrupter: SignallingRef[IO, Boolean]): IO[Unit] = {
    def pollWithRetryOnException(): fs2.Stream[IO, ResourceEvent] =
      pollingResourceEventStream()
        .through(_ evalTap bucket.persistEvent)
        .interruptWhen(interrupter).handleErrorWith {
          e =>
            logger.error(s"Error while scanning directory ${config.resourcePath.toAbsolutePath}, retrying in ${config.sync.pollInterval}", e)
            fs2.Stream.sleep[IO](config.sync.pollInterval) >> pollWithRetryOnException()
        }

    logger.info(s"Starting polling at interval ${config.sync.pollInterval} for: ${config.resourcePath.toAbsolutePath}")

    pollWithRetryOnException().compile.drain
  }

  def refresh(): IO[Unit] = singleScan().through(_ evalTap bucket.persistEvent).compile.drain

  /** Starts polling the directory for changes, unless syncing is disabled. */
  def sync(): IO[Unit] =
    if config.sync.enabled then
      logger.info(s"Starting sync process using polling for directory: ${config.resourcePath}")
      SignallingRef[IO, Boolean](false).flatMap(startSync)
    else if config.sync.syncOnStartup then
      logger.info(s"Syncing resources on startup for directory: ${config.resourcePath}")
      refresh()
    else
      logger.info(s"Resource sync is disabled for directory: ${config.resourcePath}")
      IO.unit
