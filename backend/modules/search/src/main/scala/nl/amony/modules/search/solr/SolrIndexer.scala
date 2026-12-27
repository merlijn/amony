package nl.amony.modules.search.solr

import scala.jdk.CollectionConverters.*

import cats.effect.IO
import fs2.Chunk
import org.apache.solr.client.solrj.SolrClient
import org.apache.solr.client.solrj.util.ClientUtils
import org.apache.solr.common.SolrInputDocument

import nl.amony.modules.resources.api.*
import nl.amony.modules.search.SolrConfig
import nl.amony.modules.search.api.SearchIndexer
import nl.amony.modules.search.solr.SolrSchema.*

/** Writes resource changes to the Solr collection. */
private[search] class SolrIndexer(config: SolrConfig, solr: SolrClient) extends SearchIndexer with SolrLogging {

  private[solr] def toSolrDocument(resource: ResourceInfo): SolrInputDocument = {

    val solrInputDocument: SolrInputDocument = new SolrInputDocument()
    val (randomA, randomB)                   = StableRandomSort.coordinates(resource.resourceId)

    solrInputDocument.addField(FieldNames.id, resource.resourceId)
    solrInputDocument.addField(FieldNames.randomA, randomA)
    solrInputDocument.addField(FieldNames.randomB, randomB)
    solrInputDocument.addField(FieldNames.bucketId, resource.bucketId)
    solrInputDocument.addField(FieldNames.userId, resource.userId.toString)
    solrInputDocument.addField(FieldNames.visibility, resource.visibility.wire)
    solrInputDocument.addField(FieldNames.path, resource.path)
    solrInputDocument.addField(FieldNames.filesize, resource.size)
    solrInputDocument.addField(FieldNames.partialHash, resource.partialHash)
    resource.fileKey.foreach(fileKey => solrInputDocument.addField(FieldNames.fileKey, fileKey))

    // Only user-owned tags are indexed and faceted. System tags stay out of SearchResult for now;
    // URL-passed tags are therefore assumed to have owner=user.
    val userLabels = resource.userLabels
    val maybeTags  = Option.when(userLabels.nonEmpty)(userLabels)
    maybeTags.foreach(tags => solrInputDocument.addField(FieldNames.tags, tags.toList.asJava))

    resource.thumbnailTimestamp.foreach(timestamp => solrInputDocument.addField(FieldNames.thumbnailTimestamp, timestamp))
    resource.title.foreach(title => solrInputDocument.addField(FieldNames.title, title))
    resource.description.foreach(description => solrInputDocument.addField(FieldNames.description, description))
    resource.timeAdded.foreach(created => solrInputDocument.addField(FieldNames.timeAdded, created))
    resource.timeLastModified.foreach(lastModified => solrInputDocument.addField(FieldNames.lastModified, lastModified))
    resource.contentType.foreach(contentType => solrInputDocument.addField(FieldNames.contentType, contentType))

    resource.basicContentProperties match {
      case Some(ImageProperties(w, h, _)) =>
        solrInputDocument.addField(FieldNames.width, w)
        solrInputDocument.addField(FieldNames.height, h)
        solrInputDocument.addField(FieldNames.resourceType, "image")
      case Some(video: VideoProperties)   =>
        solrInputDocument.addField(FieldNames.width, video.width)
        solrInputDocument.addField(FieldNames.height, video.height)
        solrInputDocument.addField(FieldNames.duration, video.durationInMillis)
        video.codec.foreach(codec => solrInputDocument.addField(FieldNames.videoCodec, codec))
        solrInputDocument.addField(FieldNames.fps, video.fps)
        solrInputDocument.addField(FieldNames.resourceType, "video")
        video.streamable.foreach(streamable =>
          solrInputDocument.addField(FieldNames.streamable, if streamable then "true" else "false")
        )
      case _                              =>
    }

    logger.debug(s"Indexing document: $solrInputDocument")

    solrInputDocument
  }

  private def insert(resource: ResourceInfo, commitWithinMs: Int = config.commitWithinMillis) =
    try {
      logger.debug(s"Indexing media: ${resource.path}")
      val solrInputDocument = toSolrDocument(resource)
      solr.add(collectionName, solrInputDocument, commitWithinMs).getStatus
    } catch { case e: Exception => logger.error("Exception while trying to index document to solr", e) }

  private def insertAll(resources: Chunk[ResourceInfo], commitWithinMs: Int = config.commitWithinMillis) =
    try {
      logger.debug(s"Indexing batch of media, size: ${resources.size}")
      val solrInputDocuments = resources.map(toSolrDocument).asJava
      solr.add(collectionName, solrInputDocuments, commitWithinMs).getStatus
    } catch { case e: Exception => logger.error("Exception while trying to index documents to solr", e) }

  override def processEvent(event: ResourceEvent): IO[Unit] =
    logger.debug(s"Processing event: $event")

    def atomicUpdate(resourceId: ResourceId, field: String, value: Any): Unit =
      val solrDocument = new SolrInputDocument()
      solrDocument.addField(FieldNames.id, resourceId)
      solrDocument.addField(field, Map("set" -> value).asJava)
      solr.add(collectionName, solrDocument, config.commitWithinMillis).getStatus

    def insertDocument(resource: ResourceInfo): Unit =
      logger.debug(s"Indexing media: ${resource.path}")
      solr.add(collectionName, toSolrDocument(resource), config.commitWithinMillis).getStatus

    event match
      case ResourceAdded(resource)                                   => loggingFailureIO(insertDocument(resource))
      case ResourceModified(resource)                                => loggingFailureIO(insertDocument(resource))
      case ResourceThumbnailUpdated(_, resource)                     => loggingFailureIO(insertDocument(resource))
      case ResourceUserMetaUpdated(resource, _, _, _, _)             => loggingFailureIO(insertDocument(resource))
      case ResourceVisibilityUpdated(resource, _)                    =>
        loggingFailureIO(atomicUpdate(resource.resourceId, FieldNames.visibility, resource.visibility.wire))
      case ResourceMoved(_, resourceId, _, newPath)                  => loggingFailureIO(atomicUpdate(resourceId, FieldNames.path, newPath))
      case ResourceMovedAndModified(_, _, _, resource)               => loggingFailureIO(insertDocument(resource))
      case ResourceFileMetaChanged(_, id, lastModifiedTime, fileKey) =>
        loggingFailureIO {
          atomicUpdate(id, FieldNames.lastModified, lastModifiedTime)
          fileKey.foreach(key => atomicUpdate(id, FieldNames.fileKey, key))
        }
      case ResourceDeleted(resource)                                 => loggingFailureIO(solr.deleteById(collectionName, resource.resourceId, config.commitWithinMillis).getStatus)
      case BucketDeleted(bucketId)                                   => deleteBucket(bucketId)

  override def indexAll(resources: fs2.Stream[IO, ResourceInfo]): IO[Unit] =
    resources
      .chunkN(100)
      .evalMap(resources => IO.blocking(insertAll(resources, commitWithinMs = 60000)))
      .compile.drain
      .handleErrorWith(t => IO(logger.error("Error while re-indexing", t)) >> IO.raiseError(t))

  override def index(resource: ResourceInfo): IO[Unit] = IO(insert(resource))

  override def forceCommit(): IO[Unit] =
    loggingFailureIO {
      logger.info("Forcing commit")
      solr.commit(collectionName)
    }

  override def deleteBucket(bucketId: BucketId): IO[Unit] =
    loggingFailureIO {
      logger.info(s"Deleting bucket: $bucketId")
      solr.deleteByQuery(collectionName, s"${FieldNames.bucketId}:${ClientUtils.escapeQueryChars(bucketId)}", config.commitWithinMillis)
      solr.commit(collectionName)
    }
}
