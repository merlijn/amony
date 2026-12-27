package nl.amony.modules.resources.dal

import java.time.{Instant, ZoneOffset}
import java.util.UUID

import io.circe.{Json, parser}
import skunk.Codec
import skunk.codec.all.{int4, timestamptz, uuid, varchar}
import skunk.implicits.sql

import nl.amony.modules.auth.api.UserId
import nl.amony.modules.resources.api.{
  BucketId,
  Collection,
  CollectionId,
  ContentMeta,
  ResourceId,
  ResourceInfo,
  ResourcePath,
  Tag,
  ToolScan,
  VideoProperties,
  Visibility
}

val instantCodec: Codec[Instant] = timestamptz.imap(_.toInstant)(_.atOffset(ZoneOffset.UTC))

case class ResourceRow(
  bucket_id: String,
  resource_id: String,
  user_id: UUID,
  partial_hash: String,
  full_hash: Option[String]        = None,
  file_key: Option[String]         = None,
  size: Long,
  content_type: Option[String],
  content_meta_tool_name: Option[String],
  content_meta_tool_data: Option[String],
  fs_path: String,
  time_added: Instant,
  time_created: Option[Instant], // TODO remove this field
  time_last_modified: Option[Instant],
  title: Option[String],
  description: Option[String],
  thumbnail_timestamp: Option[Int] = None,
  streamable: Option[Boolean]      = None,
  visibility: Visibility           = Visibility.Public
) derives io.circe.Codec {

  def toResource(tags: Set[Tag]): ResourceInfo = {
    val baseContentMeta =
      (for
        toolName <- content_meta_tool_name
        text     <- content_meta_tool_data
        toolData <- parser.parse(text).toOption.orElse(Some(Json.fromString(text)))
      yield ContentMeta.scanned(ToolScan(toolName, toolData)))
        .getOrElse(ContentMeta.empty)
        .copy(contentType = content_type)
    val contentMeta     = baseContentMeta.copy(mediaProperties = baseContentMeta.mediaProperties.map {
      case video: VideoProperties => video.copy(streamable = streamable)
      case other                  => other
    })

    ResourceInfo(
      bucketId           = BucketId(bucket_id),
      resourceId         = ResourceId(resource_id),
      userId             = UserId(user_id),
      path               = ResourcePath(fs_path),
      partialHash        = partial_hash,
      fullHash           = full_hash,
      fileKey            = file_key,
      size               = size,
      contentMeta        = contentMeta,
      tags               = tags,
      timeAdded          = Some(time_added.toEpochMilli),
      timeLastModified   = time_last_modified.map(_.toEpochMilli),
      title              = title,
      description        = description,
      thumbnailTimestamp = thumbnail_timestamp,
      visibility         = visibility
    )
  }
}

object ResourceRow {

  val columns =
    sql"r.bucket_id, r.resource_id, r.user_id, r.partial_hash, r.full_hash, r.file_key, r.size, r.content_type, r.content_meta_tool_name, r.content_meta_tool_data, r.fs_path, r.time_added, r.time_last_modified, r.title, r.description, r.thumbnail_timestamp, r.streamable, r.visibility"

  def fromResource(resource: ResourceInfo): ResourceRow = ResourceRow(
    bucket_id              = resource.bucketId,
    resource_id            = resource.resourceId,
    user_id                = resource.userId,
    partial_hash           = resource.partialHash,
    full_hash              = resource.fullHash,
    file_key               = resource.fileKey,
    size                   = resource.size,
    content_type           = resource.contentMeta.contentType,
    content_meta_tool_name = resource.contentMeta.toolScan.map(_.toolName),
    content_meta_tool_data = resource.contentMeta.toolScan.map(_.toolData.noSpaces),
    fs_path                = resource.path,
    time_added             = Instant.ofEpochMilli(resource.timeAdded.getOrElse(0L)),
    time_created           = None,
    time_last_modified     = resource.timeLastModified.map(Instant.ofEpochMilli),
    title                  = resource.title,
    description            = resource.description,
    thumbnail_timestamp    = resource.thumbnailTimestamp,
    streamable             = resource.streamable,
    visibility             = resource.visibility
  )
}

case class CollectionRow(
  id: UUID,
  parent_id: Option[UUID],
  user_id: UUID,
  name: String,
  description: Option[String]
) derives io.circe.Codec {

  def toCollection(tags: Set[Tag]): Collection =
    Collection(
      id          = CollectionId(id),
      parentId    = parent_id.map(CollectionId(_)),
      userId      = UserId(user_id),
      name        = name,
      description = description,
      tags        = tags
    )
}

object CollectionRow {

  val columns = sql"c.id, c.parent_id, c.user_id, c.name, c.description"

  val codec: Codec[CollectionRow] = (uuid *: uuid.opt *: uuid *: varchar(64) *: varchar.opt).to[CollectionRow]

  def fromCollection(collection: Collection): CollectionRow =
    CollectionRow(
      id          = collection.id.value,
      parent_id   = collection.parentId.map(_.value),
      user_id     = collection.userId,
      name        = collection.name,
      description = collection.description
    )
}

case class ResourceTagsRow(bucket_id: String, resource_id: String, tag_id: Int)

object ResourceTagsRow:
  val codec: Codec[ResourceTagsRow] = (varchar(64) *: varchar(64) *: int4).to[ResourceTagsRow]

case class CollectionTagsRow(collection_id: UUID, tag_id: Int)

object CollectionTagsRow:
  val codec: Codec[CollectionTagsRow] = (uuid *: int4).to[CollectionTagsRow]

case class CollectionResourcesRow(collection_id: UUID, bucket_id: String, resource_id: String)

object CollectionResourcesRow:
  val codec: Codec[CollectionResourcesRow] = (uuid *: varchar(64) *: varchar(64)).to[CollectionResourcesRow]

case class TagRow(id: Int, owner: String, label: String)

object TagRow:
  val codec: Codec[TagRow] = (int4 *: varchar(64) *: varchar(64)).imap(TagRow.apply.tupled)(tag => (tag.id, tag.owner, tag.label))
