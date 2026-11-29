package nl.amony.modules.search.solr

import java.nio.file.{Files, Path}
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import org.apache.solr.client.solrj.SolrClient
import org.apache.solr.client.solrj.embedded.EmbeddedSolrServer
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient
import org.apache.solr.client.solrj.request.SolrQuery
import org.apache.solr.core.CoreContainer
import scribe.Logging

import nl.amony.modules.search.SolrConfig
import nl.amony.modules.search.solr.SolrResource.logger

private[search] object SolrResource extends Logging {

  private val solrTarGzResource = "/solr.tar.gz"
  private val collections       = Seq(SolrSchema.collectionName)

  private val externalConnectAttempts = 60
  private val externalConnectDelay    = 1.second

  def make(config: SolrConfig): Resource[IO, SolrClient] =
    config.externalUrl match
      case Some(url) => external(url)
      case None      => embedded(config)

  private def external(url: String): Resource[IO, SolrClient] =
    val closing = new AtomicBoolean(false)

    Resource.make {
      IO.blocking {
        logger.info(s"Connecting to external Solr at: $url")
        HttpJdkSolrClient
          .Builder(url)
          .withConnectionTimeout(5, TimeUnit.SECONDS)
          .withRequestTimeout(30, TimeUnit.SECONDS)
          .build()
      }.flatMap { solr =>
        waitUntilReady(solr).handleErrorWith { error =>
          IO.blocking(solr.close()) >> IO.raiseError(error)
        }.as(solr)
      }
    }(solr => close(solr, closing))

  private def embedded(config: SolrConfig): Resource[IO, SolrClient] =
    val closing = new AtomicBoolean(false)

    Resource.make(IO.blocking {
      val solrHome: Path = Path.of(config.path).toAbsolutePath.normalize()
      logger.info(s"Solr home: $solrHome")

      if Files.exists(solrHome) && !Files.isDirectory(solrHome) then
        throw new RuntimeException(s"Solr home is not a directory: $solrHome")

      if !Files.exists(solrHome) || Files.list(solrHome).findAny().isEmpty then {
        logger.info(s"Solr directory does not exists or is empty. Extracting config at: $solrHome")
        TarGzExtractor.extractResourceTarGz(solrTarGzResource, solrHome)
      }

      System.getProperties.setProperty("solr.data.dir", solrHome.toAbsolutePath.toString)
      System.getProperties.setProperty("solr.opentelemetry.enabled", "false")

      val container = new CoreContainer(solrHome, new Properties())
      container.load()
      new EmbeddedSolrServer(container, null)
    })(solr => close(solr, closing))

  private def waitUntilReady(solr: SolrClient, attempts: Int = externalConnectAttempts): IO[Unit] =
    IO.blocking(solr.query(SolrSchema.collectionName, new SolrQuery("*:*").setRows(0))).void.handleErrorWith { error =>
      if attempts <= 0 then IO.raiseError(error)
      else
        IO(logger.warn(s"Solr is not ready yet, retrying in ${externalConnectDelay.toSeconds}s: ${error.getMessage}")) >>
          IO.sleep(externalConnectDelay) >>
          waitUntilReady(solr, attempts - 1)
    }

  private def close(solr: SolrClient, closing: AtomicBoolean): IO[Unit] =
    IO.blocking {
      if closing.compareAndSet(false, true) then
        try {
          logger.warn("Shutting down solr")
          collections.foreach(collectionName => solr.commit(collectionName))
          solr.close()
        } catch {
          case e: Exception => logger.error("Error while closing solr", e)
        }
    }
}
