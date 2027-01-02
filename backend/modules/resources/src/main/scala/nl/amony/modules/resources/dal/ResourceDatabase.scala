package nl.amony.modules.resources.dal

import cats.data.OptionT
import cats.effect.{IO, Resource}
import cats.implicits.*
import io.circe.syntax.*
import scribe.Logging
import skunk.*
import skunk.data.Completion

import nl.amony.modules.resources.api.{BucketId, ResourceId, ResourceInfo, ResourcePath, Tag, Visibility}

private[resources] class ResourceDatabase(pool: Resource[IO, Session[IO]]) extends CollectionsDal(pool) with Logging:

  private[dal] object tables {
    object resources {
      def insert(s: Session[IO], row: ResourceRow): IO[Completion] =
        s.prepare(Queries.resources.insert).flatMap(_.execute(row.asJson))
          .recoverWith { case SqlState.UniqueViolation(_) => IO.raiseError(new Exception(s"Resource with path ${row.fs_path} already exists")) }

      def upsert(s: Session[IO], row: ResourceRow): IO[Completion] =
        s.prepare(Queries.resources.upsert).flatMap(_.execute(row.asJson))
          .recoverWith { case SqlState.UniqueViolation(_) => IO.raiseError(new Exception(s"Resource with path ${row.fs_path} already exists")) }

      def getById(s: Session[IO], bucketId: BucketId, resourceId: ResourceId): IO[Option[ResourceRow]] =
        s.prepare(Queries.resources.getById).flatMap(_.option(bucketId, resourceId))

      def delete(s: Session[IO], bucketId: BucketId, resourceId: ResourceId) =
        s.prepare(Queries.resources.deleteBucket).flatMap(_.execute(bucketId, resourceId))
    }

    object resource_tags {
      def getById(s: Session[IO], bucketId: BucketId, resourceId: ResourceId): IO[List[ResourceTagsRow]] =
        s.prepare(Queries.resource_tags.getById).flatMap(_.stream((bucketId, resourceId), defaultChunkSize).compile.toList)

      def replaceAll(s: Session[IO], bucketId: BucketId, resourceId: ResourceId, tagIds: List[Int]): IO[Unit] =
        for
          _   <- s.prepare(Queries.resource_tags.delete).flatMap(_.execute(bucketId, resourceId))
          rows = tagIds.map(tagId => ResourceTagsRow(bucketId, resourceId, tagId))
          _   <- if tagIds.nonEmpty then s.prepare(Queries.resource_tags.upsert(rows.size)).flatMap(_.execute(rows)) else IO.unit
        yield ()

      def replaceAllForOwner(s: Session[IO], bucketId: BucketId, resourceId: ResourceId, owner: String, tagIds: List[Int]): IO[Unit] =
        for
          _   <- s.prepare(Queries.resource_tags.deleteByOwner).flatMap(_.execute(bucketId, resourceId, owner))
          rows = tagIds.map(tagId => ResourceTagsRow(bucketId, resourceId, tagId))
          _   <- if tagIds.nonEmpty then s.prepare(Queries.resource_tags.upsert(rows.size)).flatMap(_.execute(rows)) else IO.unit
        yield ()

      def delete(s: Session[IO], bucketId: BucketId, resourceId: ResourceId): IO[Completion] =
        s.prepare(Queries.resource_tags.delete).flatMap(_.execute(bucketId, resourceId))

      def upsert(s: Session[IO], bucketId: BucketId, resourceId: ResourceId, tagIds: List[Int]) =
        val rows = tagIds.map(tagId => ResourceTagsRow(bucketId, resourceId, tagId))
        s.prepare(Queries.resource_tags.upsert(rows.size)).flatMap(_.execute(rows))
    }

    object tags {
      def all(s: Session[IO]) = s.prepare(Queries.tags.all).flatMap(_.stream(Void, defaultChunkSize).compile.toList)

      def upsert(s: Session[IO], tags: List[Tag]): IO[Completion] =
        s.prepare(Queries.tags.upsert(tags.size)).flatMap(_.execute(tags.map(tag => tag.owner -> tag.label)))

      def getByLabels(s: Session[IO], tags: List[Tag]): IO[List[TagRow]] =
        tags.groupBy(_.owner).toList.foldLeft(IO.pure(List.empty[TagRow])) { case (acc, (owner, ownerTags)) =>
          val labels = ownerTags.map(_.label)
          acc.flatMap(done =>
            s.prepare(Queries.tags.getByLabels(labels.size)).flatMap(_.stream((owner, labels), defaultChunkSize).compile.toList).map(done ++ _)
          )
        }

      def getByIds(s: Session[IO], ids: List[Int]): IO[List[TagRow]] =
        s.prepare(Queries.tags.getByIds(ids.size)).flatMap(_.stream(ids, defaultChunkSize).compile.toList)
    }
  }

  override protected def upsertTags(s: Session[IO], tags: List[Tag]): IO[Completion] =
    tables.tags.upsert(s, tags)

  override protected def getTagsByLabels(s: Session[IO], tags: List[Tag]): IO[List[TagRow]] =
    tables.tags.getByLabels(s, tags)

  override protected def toResource(resourceRow: ResourceRow, tags: Set[Tag]): ResourceInfo =
    resourceRow.toResource(tags)

  /** Replaces the tag links for a single owner, leaving all other owners untouched. Owners are opaque here. */
  private def updateTagsForOwner(s: Session[IO], bucketId: BucketId, resourceId: ResourceId, owner: String, tagLabels: List[String]) =
    for
      tags <- if tagLabels.nonEmpty then
        tables.tags.upsert(s, tagLabels.map(Tag(owner, _))) >> tables.tags.getByLabels(
          s,
          tagLabels.map(Tag(owner, _))
        )
      else IO.pure(List.empty)
      _    <- tables.resource_tags.replaceAllForOwner(s, bucketId, resourceId, owner, tags.map(_.id))
    yield ()

  /** Replaces all tag links from the complete tag state of a resource, clearing stale owners. */
  private def replaceAllTags(s: Session[IO], resource: ResourceInfo) =
    for
      tags <- if resource.tags.nonEmpty then tables.tags.upsert(s, resource.tags.toList) >> tables.tags.getByLabels(s, resource.tags.toList)
      else IO.pure(List.empty)
      _    <- tables.resource_tags.replaceAll(s, resource.bucketId, resource.resourceId, tags.map(_.id))
    yield ()

  private def updateResourceWithTags(s: Session[IO], resource: ResourceInfo): IO[Unit] =
    for
      _ <- tables.resources.upsert(s, ResourceRow.fromResource(resource))
      _ <- replaceAllTags(s, resource)
    yield ()

  /** Replaces the tags of a single owner, preserving all other owners. Reserved for internal callers. */
  def setTagsForOwner(
    bucketId: BucketId,
    resourceId: ResourceId,
    owner: String,
    tagLabels: List[String]
  )(using maybeSession: Option[Session[IO]] = None): IO[Option[ResourceInfo]] =
    useTransaction: s =>
      (for
        resource <- OptionT(getResourceById(bucketId, resourceId))
        updated   = resource.withTagsForOwner(owner, tagLabels.toSet)
        _        <- OptionT.liftF(updateTagsForOwner(s, bucketId, resourceId, owner, tagLabels))
      yield updated).value

  private[resources] def truncateTables(): IO[Unit] =
    useTransaction: s =>
      for
        _ <- s.execute(Queries.collection_resources.truncateCascade)
        _ <- s.execute(Queries.collection_tags.truncateCascade)
        _ <- s.execute(Queries.collections.truncateCascade)
        _ <- s.execute(Queries.tags.truncateCascade)
        _ <- s.execute(Queries.resource_tags.truncateCascade)
        _ <- s.execute(Queries.resources.truncateCascade)
      yield ()

  def getAll(bucketId: BucketId): IO[List[ResourceInfo]] = getStream(bucketId).compile.toList

  /** Runs `f` in a transaction, so a domain write can be composed atomically with an event publish. */
  def transact[A](f: Session[IO] => Option[Session[IO]] ?=> IO[A]): IO[A] = useTransaction(f)

  def insertResource(resource: ResourceInfo)(using maybeSession: Option[Session[IO]] = None): IO[Unit] =
    useTransaction: s =>
      for
        _ <- tables.resources.insert(s, ResourceRow.fromResource(resource))
        _ <- replaceAllTags(s, resource)
      yield ()

  def upsertResource(resource: ResourceInfo)(using maybeSession: Option[Session[IO]] = None): IO[Unit] =
    useTransaction: s =>
      updateResourceWithTags(s, resource)

  def getStream(bucketId: BucketId): fs2.Stream[IO, ResourceInfo] =
    fs2.Stream.resource(pool).flatMap: s =>
      fs2.Stream.eval(s.prepare(Queries.resources.allJoined)).flatMap(_.stream(bucketId, defaultChunkSize)).map(toResource)

  def getResourceById(bucketId: BucketId, resourceId: ResourceId)(using maybeSession: Option[Session[IO]] = None): IO[Option[ResourceInfo]] =
    useSession: s =>
      s.prepare(Queries.resources.getByIdJoined)
        .flatMap(_.stream((bucketId, resourceId), defaultChunkSize).map(toResource).compile.toList.map(_.headOption))

  def getResourceByIdForUpdate(bucketId: BucketId, resourceId: ResourceId)(using maybeSession: Option[Session[IO]] = None): IO[Option[ResourceInfo]] =
    useSession: s =>
      s.prepare(Queries.resources.getByIdForUpdate)
        .flatMap(_.stream((bucketId, resourceId), defaultChunkSize).map(toResource).compile.toList.map(_.headOption))

  def getResourceByPartialHash(bucketId: BucketId, partialHash: String)(using maybeSession: Option[Session[IO]] = None): IO[List[ResourceInfo]] =
    useSession: s =>
      s.prepare(Queries.resources.getByPartialHashJoined).flatMap(_.stream((bucketId, partialHash), defaultChunkSize).map(toResource).compile.toList)

  def getResourceByPath(bucketId: BucketId, path: ResourcePath)(using maybeSession: Option[Session[IO]] = None): IO[Option[ResourceInfo]] =
    useSession: s =>
      s.prepare(Queries.resources.getByPathJoined).flatMap(_.stream(
        (bucketId, path),
        defaultChunkSize
      ).map(toResource).compile.toList.map(_.headOption))

  def updateThumbnailTimestamp(bucketId: BucketId, resourceId: ResourceId, timestamp: Int)(
    using maybeSession: Option[Session[IO]] = None
  ): IO[Option[ResourceInfo]] =
    useTransaction: s =>
      (for
        resource <- OptionT(getResourceById(bucketId, resourceId))
        updated   = resource.copy(thumbnailTimestamp = Some(timestamp))
        _        <- OptionT.liftF(tables.resources.upsert(s, ResourceRow.fromResource(updated)))
      yield updated).value

  def updateUserMeta(
    bucketId: BucketId,
    resourceId: ResourceId,
    title: Option[String],
    description: Option[String],
    owner: String,
    tagLabels: List[String],
    visibility: Option[Visibility] = None
  )(using maybeSession: Option[Session[IO]] = None): IO[Option[ResourceInfo]] =
    useTransaction: s =>
      (for
        resource <- OptionT(getResourceById(bucketId, resourceId))
        updated   = resource
                      .copy(title = title, description = description, visibility = visibility.getOrElse(resource.visibility))
                      .withTagsForOwner(owner, tagLabels.toSet)
        _        <- OptionT.liftF(tables.resources.upsert(s, ResourceRow.fromResource(updated)))
        _        <- OptionT.liftF(
                      s.prepare(Queries.resources.updateVisibility)
                        .flatMap(_.execute((updated.visibility.wire, bucketId, resourceId))).void
                    )
        _        <- OptionT.liftF(updateTagsForOwner(s, bucketId, resourceId, owner, tagLabels))
      yield updated).value

  def updateVisibilityBulk(
    bucketId: BucketId,
    resourceIds: List[ResourceId],
    visibility: Visibility
  )(using maybeSession: Option[Session[IO]] = None): IO[List[(ResourceInfo, ResourceInfo)]] =
    useTransaction: s =>
      for
        previous <- resourceIds.traverse(id => getResourceById(bucketId, id)).map(_.flatten)
        _        <- s.prepare(Queries.resources.updateVisibilityBulk(resourceIds.size))
                      .flatMap(_.execute((visibility.wire, bucketId, resourceIds.map(_.toString))))
        updated  <- resourceIds.traverse(id => getResourceById(bucketId, id)).map(_.flatten)
      yield previous.flatMap(p => updated.find(_.resourceId == p.resourceId).map(u => (p, u)))

  def updateResourceTags(
    bucketId: BucketId,
    resourceId: ResourceId,
    tagsToAdd: Set[Tag],
    tagsToRemove: Set[Tag]
  )(using maybeSession: Option[Session[IO]] = None): IO[Option[ResourceInfo]] =
    useTransaction: s =>
      (for
        resource <- OptionT(getResourceById(bucketId, resourceId))
        updated  <- OptionT.liftF {
                      val addByOwner    = tagsToAdd.groupBy(_.owner).view.mapValues(_.map(_.label).toSet).toMap
                      val removeByOwner = tagsToRemove.groupBy(_.owner).view.mapValues(_.map(_.label).toSet).toMap
                      val owners        = (addByOwner.keySet ++ removeByOwner.keySet).toList.sorted
                      owners.foldLeft(IO.pure(resource)) { (acc, owner) =>
                        for
                          current        <- acc
                          updatedLabels   = ((current.labelsByOwner.getOrElse(owner, Set.empty) ++ addByOwner
                                              .getOrElse(owner, Set.empty)) -- removeByOwner.getOrElse(owner, Set.empty)).toList
                          updatedResource = current.withTagsForOwner(owner, updatedLabels.toSet)
                          _              <- tables.resources.upsert(s, ResourceRow.fromResource(updatedResource))
                          _              <- updateTagsForOwner(s, bucketId, resourceId, owner, updatedLabels)
                        yield updatedResource
                      }
                    }
      yield updated).value

  def move(bucketId: BucketId, resourceId: ResourceId, newPath: ResourcePath)(using maybeSession: Option[Session[IO]] = None): IO[Unit] =
    useSession: s =>
      for
        maybeOld <- tables.resources.getById(s, bucketId, resourceId)
        _        <- maybeOld.traverse_(old => tables.resources.upsert(s, old.copy(fs_path = newPath)))
      yield ()

  def bucketSize(bucketId: BucketId)(using maybeSession: Option[Session[IO]] = None): IO[Long] =
    useSession: s =>
      s.prepare(Queries.resources.bucketCount).flatMap(_.option(bucketId)).map(_.getOrElse(0))

  def deleteResource(bucketId: BucketId, resourceId: ResourceId)(using maybeSession: Option[Session[IO]] = None): IO[Unit] =
    useTransaction: s =>
      for
        _ <- tables.resource_tags.delete(s, bucketId, resourceId)
        _ <- tables.resources.delete(s, bucketId, resourceId)
      yield ()

  def insertStagedUpload(bucketId: BucketId, path: ResourcePath)(using maybeSession: Option[Session[IO]] = None): IO[Unit] =
    useSession(s => s.prepare(Queries.staged_uploads.insert).flatMap(_.execute((bucketId, path))).void)

  def deleteStagedUpload(bucketId: BucketId, path: ResourcePath)(using maybeSession: Option[Session[IO]] = None): IO[Unit] =
    useSession(s => s.prepare(Queries.staged_uploads.delete).flatMap(_.execute((bucketId, path))).void)

  def isStagedUpload(bucketId: BucketId, path: ResourcePath)(using maybeSession: Option[Session[IO]] = None): IO[Boolean] =
    useSession(s => s.prepare(Queries.staged_uploads.exists).flatMap(_.unique((bucketId, path))))

  def listStagedUploadsBefore(bucketId: BucketId, cutoffTime: java.time.Instant)(
    using maybeSession: Option[Session[IO]] = None
  ): IO[List[ResourcePath]] =
    useSession: s =>
      s.prepare(Queries.staged_uploads.listBefore)
        .flatMap(_.stream((bucketId, cutoffTime), defaultChunkSize).map(ResourcePath(_)).compile.toList)
