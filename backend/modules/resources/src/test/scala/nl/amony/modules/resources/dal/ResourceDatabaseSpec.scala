package nl.amony.modules.resources.dal

import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Random

import cats.effect.unsafe.implicits.global
import cats.effect.{IO, Resource}
import cats.implicits.*
import com.dimafeng.testcontainers.GenericContainer
import com.dimafeng.testcontainers.scalatest.TestContainerForAll
import io.circe.Json
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike
import org.testcontainers.containers.wait.strategy.Wait
import org.typelevel.otel4s.metrics.{Meter, MeterProvider}
import org.typelevel.otel4s.trace.{Tracer, TracerProvider}
import scribe.Logging
import skunk.codec.all.*
import skunk.implicits.*
import skunk.{Session, *}

import nl.amony.modules.auth.api.UserId
import nl.amony.modules.resources.api.*
import nl.amony.platform.database.{Database, DatabaseConfig}
import nl.amony.platform.messagebus.{MessageBus, MessageTopic, MessageTopicKey}

class ResourceDatabaseSpec extends AnyWordSpecLike with TestContainerForAll with Logging with Matchers {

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

  val alphabet = ('a' to 'z').toList

  def randomTag = alphabet(Random.nextInt(alphabet.size)).toString

  def randomString  = Random.alphanumeric.take(8).mkString
  def nextTimestamp = Math.max(0, Random.nextInt())

  private val videoToolScan = ToolScan(
    "ffprobe/1",
    Json.obj(
      "streams" -> Json.arr(
        Json.obj(
          "index"          -> Json.fromInt(0),
          "codec_name"     -> Json.fromString("h264"),
          "codec_type"     -> Json.fromString("video"),
          "width"          -> Json.fromInt(1920),
          "height"         -> Json.fromInt(1080),
          "duration"       -> Json.fromString("10.0"),
          "avg_frame_rate" -> Json.fromString("30/1")
        )
      )
    )
  )

  private val scannedVideoMeta = ContentMeta.scanned(videoToolScan).copy(contentType = Some("video/mp4"))

  def genResource(): ResourceInfo =
    val streamable           = List[Option[Boolean]](Some(true), Some(false), None)(Random.nextInt(3))
    ResourceInfo(
      bucketId           = BucketId(UUID.randomUUID().toString),
      resourceId         = ResourceId(UUID.randomUUID().toString),
      userId             = UserId.randomUser(),
      path               = ResourcePath(randomString),
      partialHash        = randomString,
      fullHash           = Some(randomString),
      fileKey            = Some(randomString),
      size               = Random.nextLong(),
      contentMeta        = scannedVideoMeta.copy(mediaProperties = scannedVideoMeta.mediaProperties.map {
        case video: VideoProperties => video.copy(streamable = streamable)
        case other                  => other
      }),
      tags               = Set.fill(Random.nextInt(5))(Tag.user(randomTag)),
      timeAdded          = Some(nextTimestamp),
      timeLastModified   = Some(nextTimestamp),
      title              = Some(randomString),
      description        = Some(randomString),
      thumbnailTimestamp = Some(nextTimestamp)
    )

  def genCollection(parentId: Option[CollectionId] = None, userId: UserId = UserId.randomUser()): Collection =
    Collection(
      id          = CollectionId(UUID.randomUUID()),
      parentId    = parentId,
      userId      = userId,
      name        = randomString,
      description = Some(randomString),
      tags        = Set.fill(Random.nextInt(5))(randomTag).map(Tag.user)
    )

  def configForContainer(container: GenericContainer, poolSize: Int = 3) =
    DatabaseConfig(
      host     = container.containerIpAddress,
      port     = container.mappedPort(5432),
      database = "test",
      username = "test",
      password = "test",
      poolSize = poolSize
    )

  private def withDatabasePool[A](poolSize: Int = 3)(test: Resource[IO, Session[IO]] => IO[A]): Unit =
    withContainers { container =>
      given tracer: Tracer[IO] = Tracer.noop[IO]
      given meter: Meter[IO]   = Meter.noop[IO]
      given MeterProvider[IO]  = MeterProvider.noop[IO]
      given TracerProvider[IO] = TracerProvider.noop[IO]

      Database.makePool(configForContainer(container, poolSize)).use(test).unsafeRunSync()
    }

  private def withDatabase(test: ResourceDatabase => IO[Unit]): Unit =
    withDatabasePool()(pool => test(ResourceDatabase(pool)))

  private def topicFor(pool: Resource[IO, Session[IO]], name: String): MessageTopic[ResourceEvent] =
    given MessageTopicKey[ResourceEvent] = MessageTopicKey(name, _.messageKey)
    MessageBus.postgres(pool).getTopic[ResourceEvent]

  private def eventCount(pool: Resource[IO, Session[IO]], name: String): IO[Long] =
    pool.use(_.prepare(sql"select count(*) from message_log where topic = $varchar".query(int8)).flatMap(_.unique(name)))

  private def resource(bucketId: BucketId): ResourceInfo =
    ResourceInfo(
      bucketId    = bucketId,
      resourceId  = ResourceId(UUID.randomUUID().toString),
      userId      = UserId.system,
      path        = ResourcePath("file.mp4"),
      partialHash = "test-hash",
      size        = 1L
    )

  "ResourceDatabase" when {

    "storing resources" should {

      "insert a resource row and retrieve it" in
        withDatabase(insertResourcesTest)

      "allow duplicate partial hashes" in
        withDatabase(duplicatePartialHashsTest)

      "stream resources while writing to the database" in
        withDatabase(streamWithNestedWritesTest)
    }

    "updating user metadata" should {

      "update user meta" in
        withDatabase(updateUserMetaTest)

      "bulk update tags" in
        withDatabase(updateResourceTagsTest)

      "preserve other owners' tags on user updates" in
        withDatabase(preserveOtherOwnersTest)

      "preserve raw tool metadata when its properties cannot be parsed" in
        withDatabase(unparsableContentMetaTest)
    }

    "managing collections" should {

      "manage collections" in
        withDatabase(collectionsTest)

      "manage collection resources" in
        withDatabase(collectionResourcesTest)
    }

    "publishing events" should {

      "commit the resource write and its event together" in withDatabasePool() { pool =>
        val db    = ResourceDatabase(pool)
        val name  = s"topic-${UUID.randomUUID()}"
        val topic = topicFor(pool, name)
        val res   = resource(BucketId("bucket"))

        for
          _     <- db.transact(s => db.upsertResource(res) >> topic.publish(s, ResourceModified(res)))
          found <- db.getResourceById(res.bucketId, res.resourceId)
          count <- eventCount(pool, name)
        yield
          found.map(_.resourceId) shouldBe Some(res.resourceId)
          count shouldBe 1
      }

      "roll back the resource write and its event together" in withDatabasePool() { pool =>
        val db    = ResourceDatabase(pool)
        val name  = s"topic-${UUID.randomUUID()}"
        val topic = topicFor(pool, name)
        val res   = resource(BucketId("bucket"))

        for
          _     <-
            db
              .transact(s => db.upsertResource(res) >> topic.publish(s, ResourceModified(res)) >> IO.raiseError(new RuntimeException("boom")))
              .attempt
          found <- db.getResourceById(res.bucketId, res.resourceId)
          count <- eventCount(pool, name)
        yield
          found shouldBe None
          count shouldBe 0
      }

      "reuse the active session across all database operations inside transact without acquiring extra pool connections" in withDatabasePool(
        poolSize = 1
      ) { pool =>
        val db     = ResourceDatabase(pool)
        val bucket = BucketId(s"bucket-${UUID.randomUUID()}")
        val res    = resource(bucket).copy(partialHash = "hash-1", tags = Set(Tag.user("initial")))

        val tx = db.transact { _ =>
          for
            _          <- db.insertResource(res)
            byId       <- db.getResourceById(bucket, res.resourceId)
            forUpdate  <- db.getResourceByIdForUpdate(bucket, res.resourceId)
            byHash     <- db.getResourceByPartialHash(bucket, "hash-1")
            byPath     <- db.getResourceByPath(bucket, res.path)
            afterMeta  <- db.updateUserMeta(bucket, res.resourceId, Some("title"), Some("desc"), TagOwner.User, List("a", "b"))
            afterTags  <- db.updateResourceTags(bucket, res.resourceId, Set(Tag.user("c")), Set(Tag.user("a")))
            afterThumb <- db.updateThumbnailTimestamp(bucket, res.resourceId, 1234)
            afterOwner <- db.setTagsForOwner(bucket, res.resourceId, TagOwner.System, List("sys"))
            _          <- db.move(bucket, res.resourceId, ResourcePath("moved.mp4"))
            moved      <- db.getResourceByPath(bucket, ResourcePath("moved.mp4"))
            size       <- db.bucketSize(bucket)
            _          <- db.deleteResource(bucket, res.resourceId)
            afterDel   <- db.getResourceById(bucket, res.resourceId)
          yield
            byId.map(_.resourceId) shouldBe Some(res.resourceId)
            forUpdate.map(_.resourceId) shouldBe Some(res.resourceId)
            byHash.map(_.resourceId) shouldBe List(res.resourceId)
            byPath.map(_.resourceId) shouldBe Some(res.resourceId)
            afterMeta.flatMap(_.title) shouldBe Some("title")
            afterTags.map(_.userLabels) shouldBe Some(Set("b", "c"))
            afterThumb.flatMap(_.thumbnailTimestamp) shouldBe Some(1234)
            afterOwner.flatMap(_.labelsByOwner.get(TagOwner.System)) shouldBe Some(Set("sys"))
            moved.map(_.path) shouldBe Some("moved.mp4")
            size shouldBe 1L
            afterDel shouldBe None
        }

        tx.timeout(5.seconds)
      }
    }
  }

  def uniquePathConstraint(db: ResourceDatabase): IO[Unit] = {
    val resourceA = genResource()
    val resourceB = genResource().copy(bucketId = resourceA.bucketId, path = resourceA.path)
    for
      _ <- db.insertResource(resourceA)
      _ <- db.insertResource(resourceB)
    yield ()
  }

  def updateUserMetaTest(db: ResourceDatabase): IO[Unit] = {

    val resource = genResource()
    val updated  = resource.copy(
      title       = Some("new title"),
      description = Some("new description"),
      tags        = Set("update-a", "update-b", "update-c").map(Tag.user)
    )

    for
      _      <- db.insertResource(resource)
      locked <- db.transact(_ => db.getResourceByIdForUpdate(resource.bucketId, resource.resourceId))
      _      <- db.updateUserMeta(resource.bucketId, resource.resourceId, updated.title, updated.description, TagOwner.User, updated.userLabels.toList)
      result <- db.getResourceById(resource.bucketId, resource.resourceId)
    yield {
      locked shouldBe Some(resource)
      result.flatMap(_.title) shouldBe updated.title
      result.flatMap(_.description) shouldBe updated.description
      result.map(_.tags) shouldBe Some(updated.tags)
    }
  }

  def updateResourceTagsTest(db: ResourceDatabase): IO[Unit] = {
    val resource = genResource().copy(tags = Set("keep", "drop").map(Tag.user))

    for
      _       <- db.insertResource(resource)
      updated <- db.updateResourceTags(resource.bucketId, resource.resourceId, Set(Tag.user("add")), Set(Tag.user("drop")))
      result  <- db.getResourceById(resource.bucketId, resource.resourceId)
      missing <- db.updateResourceTags(resource.bucketId, ResourceId(UUID.randomUUID().toString), Set(Tag.user("add")), Set.empty)
    yield {
      updated.map(_.userLabels) shouldBe Some(Set("keep", "add"))
      result.map(_.userLabels) shouldBe Some(Set("keep", "add"))
      missing shouldBe None
    }
  }

  def preserveOtherOwnersTest(db: ResourceDatabase): IO[Unit] = {
    val resource = genResource().copy(tags = Set("user-a", "user-b").map(Tag.user) + Tag.system("sys-a"))

    for
      _        <- db.insertResource(resource)
      stored   <- db.getResourceById(resource.bucketId, resource.resourceId)
      _        <- db.updateUserMeta(resource.bucketId, resource.resourceId, None, None, TagOwner.User, List("user-c"))
      replaced <- db.getResourceById(resource.bucketId, resource.resourceId)
      _        <- db.updateResourceTags(resource.bucketId, resource.resourceId, Set(Tag.user("user-d")), Set(Tag.user("user-c")))
      merged   <- db.getResourceById(resource.bucketId, resource.resourceId)
      _        <- db.setTagsForOwner(resource.bucketId, resource.resourceId, TagOwner.System, List("sys-b"))
      retagged <- db.getResourceById(resource.bucketId, resource.resourceId)
      _        <- db.updateUserMeta(resource.bucketId, resource.resourceId, None, None, TagOwner.User, List.empty)
      cleared  <- db.getResourceById(resource.bucketId, resource.resourceId)
    yield {
      stored.map(_.tags) shouldBe Some(resource.tags)
      replaced.map(_.userLabels) shouldBe Some(Set("user-c"))
      replaced.flatMap(_.labelsByOwner.get(TagOwner.System)) shouldBe Some(Set("sys-a"))
      merged.map(_.userLabels) shouldBe Some(Set("user-d"))
      merged.flatMap(_.labelsByOwner.get(TagOwner.System)) shouldBe Some(Set("sys-a"))
      retagged.map(_.userLabels) shouldBe Some(Set("user-d"))
      retagged.flatMap(_.labelsByOwner.get(TagOwner.System)) shouldBe Some(Set("sys-b"))
      cleared.map(_.userLabels) shouldBe Some(Set.empty)
      cleared.flatMap(_.labelsByOwner.get(TagOwner.System)) shouldBe Some(Set("sys-b"))
    }
  }

  def unparsableContentMetaTest(db: ResourceDatabase): IO[Unit] = {
    val scan     = ToolScan("unknown-tool/1", Json.obj("output" -> Json.fromString("raw")))
    val resource = genResource().copy(contentMeta = ContentMeta.scanned(scan).copy(contentType = Some("video/mp4")))

    for
      _      <- db.insertResource(resource)
      stored <- db.getResourceById(resource.bucketId, resource.resourceId)
      _      <- db.updateUserMeta(resource.bucketId, resource.resourceId, Some("new title"), None, TagOwner.User, List.empty)
      after  <- db.getResourceById(resource.bucketId, resource.resourceId)
    yield {
      stored.flatMap(_.basicContentProperties) shouldBe None
      stored.flatMap(_.contentMeta.toolScan) shouldBe Some(scan)
      stored.flatMap(_.contentType) shouldBe Some("video/mp4")
      stored.flatMap(_.streamable) shouldBe None
      after.flatMap(_.contentMeta.toolScan) shouldBe Some(scan)
    }
  }

  def duplicatePartialHashsTest(db: ResourceDatabase): IO[Unit] = {
    val resourceA = genResource()
    val resourceB = resourceA.copy(resourceId = ResourceId(UUID.randomUUID().toString), bucketId = resourceA.bucketId)

    for
      _             <- db.insertResource(resourceA)
      _             <- db.insertResource(resourceB.copy(partialHash = resourceA.partialHash)) // This should not throw an error
      byPartialHash <- db.getResourceByPartialHash(resourceA.bucketId, resourceA.partialHash)
    yield byPartialHash should contain theSameElementsAs List(resourceA, resourceB)
  }

  def insertResourcesTest(db: ResourceDatabase): IO[Unit] = {

    def insertIdentityCheck(resource: ResourceInfo) =
      for
        _        <- db.insertResource(resource)
        returned <- db.getResourceById(resource.bucketId, resource.resourceId)
      yield Some(resource) shouldBe returned

    def upsertIdentityCheck(resource: ResourceInfo) =
      for
        _             <- db.upsertResource(resource)
        byId          <- db.getResourceById(resource.bucketId, resource.resourceId)
        byPartialHash <- db.getResourceByPartialHash(resource.bucketId, resource.partialHash)
      yield {
        byId shouldBe Some(resource)
        byPartialHash shouldBe List(resource)
      }

    def deleteCheck(resourceInfo: ResourceInfo) =
      for
        _      <- db.deleteResource(resourceInfo.bucketId, resourceInfo.resourceId)
        result <- db.getResourceById(resourceInfo.bucketId, resourceInfo.resourceId)
      yield result shouldBe None

    def validateAll(expected: List[ResourceInfo]) =
      db.getAll(BucketId("test")).map {
        inserted =>
          logger.info(s"validated: ${inserted.size}")
          inserted should contain theSameElementsAs expected
      }

    val inserted  = List.fill(32)(genResource().copy(bucketId = BucketId("test")))
    val updated   = inserted.map(orig => genResource().copy(bucketId = orig.bucketId, resourceId = orig.resourceId))
    val shuffled  = scala.util.Random.shuffle(updated)
    val toDelete  = shuffled.take(16)
    val remaining = shuffled.drop(16)

    val insertChecks = inserted.map(insertIdentityCheck).sequence >> validateAll(inserted)
    val upsertChecks = updated.map(upsertIdentityCheck).sequence >> validateAll(updated)
    val deleteChecks = toDelete.map(deleteCheck).sequence >> validateAll(remaining)

    insertChecks >> upsertChecks >> deleteChecks >> IO.unit
  }

  def collectionsTest(db: ResourceDatabase): IO[Unit] = {
    val root    = genCollection()
    val child   = genCollection(parentId = Some(root.id))
    val updated = root.copy(description = Some("updated description"), tags = Set("root-a", "root-b").map(Tag.user))

    for
      _           <- db.insertCollection(root)
      _           <- db.insertCollection(child)
      fetchedRoot <- db.getCollectionById(root.id)
      children    <- db.getCollectionsByParentId(Some(root.id))
      roots       <- db.getCollectionsByParentId(None)
      _           <- db.upsertCollection(updated)
      fetchedUp   <- db.getCollectionById(root.id)
      _           <- db.deleteCollection(root.id)
      childAfter  <- db.getCollectionById(child.id)
    yield {
      fetchedRoot shouldBe Some(root)
      children should contain only child
      roots should contain(root)
      fetchedUp shouldBe Some(updated)
      childAfter shouldBe None
    }
  }

  def streamWithNestedWritesTest(db: ResourceDatabase): IO[Unit] = {
    val bucket    = BucketId("stream-test")
    val resources = List.fill(200)(genResource().copy(bucketId = bucket))
    for
      _   <- resources.traverse_(db.insertResource)
      _   <- db.getStream(bucket).evalMap(resource => db.upsertResource(resource.copy(title = Some("updated")))).compile.drain.timeout(30.seconds)
      all <- db.getAll(bucket)
    yield all.size shouldBe 200
  }

  def collectionResourcesTest(db: ResourceDatabase): IO[Unit] = {
    val resource   = genResource().copy(bucketId = BucketId("test"))
    val collection = genCollection()

    for
      _                      <- db.insertResource(resource)
      _                      <- db.insertCollection(collection)
      _                      <- db.addResourceToCollection(collection.id, resource.bucketId, resource.resourceId)
      collectionsForResource <- db.getCollectionsForResource(resource.bucketId, resource.resourceId)
      resourcesInCollection  <- db.getResourcesInCollection(collection.id)
      _                      <- db.removeResourceFromCollection(collection.id, resource.bucketId, resource.resourceId)
      collectionsAfter       <- db.getCollectionsForResource(resource.bucketId, resource.resourceId)
    yield {
      collectionsForResource should contain only collection
      resourcesInCollection should contain only resource
      collectionsAfter shouldBe Nil
    }
  }
}
