package nl.amony.modules.resources.impl

import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*

import cats.data.EitherT
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.implicits.*
import com.dimafeng.testcontainers.GenericContainer
import com.dimafeng.testcontainers.scalatest.TestContainerForAll
import fs2.Stream
import org.mockito.IdiomaticMockito.returns
import org.mockito.Mockito.{RETURNS_DEFAULTS, times, verify, verifyNoMoreInteractions}
import org.mockito.scalatest.MockitoSugar
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike
import org.testcontainers.containers.wait.strategy.Wait
import org.typelevel.otel4s.metrics.{Meter, MeterProvider}
import org.typelevel.otel4s.trace.{Tracer, TracerProvider}
import skunk.Session

import nl.amony.modules.auth.api.{Role, UserId}
import nl.amony.modules.resources.api.*
import nl.amony.modules.resources.dal.ResourceDatabase
import nl.amony.platform.database.{Database, DatabaseConfig}
import nl.amony.platform.messagebus.{JobBus, MessageTopic}

class ResourceBucketImplSpec extends AnyWordSpecLike with TestContainerForAll with Matchers with MockitoSugar:

  override val containerDef: GenericContainer.Def[GenericContainer] =
    GenericContainer.Def(
      "postgres:17.2",
      exposedPorts = Seq(5432),
      waitStrategy = Wait.forLogMessage(".*database system is ready to accept connections.*", 2),
      env          = Map(
        "POSTGRES_USER"     -> "test",
        "PGUSER"            -> "test",
        "POSTGRES_PASSWORD" -> "test",
        "POSTGRES_DB"       -> "test"
      )
    )

  given Meter[IO]          = Meter.noop[IO]
  given Tracer[IO]         = Tracer.noop[IO]
  given MeterProvider[IO]  = MeterProvider.noop[IO]
  given TracerProvider[IO] = TracerProvider.noop[IO]

  private def dbConfig(container: GenericContainer): DatabaseConfig =
    DatabaseConfig(
      host     = container.containerIpAddress,
      port     = container.mappedPort(5432),
      database = "test",
      username = "test",
      password = "test",
      poolSize = 1
    )

  private def localConfig(id: String, path: Path, generatePreviewsOnAdd: Boolean = false): ResourceBucketConfig =
    ResourceBucketConfig(
      id                    = id,
      requiredRole          = Some(Role.Authenticated),
      generatePreviewsOnAdd = generatePreviewsOnAdd,
      storage               = LocalDirectoryStorageConfig(
        path               = path,
        sync               = ScanConfig(
          enabled         = false,
          syncOnStartup   = false,
          newFilesOwner   = UserId.system,
          pollInterval    = 60.seconds,
          includePatterns = List("**/*.{mp4,jpg}"),
          excludePatterns = List("**/.*")
        ),
        relativeUploadPath = Path.of("_upload")
      )
    )

  private def recordingTopic(published: AtomicReference[List[ResourceEvent]]): MessageTopic[ResourceEvent] =
    new MessageTopic[ResourceEvent]:
      override def publish(event: ResourceEvent): IO[Unit]                       = IO {
        published.updateAndGet(_ :+ event)
        ()
      }
      override def publish(session: Session[IO], event: ResourceEvent): IO[Unit] = IO {
        published.updateAndGet(_ :+ event)
        ()
      }
      override def processAtLeastOnce(consumerId: String, parallelism: Option[Int] = None)(
        processor: ResourceEvent => IO[Unit]
      ): Stream[IO, Unit]                                                        = Stream.empty

  private def makeBucket(
    config: ResourceBucketConfig,
    db: ResourceDatabase,
    published: AtomicReference[List[ResourceEvent]],
    ops: Option[ResourceOperations] = None
  ): ResourceBucketImpl =
    val topic      = recordingTopic(published)
    val store      = LocalDirectoryStore(config.storage.asInstanceOf[LocalDirectoryStorageConfig])
    val operations = ops.getOrElse(mock[ResourceOperations](RETURNS_DEFAULTS))
    ResourceBucketImpl(config, 2, db, topic, operations, store, mock[JobBus[ResourceJob]](RETURNS_DEFAULTS))

  private def newResource(bucketId: BucketId, path: String = "video.mp4"): ResourceInfo =
    ResourceInfo(
      bucketId    = bucketId,
      resourceId  = ResourceId(UUID.randomUUID().toString),
      userId      = UserId.system,
      path        = ResourcePath(path),
      partialHash = "test-hash",
      size        = 42L,
      timeAdded   = Some(1000L)
    )

  "ResourceBucketImpl and ResourceProcessor" should {

    "publish ResourceUserMetaUpdated with computed tag diffs on updateUserMeta using a single-connection pool" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val initial   = newResource(bucket.id).copy(
          title       = Some("old title"),
          description = Some("old desc"),
          tags        = Set(Tag.user("keep"), Tag.user("remove-me"), Tag.system("sys-tag"))
        )

        val test =
          for
            _      <- db.insertResource(initial)
            _      <- bucket.updateUserMeta(initial.resourceId, Some("new title"), Some("new desc"), List("keep", "added"), None)
            stored <- db.getResourceById(bucket.id, initial.resourceId)
          yield
            val expected = initial.copy(
              title       = Some("new title"),
              description = Some("new desc"),
              tags        = Set(Tag.user("keep"), Tag.user("added"), Tag.system("sys-tag"))
            )
            stored shouldBe Some(expected)
            published.get() shouldBe List(
              ResourceUserMetaUpdated(
                resource           = expected,
                updatedDescription = Some("new desc"),
                updatedTitle       = Some("new title"),
                tagsAdded          = Set(Tag.user("added")),
                tagsRemoved        = Set(Tag.user("remove-me"))
              )
            )

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "publish ResourceUserMetaUpdated for bulk tag updates using a single-connection pool" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val res1      = newResource(bucket.id, "a.mp4").copy(tags = Set(Tag.user("old")))
        val res2      = newResource(bucket.id, "b.mp4").copy(tags = Set(Tag.user("old"), Tag.user("stay")))

        val test =
          for
            _ <- db.insertResource(res1)
            _ <- db.insertResource(res2)
            _ <- bucket.updateResourceTags(Set(res1.resourceId, res2.resourceId), Set(Tag.user("new")), Set(Tag.user("old")))
          yield
            val events = published.get().collect { case e: ResourceUserMetaUpdated => e }
            events.size shouldBe 2
            events.foreach { event =>
              event.updatedTitle shouldBe None
              event.updatedDescription shouldBe None
              event.tagsAdded shouldBe Set(Tag.user("new"))
              event.tagsRemoved shouldBe Set(Tag.user("old"))
            }
            events.map(e => e.resource.resourceId -> e.resource.userLabels).toMap shouldBe Map(
              res1.resourceId -> Set("new"),
              res2.resourceId -> Set("stay", "new")
            )

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "apply bulk tag updates with multiple tags to multiple resources" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val res1      = newResource(bucket.id, "a.mp4").copy(tags = Set(Tag.user("old-a"), Tag.user("old-b"), Tag.user("keep-1"), Tag.system("sys-1")))
        val res2      = newResource(bucket.id, "b.mp4").copy(tags = Set(Tag.user("old-a"), Tag.user("keep-2")))
        val res3      = newResource(bucket.id, "c.mp4").copy(tags = Set(Tag.user("old-b"), Tag.user("old-a")))

        val test =
          for
            _  <- db.insertResource(res1)
            _  <- db.insertResource(res2)
            _  <- db.insertResource(res3)
            _  <- bucket.updateResourceTags(
                    Set(res1.resourceId, res2.resourceId, res3.resourceId),
                    Set(Tag.user("new-a"), Tag.user("new-b")),
                    Set(Tag.user("old-a"), Tag.user("old-b"))
                  )
            s1 <- db.getResourceById(bucket.id, res1.resourceId)
            s2 <- db.getResourceById(bucket.id, res2.resourceId)
            s3 <- db.getResourceById(bucket.id, res3.resourceId)
          yield
            s1.map(_.userLabels) shouldBe Some(Set("keep-1", "new-a", "new-b"))
            s1.flatMap(_.labelsByOwner.get(TagOwner.System)) shouldBe Some(Set("sys-1"))
            s2.map(_.userLabels) shouldBe Some(Set("keep-2", "new-a", "new-b"))
            s3.map(_.userLabels) shouldBe Some(Set("new-a", "new-b"))
            val events = published.get().collect { case e: ResourceUserMetaUpdated => e }
            events.size shouldBe 3
            events.map(e => e.resource.resourceId -> e.tagsRemoved).toMap shouldBe Map(
              res1.resourceId -> Set(Tag.user("old-a"), Tag.user("old-b")),
              res2.resourceId -> Set(Tag.user("old-a")),
              res3.resourceId -> Set(Tag.user("old-a"), Tag.user("old-b"))
            )
            events.foreach(_.tagsAdded shouldBe Set(Tag.user("new-a"), Tag.user("new-b")))

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "publish ResourceVisibilityUpdated only for resources whose visibility changed on bulk update" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val res1      = newResource(bucket.id, "a.mp4")
        val res2      = newResource(bucket.id, "b.mp4").copy(visibility = Visibility.Private)
        val res3      = newResource(bucket.id, "c.mp4")

        val test =
          for
            _      <- db.insertResource(res1)
            _      <- db.insertResource(res2)
            _      <- db.insertResource(res3)
            _      <- bucket.updateVisibility(Set(res1.resourceId, res2.resourceId, res3.resourceId), Visibility.Private)
            stored <- List(res1, res2, res3).traverse(r => db.getResourceById(bucket.id, r.resourceId))
          yield
            stored.map(_.map(_.visibility)) shouldBe List(Some(Visibility.Private), Some(Visibility.Private), Some(Visibility.Private))
            published.get().toSet shouldBe Set(
              ResourceVisibilityUpdated(res1.copy(visibility = Visibility.Private), Visibility.Public),
              ResourceVisibilityUpdated(res3.copy(visibility = Visibility.Private), Visibility.Public)
            )

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "publish ResourceVisibilityUpdated alongside user meta when visibility changes on updateUserMeta" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val initial   = newResource(bucket.id).copy(tags = Set(Tag.user("keep")))

        val test =
          for
            _      <- db.insertResource(initial)
            _      <- bucket.updateUserMeta(initial.resourceId, Some("new title"), Some("new desc"), List("keep"), Some(Visibility.Private))
            stored <- db.getResourceById(bucket.id, initial.resourceId)
          yield
            val expected = initial.copy(title = Some("new title"), description = Some("new desc"), visibility = Visibility.Private)
            stored shouldBe Some(expected)
            published.get() shouldBe List(
              ResourceUserMetaUpdated(
                resource           = expected,
                updatedDescription = Some("new desc"),
                updatedTitle       = Some("new title"),
                tagsAdded          = Set.empty,
                tagsRemoved        = Set.empty
              ),
              ResourceVisibilityUpdated(expected, Visibility.Public)
            )

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "publish ResourceThumbnailUpdated on updateThumbnailTimestamp using a single-connection pool" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val res       = newResource(bucket.id)

        val test =
          for
            _ <- db.insertResource(res)
            _ <- bucket.updateThumbnailTimestamp(res.resourceId, 5000)
          yield published.get() shouldBe List(
            ResourceThumbnailUpdated(5000, res.copy(thumbnailTimestamp = Some(5000)))
          )

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "delete the database row and publish ResourceDeleted on deleteResource, then delete the file and derived files in ResourceProcessor" in withContainers {
      container =>
        Database.makePool(dbConfig(container)).use { pool =>
          val dir       = Files.createTempDirectory("amony-bucket-spec")
          val file      = Files.writeString(dir.resolve("video.mp4"), "content")
          val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
          val db        = ResourceDatabase(pool)
          val published = new AtomicReference(List.empty[ResourceEvent])
          val bucket    = makeBucket(cfg, db, published)
          val res       = newResource(bucket.id, "video.mp4")

          val cachePath = cfg.storage.asInstanceOf[LocalDirectoryStorageConfig].cachePath
          Files.createDirectories(cachePath)
          val derived   = Files.writeString(cachePath.resolve(s"${res.resourceId}_v1_w512.webp"), "thumb")

          val registry  = mock[BucketConsumerRegistry](RETURNS_DEFAULTS)
          registry.getConsumer(bucket.id) returns IO.pure(Some(bucket))
          val processor = ResourceProcessor(registry)

          val test =
            for
              _      <- db.insertResource(res)
              _      <- bucket.deleteResource(res.resourceId)
              stored <- db.getResourceById(bucket.id, res.resourceId)
              _       = stored shouldBe None
              _       = published.get() shouldBe List(ResourceDeleted(res))
              _       = Files.exists(file) shouldBe true
              _       = Files.exists(derived) shouldBe true
              _      <- processor.processEvent(ResourceDeleted(res))
            yield
              Files.exists(file) shouldBe false
              Files.exists(derived) shouldBe false

          test.timeout(5.seconds)
        }.unsafeRunSync()
    }

    "only generate previews for content and thumbnail events and invalidate derived files on modify or delete" in {
      val bucketId = BucketId("media")
      val res      = newResource(bucketId)

      val ops   = mock[ResourceOperations](RETURNS_DEFAULTS)
      val store = mock[ResourceStore](RETURNS_DEFAULTS)
      ops.generatePreviews(res) returns IO.unit
      store.delete(StoreKey.Resource(res.path)) returns IO.unit
      store.deleteDerived(res.resourceId) returns IO.unit

      val config = localConfig(s"bucket-${UUID.randomUUID()}", Files.createTempDirectory("amony-bucket-spec"), generatePreviewsOnAdd = true)
      val bucket = ResourceBucketImpl(
        config,
        1,
        mock[ResourceDatabase](RETURNS_DEFAULTS),
        mock[MessageTopic[ResourceEvent]](RETURNS_DEFAULTS),
        ops,
        store,
        mock[JobBus[ResourceJob]](RETURNS_DEFAULTS)
      )

      val test =
        for
          _ <- bucket.processEvent(ResourceAdded(res))
          _ <- bucket.processEvent(ResourceModified(res))
          _ <- bucket.processEvent(ResourceThumbnailUpdated(1000, res))
          _ <- bucket.processEvent(ResourceMovedAndModified(res.resourceId, ResourcePath("old.mp4"), ResourcePath("new.mp4"), res))
          _ <- bucket.processEvent(ResourceDeleted(res))
          _ <- bucket.processEvent(ResourceUserMetaUpdated(res, Some("desc"), Some("title"), Set.empty, Set.empty))
          _ <- bucket.processEvent(ResourceMoved(bucketId, res.resourceId, ResourcePath("old.mp4"), ResourcePath("new.mp4")))
          _ <- bucket.processEvent(ResourceFileMetaChanged(bucketId, res.resourceId, 123L, None))
          _ <- bucket.processEvent(BucketDeleted(bucketId))
        yield {
          verify(ops, times(4)).generatePreviews(res)
          verifyNoMoreInteractions(ops)
          verify(store, times(3)).deleteDerived(res.resourceId)
          verify(store, times(1)).delete(StoreKey.Resource(res.path))
          verifyNoMoreInteractions(store)
        }

      test.unsafeRunSync()
    }

    "only publish ResourceModified when a rescan finds changes" in withContainers { container =>
      // The rescan streams rows while upserting, so it needs more than one pooled connection.
      Database.makePool(dbConfig(container).copy(poolSize = 4)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val ops       = mock[ResourceOperations](RETURNS_DEFAULTS)
        val meta      = ContentMeta(contentType = Some("text/plain"))
        val unchanged = newResource(BucketId(cfg.id), "same.txt").copy(contentMeta = meta)
        val changed   = newResource(BucketId(cfg.id), "changed.txt").copy(contentMeta = ContentMeta.empty)
        ops.contentMeta(ContentLocation.Resource(ResourcePath("same.txt"))) returns EitherT.pure[IO, ContentUnreadable](meta)
        ops.contentMeta(ContentLocation.Resource(ResourcePath("changed.txt"))) returns EitherT.pure[IO, ContentUnreadable](meta)
        val bucket    = makeBucket(cfg, db, published, Some(ops))

        val test =
          for
            _ <- db.insertResource(unchanged)
            _ <- db.insertResource(changed)
            _ <- bucket.reScanAllMetadata()
          yield published.get() shouldBe List(ResourceModified(changed.copy(contentMeta = meta)))

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }
    "reject an upload when video metadata cannot be read" in {
      val ops   = mock[ResourceOperations](RETURNS_DEFAULTS)
      val db    = mock[ResourceDatabase](RETURNS_DEFAULTS)
      val store = mock[ResourceStore](RETURNS_DEFAULTS)
      ops.contentMeta(any[ContentLocation]) returns EitherT.pure[IO, ContentUnreadable](ContentMeta(contentType = Some("video/mp4")))
      store.pathForUpload(any[ResourceId], any[String]) returns ResourcePath("broken.mp4")
      store.delete(any[StoreKey]) returns IO.unit
      db.deleteStagedUpload(any[BucketId], any[ResourcePath])(using any[Option[Session[IO]]]) returns IO.unit

      val config = localConfig(s"bucket-${UUID.randomUUID()}", Files.createTempDirectory("amony-bucket-spec"))
      val bucket = ResourceBucketImpl(
        config,
        1,
        db,
        mock[MessageTopic[ResourceEvent]](RETURNS_DEFAULTS),
        ops,
        store,
        mock[JobBus[ResourceJob]](RETURNS_DEFAULTS)
      )

      val result = bucket
        .uploadResource(UserId.system, "broken.mp4", Stream.emits("not a video".getBytes).covary[IO])
        .unsafeRunSync()

      result shouldBe Left(UploadError.InvalidContent("Uploaded video 'broken.mp4' could not be read"))
    }

    "clean up expired staged uploads from storage and database" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val path      = ResourcePath("orphaned.mp4")
        val file      = Files.writeString(dir.resolve("orphaned.mp4"), "bytes")

        val test =
          for
            _             <- db.insertStagedUpload(bucket.id, path)
            _             <- bucket.cleanupStagedUploads(java.time.Instant.now().minusSeconds(60))
            stillStaged   <- db.isStagedUpload(bucket.id, path)
            _              = stillStaged shouldBe true
            _              = Files.exists(file) shouldBe true
            _             <- bucket.cleanupStagedUploads(java.time.Instant.now().plusSeconds(60))
            cleanedStaged <- db.isStagedUpload(bucket.id, path)
          yield
            cleanedStaged shouldBe false
            Files.exists(file) shouldBe false

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }

    "update the database row and publish the event when persisting ResourceMovedAndModified" in withContainers { container =>
      Database.makePool(dbConfig(container)).use { pool =>
        val dir       = Files.createTempDirectory("amony-bucket-spec")
        val cfg       = localConfig(s"bucket-${UUID.randomUUID()}", dir)
        val db        = ResourceDatabase(pool)
        val published = new AtomicReference(List.empty[ResourceEvent])
        val bucket    = makeBucket(cfg, db, published)
        val res       = newResource(bucket.id, "old.mp4")
        val updated   = res.copy(path = ResourcePath("new.mp4"))
        val event     = ResourceMovedAndModified(res.resourceId, ResourcePath("old.mp4"), ResourcePath("new.mp4"), updated)

        val test =
          for
            _      <- db.insertResource(res)
            _      <- bucket.persistEvent(event)
            oldRow <- db.getResourceByPath(bucket.id, ResourcePath("old.mp4"))
            newRow <- db.getResourceByPath(bucket.id, ResourcePath("new.mp4"))
          yield
            oldRow shouldBe None
            newRow shouldBe Some(updated)
            published.get() shouldBe List(event)

        test.timeout(5.seconds)
      }.unsafeRunSync()
    }
  }

  "ResourceBucketImpl.titleFromFileName" should {

    "strip the extension and trim whitespace" in {
      ResourceBucketImpl.titleFromFileName("holiday video.mp4") shouldBe Some("holiday video")
      ResourceBucketImpl.titleFromFileName("my.clip.webm") shouldBe Some("my.clip")
      ResourceBucketImpl.titleFromFileName("README") shouldBe Some("README")
      ResourceBucketImpl.titleFromFileName("   ") shouldBe None
    }

    "cap long titles to 128 characters" in {
      ResourceBucketImpl.titleFromFileName(("a" * 200) + ".mp4") shouldBe Some("a" * 128)
    }
  }
