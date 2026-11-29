package nl.amony.modules.search

import java.time.Instant
import scala.collection.mutable

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import fs2.Stream
import org.mockito.IdiomaticMockito.returns
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.scalatest.MockitoSugar
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

import nl.amony.modules.auth.api.UserId
import nl.amony.modules.resources.api.*
import nl.amony.modules.search.api.{Query, SearchIndexer, SearchResult, SearchService}

class SearchModuleSpec extends AnyWordSpecLike with Matchers with MockitoSugar:

  private val config = SearchConfig(10, 128, SolrConfig("", 0, Some("http://solr:8983/solr")))

  private class StubSearchService(documents: Stream[IO, ResourceInfo]) extends SearchService:
    override def searchMedia(query: Query): IO[SearchResult]       = IO.pure(SearchResult(0, 0, Nil, Map.empty))
    override def searchAll(query: Query): Stream[IO, ResourceInfo] = documents

  private class StubBucketRegistry(buckets: List[ResourceBucket]) extends BucketRegistry:
    override def get(bucketId: BucketId): IO[Option[ResourceBucket]]                                             = IO.pure(buckets.find(_.id == bucketId))
    override def all: IO[List[ResourceBucket]]                                                                   = IO.pure(buckets)
    override def getConfig(bucketId: BucketId): IO[Option[StoredBucket]]                                         = IO.pure(None)
    override def allConfigs: IO[List[StoredBucket]]                                                              = IO.pure(Nil)
    override def create(config: ResourceBucketConfig): IO[Either[BucketError, Unit]]                             = IO.pure(Right(()))
    override def update(config: ResourceBucketConfig, expectedUpdatedAt: Instant): IO[Either[BucketError, Unit]] = IO.pure(Right(()))
    override def delete(bucketId: BucketId, force: Boolean): IO[Either[BucketError, Unit]]                       = IO.pure(Right(()))

  private class RecordingIndexer extends SearchIndexer:
    val deletedBuckets: mutable.ListBuffer[BucketId] = mutable.ListBuffer.empty
    var indexedStreams: Int                          = 0
    var committed: Boolean                           = false

    override def processEvent(event: ResourceEvent): IO[Unit]            = IO.unit
    override def indexAll(resources: Stream[IO, ResourceInfo]): IO[Unit] = IO(indexedStreams += 1)
    override def index(resource: ResourceInfo): IO[Unit]                 = IO.unit
    override def deleteBucket(bucketId: BucketId): IO[Unit]              = IO(deletedBuckets += bucketId)
    override def forceCommit(): IO[Unit]                                 = IO { committed = true }

  private def bucket(id: String): ResourceBucket =
    val bucket = mock[ResourceBucket](RETURNS_DEFAULTS)
    bucket.id returns BucketId(id)
    bucket.getAllResources returns Stream.empty
    bucket

  "SearchModule.ensureIndexed" when {

    "the index is empty" should {

      "re-index every bucket" in {
        val indexer = new RecordingIndexer
        val module  = new SearchModule(config, new StubSearchService(Stream.empty), indexer)

        module.ensureIndexed(new StubBucketRegistry(List(bucket("b1"), bucket("b2")))).unsafeRunSync()

        indexer.deletedBuckets.toList shouldBe List(BucketId("b1"), BucketId("b2"))
        indexer.indexedStreams shouldBe 2
        indexer.committed shouldBe true
      }
    }

    "the index already contains documents" should {

      "leave the index alone" in {
        val document = ResourceInfo(
          bucketId    = BucketId("b1"),
          resourceId  = ResourceId("r1"),
          userId      = UserId("u1"),
          path        = ResourcePath("video.mp4"),
          size        = 1L,
          partialHash = "hash"
        )
        val indexer  = new RecordingIndexer
        val module   = new SearchModule(config, new StubSearchService(Stream.emit(document)), indexer)

        module.ensureIndexed(new StubBucketRegistry(Nil)).unsafeRunSync()

        indexer.deletedBuckets shouldBe empty
        indexer.indexedStreams shouldBe 0
        indexer.committed shouldBe false
      }
    }
  }
