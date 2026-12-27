package nl.amony.modules.resources.dal

import io.circe.Json
import scribe.Logging
import skunk.*
import skunk.circe.codec.all.*
import skunk.codec.all.*
import skunk.implicits.*

import nl.amony.modules.resources.api.Tag

private[dal] object Queries extends Logging {

  /** Decodes the aggregated tag objects; owners are never filtered here so new owners survive reads. */
  private def decodeTags(tags: Option[Json]): Set[Tag] =
    tags match
      case None       => Set.empty
      case Some(json) =>
        json.as[List[Tag]] match
          case Right(tagList) => tagList.toSet
          case Left(error)    =>
            logger.warn(s"Failed to decode tags: $error")
            Set.empty

  object tags {
    private val ownerLabel: Codec[(String, String)] = varchar *: varchar

    val all: Query[Void, TagRow] = sql"select id, owner, label from tags".query(TagRow.codec)

    def truncateCascade: Command[Void] = sql"truncate table tags cascade".command

    def getByLabels(n: Int): Query[(String, List[String]), TagRow] =
      sql"select id, owner, label from tags where owner = $varchar and label in (${varchar.list(n)})".query(TagRow.codec)

    def getByIds(n: Int): Query[List[Int], TagRow] = sql"select id, owner, label from tags where id in (${int4.list(n)})".query(TagRow.codec)

    def insert(n: Int): Command[List[(String, String)]] =
      sql"insert into tags (owner, label) values ${ownerLabel.values.list(n)}".command

    def upsert(n: Int): Command[List[(String, String)]] = sql"""
          WITH new_tags (owner, label) AS (VALUES ${ownerLabel.values.list(n)})
          INSERT INTO tags (owner, label)
          SELECT owner, label
          FROM new_tags
          WHERE NOT EXISTS (SELECT 1 FROM tags WHERE tags.owner = new_tags.owner AND tags.label = new_tags.label)
        """.command
  }

  object resource_tags {

    val truncateCascade: Command[Void] = sql"truncate table resource_tags cascade".command

    def upsert(n: Int): Command[List[ResourceTagsRow]] =
      sql"insert into resource_tags (bucket_id, resource_id, tag_id) values ${ResourceTagsRow.codec.values
          .list(n)} on conflict (bucket_id, resource_id, tag_id) do nothing".command

    val getById: Query[(String, String), ResourceTagsRow] =
      sql"select bucket_id, resource_id, tag_id from resource_tags where bucket_id = ${varchar(64)} and resource_id = ${varchar(64)}"
        .query(ResourceTagsRow.codec)

    def delete: Command[(String, String)] = sql"delete from resource_tags where bucket_id = $varchar and resource_id = $varchar".command

    def deleteByOwner: Command[(String, String, String)] =
      sql"delete from resource_tags where bucket_id = $varchar and resource_id = $varchar and tag_id in (select id from tags where owner = $varchar)".command
  }

  object collection_tags {

    val truncateCascade: Command[Void] = sql"truncate table collection_tags cascade".command

    def upsert(n: Int): Command[List[CollectionTagsRow]] =
      sql"insert into collection_tags (collection_id, tag_id) values ${CollectionTagsRow.codec.values.list(n)} on conflict (collection_id, tag_id) do nothing".command

    def delete: Command[java.util.UUID] = sql"delete from collection_tags where collection_id = $uuid".command
  }

  object collection_resources {

    val truncateCascade: Command[Void] = sql"truncate table collection_resources cascade".command

    val insert: Command[CollectionResourcesRow] =
      sql"insert into collection_resources (collection_id, bucket_id, resource_id) values ($uuid, ${varchar(64)}, ${varchar(64)}) on conflict (collection_id, bucket_id, resource_id) do nothing".command
        .to[CollectionResourcesRow]

    val delete: Command[(java.util.UUID, String, String)] =
      sql"delete from collection_resources where collection_id = $uuid and bucket_id = ${varchar(64)} and resource_id = ${varchar(64)}".command
  }

  object collections {

    val truncateCascade: Command[Void] = sql"truncate table collections cascade".command

    private val joinTables =
      sql"""
         SELECT to_json(c.*), json_agg(json_build_object('owner', t.owner, 'label', t.label)) FILTER (WHERE t.id IS NOT NULL) as tags
         FROM collections c
         LEFT JOIN collection_tags ct ON c.id = ct.collection_id
         LEFT JOIN tags t ON ct.tag_id = t.id
       """

    val allJoined: Query[Void, (CollectionRow, Set[Tag])] =
      sql"""
        $joinTables
        GROUP BY (${CollectionRow.columns})
      """.query(json *: json.opt).map((collection, tags) => (collection.as[CollectionRow].toOption.get, decodeTags(tags)))

    val getByIdJoined: Query[java.util.UUID, (CollectionRow, Set[Tag])] =
      sql"""
        $joinTables
        WHERE c.id = $uuid
        GROUP BY (${CollectionRow.columns})
      """.query(json *: json.opt).map((collection, tags) => (collection.as[CollectionRow].toOption.get, decodeTags(tags)))

    val getByParentIdJoined: Query[Option[java.util.UUID], (CollectionRow, Set[Tag])] =
      sql"""
        $joinTables
        WHERE c.parent_id IS NOT DISTINCT FROM ${uuid.opt}
        GROUP BY (${CollectionRow.columns})
      """.query(json *: json.opt).map((collection, tags) => (collection.as[CollectionRow].toOption.get, decodeTags(tags)))

    val getByResourceIdJoined: Query[(String, String), (CollectionRow, Set[Tag])] =
      sql"""
        $joinTables
        INNER JOIN collection_resources cr ON c.id = cr.collection_id
        WHERE cr.bucket_id = ${varchar(64)} AND cr.resource_id = ${varchar(64)}
        GROUP BY (${CollectionRow.columns})
      """.query(json *: json.opt).map((collection, tags) => (collection.as[CollectionRow].toOption.get, decodeTags(tags)))

    val getByUserIdJoined: Query[(java.util.UUID, Option[java.util.UUID]), (CollectionRow, Set[Tag])] =
      sql"""
        $joinTables
        WHERE c.user_id = $uuid AND c.parent_id IS NOT DISTINCT FROM ${uuid.opt}
        GROUP BY (${CollectionRow.columns})
      """.query(json *: json.opt).map((collection, tags) => (collection.as[CollectionRow].toOption.get, decodeTags(tags)))

    val insert: Command[Json] = sql"insert into collections SELECT * FROM json_populate_record(NULL::collections, $json)".command

    val upsert: Command[Json] = sql"""
        INSERT INTO collections SELECT * FROM json_populate_record(NULL::collections, $json)
        ON CONFLICT (id) DO UPDATE
        SET(parent_id, user_id, name, description) = (EXCLUDED.parent_id, EXCLUDED.user_id, EXCLUDED.name, EXCLUDED.description)
      """.command

    val delete: Command[java.util.UUID] = sql"delete from collections where id = $uuid".command
  }

  object resources {

    val truncateCascade: Command[Void] = sql"truncate table resources cascade".command

    val deleteBucket: Command[(String, String)] = sql"delete from resources where bucket_id = $varchar and resource_id = $varchar".command

    private val joinTables =
      sql"""
         SELECT to_json(r.*), json_agg(json_build_object('owner', t.owner, 'label', t.label)) FILTER (WHERE t.id IS NOT NULL) as tags
         FROM resources r
         LEFT JOIN resource_tags rt
           ON r.bucket_id = rt.bucket_id AND r.resource_id = rt.resource_id
         LEFT JOIN tags t ON rt.tag_id = t.id
       """

    val getByPartialHashJoined: Query[(String, String), (ResourceRow, Set[Tag])] =
      sql"""
        $joinTables
        WHERE r.bucket_id = $varchar AND r.partial_hash = $varchar
        GROUP BY (${ResourceRow.columns})
      """.query(json *: json.opt).map((resource, tags) => (resource.as[ResourceRow].toOption.get, decodeTags(tags)))

    val getByIdJoined: Query[(String, String), (ResourceRow, Set[Tag])] =
      sql"""
        $joinTables
        WHERE r.bucket_id = $varchar AND r.resource_id = $varchar
        GROUP BY (${ResourceRow.columns})
      """.query(json *: json.opt).map((resource, tags) => (resource.as[ResourceRow].toOption.get, decodeTags(tags)))

    val getByIdForUpdate: Query[(String, String), (ResourceRow, Set[Tag])] =
      sql"""
        SELECT to_json(r.*), (
          SELECT json_agg(json_build_object('owner', t.owner, 'label', t.label))
          FROM resource_tags rt
          INNER JOIN tags t ON rt.tag_id = t.id
          WHERE rt.bucket_id = r.bucket_id AND rt.resource_id = r.resource_id
        ) as tags
        FROM resources r
        WHERE r.bucket_id = $varchar AND r.resource_id = $varchar
        FOR UPDATE
      """.query(json *: json.opt).map((resource, tags) => (resource.as[ResourceRow].toOption.get, decodeTags(tags)))

    val getByPathJoined: Query[(String, String), (ResourceRow, Set[Tag])] =
      sql"""
        $joinTables
        WHERE r.bucket_id = $varchar AND r.fs_path = $varchar
        GROUP BY (${ResourceRow.columns})
      """.query(json *: json.opt).map((resource, tags) => (resource.as[ResourceRow].toOption.get, decodeTags(tags)))

    val allJoined: Query[String, (ResourceRow, Set[Tag])] =
      sql"""
       $joinTables
       WHERE r.bucket_id = $varchar
       GROUP BY (${ResourceRow.columns})
      """.query(json *: json.opt).map((resource, tags) => (resource.as[ResourceRow].toOption.get, decodeTags(tags)))

    val getByCollectionIdJoined: Query[java.util.UUID, (ResourceRow, Set[Tag])] =
      sql"""
       SELECT to_json(r.*), json_agg(json_build_object('owner', t.owner, 'label', t.label)) FILTER (WHERE t.id IS NOT NULL) as tags
       FROM resources r
       INNER JOIN collection_resources cr
         ON r.bucket_id = cr.bucket_id AND r.resource_id = cr.resource_id
       LEFT JOIN resource_tags rt
         ON r.bucket_id = rt.bucket_id AND r.resource_id = rt.resource_id
       LEFT JOIN tags t ON rt.tag_id = t.id
       WHERE cr.collection_id = $uuid
       GROUP BY (${ResourceRow.columns})
      """.query(json *: json.opt).map((resource, tags) => (resource.as[ResourceRow].toOption.get, decodeTags(tags)))

    val getById: Query[(String, String), ResourceRow] =
      sql"select to_json(r.*) from resources r where bucket_id = $varchar and resource_id = $varchar".query(json)
        .map(_.as[ResourceRow].left.map(err => logger.warn(err)).toOption.get)

    val insert: Command[Json] = sql"insert into resources SELECT * FROM json_populate_record(NULL::resources, $json)".command

    def modifyTagsBulk(resourceIdSize: Int, tagsToAddSize: Int, tagsToRemoveSize: Int) = sql"""
          WITH
          params AS (
            SELECT
              $varchar::VARCHAR(64) AS bucket_id,
              ${varchar.list(resourceIdSize)}::VARCHAR(64)[] AS resource_ids,
              ${int4.list(tagsToAddSize)}::INTEGER[] AS tags_to_add,
              ${int4.list(tagsToRemoveSize)}::INTEGER[] AS tags_to_remove
          ),
          deleted AS (
              DELETE FROM resource_tags
              WHERE bucket_id = (SELECT bucket_id FROM params)
                AND resource_id = ANY((SELECT resource_ids FROM params))
                AND tag_id = ANY((SELECT tags_to_remove FROM params))
              RETURNING bucket_id, resource_id, tag_id
          ),
          inserted AS (
              INSERT INTO resource_tags (bucket_id, resource_id, tag_id)
              SELECT
                  p.bucket_id,
                  unnest(p.resource_ids) AS resource_id,
                  unnest(p.tags_to_add) AS tag_id
              FROM params p
              ON CONFLICT (bucket_id, resource_id, tag_id) DO NOTHING
              RETURNING bucket_id, resource_id, tag_id
          )
          SELECT
              (SELECT COUNT(*) FROM deleted) AS tags_removed,
              (SELECT COUNT(*) FROM inserted) AS tags_added;
          """.command

    val upsert: Command[Json] = sql"""
        INSERT INTO resources SELECT * FROM json_populate_record(NULL::resources, $json)
        ON CONFLICT (bucket_id, resource_id) DO UPDATE
        SET(user_id, partial_hash, full_hash, file_key, size, content_type, content_meta_tool_name, content_meta_tool_data, fs_path, time_added, time_created, time_last_modified, title, description, thumbnail_timestamp, streamable) =
        (EXCLUDED.user_id, EXCLUDED.partial_hash, EXCLUDED.full_hash, EXCLUDED.file_key, EXCLUDED.size, EXCLUDED.content_type, EXCLUDED.content_meta_tool_name, EXCLUDED.content_meta_tool_data, EXCLUDED.fs_path, EXCLUDED.time_added, EXCLUDED.time_created, EXCLUDED.time_last_modified, EXCLUDED.title, EXCLUDED.description, EXCLUDED.thumbnail_timestamp, EXCLUDED.streamable)
      """.command

    val updateVisibility: Command[(String, String, String)] =
      sql"update resources set visibility = $varchar where bucket_id = $varchar and resource_id = $varchar".command

    def updateVisibilityBulk(resourceIdSize: Int): Command[(String, String, List[String])] = sql"""
      update resources set visibility = $varchar
      where bucket_id = $varchar and resource_id in (${varchar.list(resourceIdSize)})
    """.command

    val bucketCount: Query[String, Long] = sql"select count(*) from resources where bucket_id = $varchar".query(int8)
  }

  object staged_uploads {
    val insert: Command[(String, String)] =
      sql"INSERT INTO staged_uploads (bucket_id, path) VALUES (${varchar(64)}, $text) ON CONFLICT (bucket_id, path) DO UPDATE SET created_at = now()".command

    val delete: Command[(String, String)] =
      sql"DELETE FROM staged_uploads WHERE bucket_id = ${varchar(64)} AND path = $text".command

    val exists: Query[(String, String), Boolean] =
      sql"SELECT EXISTS (SELECT 1 FROM staged_uploads WHERE bucket_id = ${varchar(64)} AND path = $text)".query(bool)

    val listBefore: Query[(String, java.time.Instant), String] =
      sql"SELECT path FROM staged_uploads WHERE bucket_id = ${varchar(64)} AND created_at < $instantCodec".query(text)
  }
}
