package nl.amony.modules.search

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import scribe.Logging
import sttp.tapir.AnyEndpoint

import nl.amony.modules.auth.api.ApiSecurity
import nl.amony.modules.resources.api.{BucketRegistry, ResourceIndex}
import nl.amony.modules.search.api.{Query, SearchIndexer, SearchService}
import nl.amony.modules.search.http.SearchRoutes
import nl.amony.modules.search.solr.{SolrIndexer, SolrResource, SolrSearchService}
import nl.amony.platform.tapir.ServerEndpoints

/**
 * Wires the search module: the Solr-backed search service and indexer, the search endpoints, and the [[ResourceIndex]]
 * adapter consumed by the resources module.
 */
class SearchModule(config: SearchConfig, val searchService: SearchService, val indexer: SearchIndexer) extends Logging:

  val resourceIndex: ResourceIndex = new SearchResourceIndex(searchService, indexer)

  /** Populates an empty external index from the database, e.g. after moving Solr to a fresh volume. */
  def ensureIndexed(buckets: BucketRegistry): IO[Unit] =
    searchService.searchAll(Query(n = 1)).take(1).compile.toList.flatMap {
      case Nil =>
        buckets.all.flatMap { all =>
          logger.info(s"Search index is empty, re-indexing ${all.size} bucket(s)")
          all.traverse_(resourceIndex.reindex)
        }
      case _   => IO.unit
    }

  def routes(buckets: BucketRegistry)(using apiSecurity: ApiSecurity): ServerEndpoints[IO] =
    SearchRoutes.apply(searchService, config, buckets)

object SearchModule:

  def endpoints: List[AnyEndpoint] = SearchRoutes.endpoints

  def resource(config: SearchConfig): Resource[IO, SearchModule] =
    SolrResource.make(config.solr).map { solr =>
      new SearchModule(config, new SolrSearchService(config.solr, solr), new SolrIndexer(config.solr, solr))
    }
