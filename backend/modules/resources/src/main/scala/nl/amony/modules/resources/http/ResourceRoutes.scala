package nl.amony.modules.resources.http

import cats.data.EitherT
import cats.effect.IO
import cats.implicits.*
import scribe.Logging
import sttp.capabilities.fs2.Fs2Streams
import sttp.model.HeaderNames
import sttp.tapir.*
import sttp.tapir.json.circe.*

import nl.amony.modules.auth.api.*
import nl.amony.modules.resources.api.{
  BucketId,
  BucketRegistry,
  ResourceBucket,
  ResourceId,
  ResourceInfo,
  ResourceJobError,
  Tag,
  UploadError,
  Visibility
}
import nl.amony.platform.tapir.apiNoCacheHeaders
import nl.amony.platform.tapir.error.{BadRequestError, ErrorResponse, NotFoundError, SecurityError}
import nl.amony.platform.tapir.{RoutesModule, ServerEndpoints, routes}

val errorOutput: EndpointOutput[SecurityError | NotFoundError | BadRequestError] = ErrorResponse.standardErrorOutput

private[resources] object ResourceRoutes extends RoutesModule, Logging:

  private val getResourceById: Endpoint[SecurityInput, (BucketId, ResourceId), SecurityError | NotFoundError | BadRequestError, ResourceDto, Any] =
    register(endpoint
      .name("getResourceById").tag("resources").description("Get information about a resource by its id")
      .get.in("api" / "resources" / path[BucketId]("bucketId") / path[ResourceId]("resourceId"))
      .securityIn(securityInput).errorOut(errorOutput)
      .out(apiNoCacheHeaders).out(jsonBody[ResourceDto]))

  private val updateUserMetaData
    : Endpoint[SecurityInput, (BucketId, ResourceId, UserMetaDto), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("updateUserMetaData").tag("resources").description("Update the user metadata of a resource")
      .post.in("api" / "resources" / path[BucketId]("bucketId") / path[ResourceId]("resourceId") / "update_user_meta")
      .securityIn(securityInput)
      .in(jsonBody[UserMetaDto]).errorOut(errorOutput))

  private val updateThumbnailTimestamp
    : Endpoint[SecurityInput, (BucketId, ResourceId, ThumbnailTimestampDto), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("updateThumbnailTimestamp").tag("resources").description("Update the thumbnail timestamp of a resource")
      .post.in("api" / "resources" / path[BucketId]("bucketId") / path[ResourceId]("resourceId") / "update_thumbnail_timestamp")
      .securityIn(securityInput)
      .in(jsonBody[ThumbnailTimestampDto]).errorOut(errorOutput))

  private val deleteResource: Endpoint[SecurityInput, (BucketId, ResourceId), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("deleteResource").tag("resources").description("Delete a resource by its id")
      .delete.in("api" / "resources" / path[BucketId]("bucketId") / path[ResourceId]("resourceId"))
      .securityIn(securityInput).errorOut(errorOutput))

  private val fixResourceStreamable: Endpoint[SecurityInput, (BucketId, ResourceId), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("fixResourceStreamable").tag("resources").description("Remux a non-streamable resource so it can be streamed progressively")
      .post.in("api" / "resources" / path[BucketId]("bucketId") / path[ResourceId]("resourceId") / "fix-streamability")
      .securityIn(securityInput).errorOut(errorOutput))

  private val modifyTagsBulk: Endpoint[SecurityInput, (BucketId, BulkTagsUpdateDto), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("modifyResourceTagsBulk").tag("resources").description("Add or remove tags for multiple resources")
      .post.in("api" / "resources" / path[BucketId]("bucketId") / "bulk" / "tags").securityIn(securityInput)
      .in(jsonBody[BulkTagsUpdateDto])
      .errorOut(errorOutput))

  private val modifyVisibilityBulk
    : Endpoint[SecurityInput, (BucketId, BulkVisibilityUpdateDto), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("modifyResourceVisibilityBulk").tag("resources").description("Change visibility for multiple resources")
      .post.in("api" / "resources" / path[BucketId]("bucketId") / "bulk" / "visibility").securityIn(securityInput)
      .in(jsonBody[BulkVisibilityUpdateDto])
      .errorOut(errorOutput))

  private val uploadResource
    : Endpoint[
      SecurityInput,
      (BucketId, String, fs2.Stream[IO, Byte]),
      SecurityError | NotFoundError | BadRequestError,
      ResourceDto,
      Fs2Streams[IO]
    ] =
    register(endpoint
      .name("uploadResource").tag("resources").description("Upload a resource to a bucket")
      .post.in("api" / "resources" / path[BucketId]("bucketId") / "upload")
      .securityIn(securityInput).errorOut(errorOutput)
      .in(header[String]("X-Filename"))
      .in(streamBody(Fs2Streams[IO])(Schema.schemaForByteArray, CodecFormat.OctetStream()))
      .out(jsonBody[ResourceDto]))

  def apply(buckets: BucketRegistry)(
    using apiSecurity: ApiSecurity
  ): ServerEndpoints[IO] = {

    def getVisibleBucket(principal: Principal, bucketId: BucketId): EitherT[IO, NotFoundError, ResourceBucket] =
      EitherT.fromOptionF(
        buckets.get(bucketId).map(_.filter(bucket => principal.canAccessBucket(bucket.requiredRole))),
        NotFoundError("not_found", "Resource not found")
      )

    def mapJobError(error: ResourceJobError): NotFoundError | BadRequestError = error match
      case ResourceJobError.NotFound          => NotFoundError("not_found", "Resource not found")
      case ResourceJobError.Rejected(message) => BadRequestError("job_rejected", message)

    def getResource(principal: Principal, bucketId: BucketId, resourceId: ResourceId): EitherT[IO, NotFoundError, (ResourceBucket, ResourceInfo)] =
      for
        bucket   <- getVisibleBucket(principal, bucketId)
        resource <- EitherT.fromOptionF(
                      bucket.getResourceInfo(resourceId).map(_.filter(_.isVisibleTo(principal))),
                      NotFoundError("not_found", "Resource not found")
                    )
      yield bucket -> resource

    def parseVisibility(value: Option[String]): Either[BadRequestError, Option[Visibility]] = value match
      case None        => Right(None)
      case Some(value) =>
        Visibility.parse(value).map(Some(_)).toRight(
          BadRequestError("invalid_visibility", s"'$value' is not a valid visibility; expected 'private' or 'public'")
        )

    def mapUploadError(uploadError: UploadError): IO[BadRequestError] =
      uploadError match
        case UploadError.InvalidFileName(message) => IO.pure(BadRequestError("invalid_file_name", message))
        case UploadError.InvalidContent(message)  => IO.pure(BadRequestError("invalid_content", message))
        case UploadError.StorageError(message)    => IO.raiseError(new RuntimeException(message))

    routes[IO] {
      securedServerLogicT(endpoint = getResourceById, requiredPermission = Permission.ViewResource) { auth => (bucketId, resourceId) =>
        getResource(auth, bucketId, resourceId).map((_, resource) => toDto(resource))
      }

      securedServerLogicT(endpoint = deleteResource, requiredPermission = Permission.ManageResources) { auth => (bucketId, resourceId) =>
        for
          (bucket, _) <- getResource(auth, bucketId, resourceId)
          _           <- EitherT.right(bucket.deleteResource(resourceId))
        yield ()
      }

      securedServerLogicT(endpoint = fixResourceStreamable, requiredPermission = Permission.ManageResources) { auth => (bucketId, resourceId) =>
        for
          (bucket, _) <- getResource(auth, bucketId, resourceId)
          _           <- EitherT(bucket.fixStreamability(resourceId)).leftMap(mapJobError)
        yield ()
      }

      securedServerLogicT(endpoint = updateUserMetaData) { auth => (bucketId, resourceId, userMeta) =>
        val forbidden: SecurityError | NotFoundError | BadRequestError =
          if auth.isAnonymous then SecurityError.Unauthorized else SecurityError.Forbidden
        for
          sanitizedTitle       <- sanitizeOpt(userMeta.title, 128, _ => true)
          sanitizedDescription <- sanitizeOpt(userMeta.description, 1280, _ => true)
          sanitizedTags        <- sanitizeTags(userMeta.tags)
          sanitizedVisibility  <- EitherT.fromEither[IO](parseVisibility(userMeta.visibility))
          (bucket, resource)   <- getResource(auth, bucketId, resourceId)
          isOwner               = auth match
                                    case Authenticated(userId, _, _, _) => userId == resource.userId
                                    case Anonymous                      => false
          _                    <- EitherT.cond[IO](auth.hasPermission(Permission.ManageResources) || isOwner, (), forbidden)
          _                    <- EitherT.right(
                                    bucket.updateUserMeta(resourceId, sanitizedTitle, sanitizedDescription, sanitizedTags, sanitizedVisibility)
                                  )
        yield ()
      }

      securedServerLogicT(endpoint = updateThumbnailTimestamp, requiredPermission = Permission.ManageResources) { auth => (bucketId, resourceId, dto) =>
        getResource(auth, bucketId, resourceId).flatMap((bucket, _) =>
          EitherT.right(bucket.updateThumbnailTimestamp(resourceId, dto.timestampInMillis))
        )
      }

      securedServerLogicT(endpoint = modifyTagsBulk, requiredPermission = Permission.ManageResources) { auth => (bucketId, dto) =>
        for
          _               <- EitherT.cond[IO](dto.ids.nonEmpty, (), BadRequestError("no_resources", "At least one resource id is required"))
          sanitizedIds     = dto.ids.distinct.toSet.map(ResourceId(_))
          sanitizedAdd    <- sanitizeTags(dto.tagsToAdd).map(_.toSet.map(Tag.user))
          sanitizedRemove <- sanitizeTags(dto.tagsToRemove).map(_.toSet.map(Tag.user))
          bucket          <- getVisibleBucket(auth, bucketId)
          visibleIds      <- EitherT.liftF[IO, BadRequestError | NotFoundError, List[ResourceId]](
                               sanitizedIds.toList.filterA(id => bucket.getResourceInfo(id).map(_.exists(_.isVisibleTo(auth))))
                             )
          _               <- EitherT.right(bucket.updateResourceTags(visibleIds.toSet, sanitizedAdd, sanitizedRemove))
        yield ()
      }

      securedServerLogicT(endpoint = modifyVisibilityBulk) { auth => (bucketId, dto) =>
        val canManage                                   = auth.hasPermission(Permission.ManageResources)
        def authorized(resource: ResourceInfo): Boolean =
          resource.isVisibleTo(auth) && (canManage || (auth match
            case Authenticated(userId, _, _, _) => userId == resource.userId
            case Anonymous                      => false))
        for
          _             <- EitherT.cond[IO](dto.ids.nonEmpty, (), BadRequestError("no_resources", "At least one resource id is required"))
          visibility    <- EitherT.fromEither[IO](
                             Visibility.parse(dto.visibility).toRight(
                               BadRequestError("invalid_visibility", s"'${dto.visibility}' is not a valid visibility; expected 'private' or 'public'")
                             )
                           )
          sanitizedIds   = dto.ids.distinct.toSet.map(ResourceId(_))
          bucket        <- getVisibleBucket(auth, bucketId)
          authorizedIds <- EitherT.liftF[IO, BadRequestError | NotFoundError, List[ResourceId]](
                             sanitizedIds.toList.filterA(id => bucket.getResourceInfo(id).map(_.exists(authorized)))
                           )
          _             <- EitherT.right(bucket.updateVisibility(authorizedIds.toSet, visibility))
        yield ()
      }

      securedServerLogicT(endpoint = uploadResource, requiredPermission = Permission.UploadResource) { principal => (bucketId, fileName, body) =>
        principal match
          case Authenticated(userId, _, _, _) =>
            for
              bucket   <- getVisibleBucket(principal, bucketId)
              resource <- EitherT(bucket.uploadResource(userId, fileName, body)).leftSemiflatMap(mapUploadError)
            yield toDto(resource)
          case Anonymous                      =>
            EitherT.leftT[IO, ResourceDto](SecurityError.Unauthorized)
      }
    }
  }
