package nl.amony.modules.search.solr

import java.nio.file.Files

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import org.apache.solr.common.SolrDocument
import org.apache.solr.common.params.CommonParams
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

import nl.amony.modules.auth.api.UserId
import nl.amony.modules.resources.api.*
import nl.amony.modules.search.SolrConfig
import nl.amony.modules.search.api.SortDirection.Desc
import nl.amony.modules.search.api.SortField.Random
import nl.amony.modules.search.api.{ContentTypeGroup, Query, SortOption, UploadDateRange, VisibilityAccess}

class SolrSearchServiceSpec extends AnyWordSpecLike with Matchers {

  private val search = SolrSearchService(SolrConfig(path = "", commitWithinMillis = 0), null)

  private def makeResource(index: Int, timeAdded: Long = 1000L, tags: Set[String] = Set.empty): ResourceInfo =
    ResourceInfo(
      bucketId         = BucketId("media"),
      resourceId       = ResourceId(f"res-$index%04d"),
      userId           = UserId.randomUser(),
      path             = ResourcePath(f"videos/clip-$index%04d.mp4"),
      size             = 1000L + index,
      partialHash      = f"hash-$index%04d",
      contentMeta      = ContentMeta.indexed(
        mediaProperties = Some(VideoProperties(1920, 1080, 30.0f, 60, Some("h264"), streamable = Some(true))),
        contentType     = Some("video/mp4")
      ),
      timeAdded        = Some(timeAdded),
      timeLastModified = Some(timeAdded),
      tags             = tags.map(Tag.user)
    )

  private def withEmbeddedSolr[A](test: (SolrIndexer, SolrSearchService) => IO[A]): A = {
    val tempDir = Files.createTempDirectory("amony-solr-spec-")
    val config  = SolrConfig(path = tempDir.toString, commitWithinMillis = 0)
    SolrResource
      .make(config)
      .use { solrClient =>
        val indexer       = SolrIndexer(config, solrClient)
        val searchService = SolrSearchService(config, solrClient)
        test(indexer, searchService)
      }
      .unsafeRunSync()
  }

  "SolrSearchService" when {

    "reading a resource" should {
      "reject documents without a partial hash" in {
        val document = new SolrDocument()
        document.setField(SolrSchema.FieldNames.id, "resource-id")

        val error = intercept[IllegalArgumentException](search.toResource(document))
        error.getMessage shouldBe "Solr resource 'resource-id' is missing field 'partial_hash_s'"
      }
    }

    "searching by text query" should {

      "match both path and title with an OR when a query is given" in {
        val query = search.toSolrQuery(Query(n = 1, q = Some("holiday"))).get(CommonParams.Q)

        query shouldBe s"(${SolrSchema.FieldNames.path}:*holiday* OR ${SolrSchema.FieldNames.title}:*holiday*)"
      }

      "match all documents when no query is given" in {
        val query = search.toSolrQuery(Query(n = 1, q = None)).get(CommonParams.Q)

        query shouldBe s"${SolrSchema.FieldNames.path}:*"
      }
    }

    "filtering on thumbnails" should {

      "only return videos without a thumbnail timestamp when noThumbnail is set" in {
        val query = search.toSolrQuery(Query(n = 1, noThumbnail = Some(true))).get(CommonParams.Q)

        query should include("resource_type_s:video")
        query should include("-thumbnailtimestamp_i:[* TO *]")
      }

      "not filter on thumbnail timestamps by default" in {
        search.toSolrQuery(Query(n = 1)).get(CommonParams.Q) should not include "thumbnailtimestamp_i"
      }
    }

    "filtering on content types" should {

      "filter on a content type prefix when a content type group is selected" in {
        val query = search.toSolrQuery(Query(n = 1, contentTypes = Set(ContentTypeGroup.Image))).get(CommonParams.Q)

        query should include("content_type_s:image*")
        query should not include "content_type_s:video*"
      }

      "combine selected content type groups with an OR" in {
        val query = search.toSolrQuery(Query(n = 1, contentTypes = Set(ContentTypeGroup.Image, ContentTypeGroup.Video))).get(CommonParams.Q)

        query should include("(content_type_s:image* OR content_type_s:video*)")
      }

      "treat other as everything that is neither image nor video" in {
        val query = search.toSolrQuery(Query(n = 1, contentTypes = Set(ContentTypeGroup.Other))).get(CommonParams.Q)

        query should include("(-content_type_s:image* AND -content_type_s:video*)")
      }

      "not filter on content type when all groups are selected" in {
        search.toSolrQuery(Query(n = 1, contentTypes = ContentTypeGroup.values.toSet)).get(CommonParams.Q) should not include "content_type_s"
      }
    }

    "filtering on tags" should {

      "require every included tag" in {
        val query = search.toSolrQuery(Query(n = 1, includeTags = Set("cats", "dogs"))).get(CommonParams.Q)

        query should include("tags_ss:cats AND tags_ss:dogs")
      }

      "not filter on tags when none are included" in {
        search.toSolrQuery(Query(n = 1)).get(CommonParams.Q) should not include "tags_ss"
      }
    }

    "filtering on visibility" should {

      "apply visibility updates to the index without a full reindex" in {
        withEmbeddedSolr { (indexer, searchService) =>
          val resource    = makeResource(1)
          val owner       = resource.userId
          val privateCopy = resource.copy(visibility = Visibility.Private)

          for
            _         <- indexer.indexAll(fs2.Stream.emits(List(resource)))
            _         <- indexer.forceCommit()
            before    <- searchService.searchMedia(Query(n = 10, visibilityAccess = VisibilityAccess.PublicOrOwn(None)))
            _         <- indexer.processEvent(ResourceVisibilityUpdated(privateCopy, Visibility.Public))
            _         <- indexer.forceCommit()
            anonymous <- searchService.searchMedia(Query(n = 10, visibilityAccess = VisibilityAccess.PublicOrOwn(None)))
            asOwner   <- searchService.searchMedia(Query(n = 10, visibilityAccess = VisibilityAccess.PublicOrOwn(Some(owner))))
            internal  <- searchService.searchMedia(Query(n = 10))
          yield
            before.results.map(_.visibility) shouldBe List(Visibility.Public)
            anonymous.results shouldBe empty
            asOwner.results.map(_.resourceId) shouldBe List(resource.resourceId)
            asOwner.results.map(_.visibility) shouldBe List(Visibility.Private)
            internal.results.map(_.resourceId) shouldBe List(resource.resourceId)
        }
      }
    }

    "sorting randomly with a seed" should {

      "generate a deterministic function query sort clause instead of random_seed" in {
        val sortParam = search.toSolrQuery(Query(n = 1, sort = Some(SortOption(Random(12345), Desc)))).get(CommonParams.SORT)
        sortParam should include("mod(sum(product(hash_a_i,")
      }

      "preserve the exact random order across commits when tags or paths are updated, and preserve relative order when new items are added" in {
        withEmbeddedSolr { (indexer, searchService) =>
          val initialResources = (1 to 30).map(i => makeResource(i, timeAdded = 1000L)).toList
          val seed             = 12345
          val randomSort       = Some(SortOption(Random(seed), Desc))

          for
            _        <- indexer.indexAll(fs2.Stream.emits(initialResources))
            _        <- indexer.forceCommit()
            baseline <- searchService.searchMedia(Query(n = 30, sort = randomSort))
            baseIds   = baseline.results.map(_.resourceId)

            // Different seed produces a different permutation
            otherSeed <- searchService.searchMedia(Query(n = 30, sort = Some(SortOption(Random(54321), Desc))))
            _          = otherSeed.results.map(_.resourceId) should not equal baseIds
            _          = otherSeed.results.map(_.resourceId).toSet shouldBe baseIds.toSet

            // Fetch page 1 (items 0..9) before any index changes
            page1 <- searchService.searchMedia(Query(n = 10, offset = Some(0), sort = randomSort))

            // Simulate user adding a tag to an existing resource and committing
            updatedResource = initialResources.head.copy(tags = Set(Tag.user("favorite")))
            _              <- indexer.processEvent(ResourceUserMetaUpdated(updatedResource, None, None, Set(Tag.user("favorite")), Set.empty))
            _              <- indexer.forceCommit()

            // Simulate moving a resource (atomic update) and committing
            movedResource = initialResources(1)
            _            <- indexer.processEvent(ResourceMoved(
                              movedResource.bucketId,
                              movedResource.resourceId,
                              movedResource.path,
                              ResourcePath("videos/moved.mp4")
                            ))
            _            <- indexer.forceCommit()

            // Fetch page 2 (items 10..19) and page 3 (items 20..29) after the commits
            page2 <- searchService.searchMedia(Query(n = 10, offset = Some(10), sort = randomSort))
            page3 <- searchService.searchMedia(Query(n = 10, offset = Some(20), sort = randomSort))

            pagedIds = (page1.results ++ page2.results ++ page3.results).map(_.resourceId)
            _        = pagedIds shouldBe baseIds
            _        = pagedIds.distinct.size shouldBe 30

            // Simulate uploading new resources after the scroll session started (timeAdded = 2000L)
            newResources = (31 to 40).map(i => makeResource(i, timeAdded = 2000L)).toList
            _           <- indexer.indexAll(fs2.Stream.emits(newResources))
            _           <- indexer.forceCommit()

            // Relative order of the original 30 resources is completely unchanged even without a date filter
            allAfterUpload <- searchService.searchMedia(Query(n = 40, sort = randomSort))
            _               = allAfterUpload.results.map(_.resourceId).filter(baseIds.toSet) shouldBe baseIds

            // With an uploadDateRange ceiling matching the session start, offset pagination across the upload has zero repeats or skips
            sessionRange      = UploadDateRange(min = None, max = Some(1000L))
            page2AfterUpload <- searchService.searchMedia(Query(n = 10, offset = Some(10), sort = randomSort, uploadDateRange = sessionRange))
            page3AfterUpload <- searchService.searchMedia(Query(n = 10, offset = Some(20), sort = randomSort, uploadDateRange = sessionRange))
            _                 = (page1.results ++ page2AfterUpload.results ++ page3AfterUpload.results).map(_.resourceId) shouldBe baseIds

            // Simulate deleting a resource from page 1 while scrolling
            deletedPage1Id      = page1.results.head.resourceId
            deletedResource     = initialResources.find(_.resourceId == deletedPage1Id).get
            _                  <- indexer.processEvent(ResourceDeleted(deletedResource))
            _                  <- indexer.forceCommit()
            allAfterDelete     <- searchService.searchMedia(Query(n = 30, sort = randomSort, uploadDateRange = sessionRange))
            _                   = allAfterDelete.results.map(_.resourceId) shouldBe baseIds.filterNot(_ == deletedPage1Id)
            page2AfterDelete   <- searchService.searchMedia(Query(n = 10, offset = Some(10), sort = randomSort, uploadDateRange = sessionRange))
            page3AfterDelete   <- searchService.searchMedia(Query(n = 10, offset = Some(20), sort = randomSort, uploadDateRange = sessionRange))
            pagedIdsAfterDelete = (page1.results ++ page2AfterDelete.results ++ page3AfterDelete.results).map(_.resourceId)
            // Hard deletion shifts offset left by 1 (skipping baseIds(10)), but never causes any duplicate results
            _                   = pagedIdsAfterDelete.distinct.size shouldBe pagedIdsAfterDelete.size
            _                   = pagedIdsAfterDelete shouldBe (baseIds.take(10) ++ baseIds.drop(11))
          yield ()
        }
      }
    }
  }
}
