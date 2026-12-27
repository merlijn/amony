package nl.amony.modules.resources.http

import cats.data.EitherT
import cats.effect.IO
import cats.implicits.*
import sttp.tapir.*
import sttp.tapir.json.circe.*

import nl.amony.modules.auth.api.*
import nl.amony.modules.resources.api.BucketRegistry
import nl.amony.modules.resources.api.{BucketId, Collection, CollectionId, ResourceId, Tag}
import nl.amony.modules.resources.dal.CollectionsDal
import nl.amony.platform.tapir.apiNoCacheHeaders
import nl.amony.platform.tapir.error.{BadRequestError, NotFoundError, SecurityError}
import nl.amony.platform.tapir.{RoutesModule, ServerEndpoints, routes}

private[resources] object CollectionRoutes extends RoutesModule:

  val getCollections: Endpoint[SecurityInput, Unit, SecurityError | NotFoundError | BadRequestError, List[CollectionDto], Any] =
    register(endpoint
      .name("getCollections").tag("collections").description("Get all collections for the current user")
      .get.in("api" / "collections")
      .securityIn(securityInput).errorOut(errorOutput)
      .out(apiNoCacheHeaders).out(jsonBody[List[CollectionDto]]))

  val createCollection: Endpoint[SecurityInput, CreateCollectionDto, SecurityError | NotFoundError | BadRequestError, CollectionDto, Any] =
    register(endpoint
      .name("createCollection").tag("collections").description("Create a new collection")
      .post.in("api" / "collections")
      .securityIn(securityInput).errorOut(errorOutput)
      .in(jsonBody[CreateCollectionDto])
      .out(apiNoCacheHeaders).out(jsonBody[CollectionDto]))

  val addResourceToCollection
    : Endpoint[SecurityInput, (CollectionId, BucketId, ResourceId), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("addResourceToCollection").tag("collections").description("Add a resource to a collection")
      .post.in("api" / "collections" / path[CollectionId]("collectionId") / "resources" / path[BucketId]("bucketId") / path[ResourceId]("resourceId"))
      .securityIn(securityInput).errorOut(errorOutput))

  val removeResourceFromCollection
    : Endpoint[SecurityInput, (CollectionId, BucketId, ResourceId), SecurityError | NotFoundError | BadRequestError, Unit, Any] =
    register(endpoint
      .name("removeResourceFromCollection").tag("collections").description("Remove a resource from a collection")
      .delete.in("api" / "collections" / path[CollectionId]("collectionId") / "resources" / path[BucketId]("bucketId") / path[ResourceId](
        "resourceId"
      ))
      .securityIn(securityInput).errorOut(errorOutput))

  val getResourcesInCollection: Endpoint[SecurityInput, CollectionId, SecurityError | NotFoundError | BadRequestError, List[ResourceDto], Any] =
    register(endpoint
      .name("getResourcesInCollection").tag("collections").description("Get all resources in a collection")
      .get.in("api" / "collections" / path[CollectionId]("collectionId") / "resources")
      .securityIn(securityInput).errorOut(errorOutput)
      .out(apiNoCacheHeaders).out(jsonBody[List[ResourceDto]]))

  def apply(collectionsDal: CollectionsDal, buckets: BucketRegistry)(
    using apiSecurity: ApiSecurity
  ): ServerEndpoints[IO] = {

    def canAccessBucket(principal: Principal, bucketId: BucketId): IO[Boolean] =
      buckets.get(bucketId).map(_.exists(bucket => principal.canAccessBucket(bucket.requiredRole)))

    def canViewResource(principal: Principal, bucketId: BucketId, resourceId: ResourceId): IO[Boolean] =
      buckets.get(bucketId).flatMap {
        case Some(bucket) if principal.canAccessBucket(bucket.requiredRole) =>
          bucket.getResourceInfo(resourceId).map(_.exists(_.isVisibleTo(principal)))
        case _                                                              => IO.pure(false)
      }

    routes[IO] {

      securedServerLogic(endpoint = getCollections, requiredPermission = Permission.ManageCollections) { principal => _ =>
        principal match
          case Authenticated(userId, _, _, _) =>
            collectionsDal.getCollectionsForUser(userId).map(_.map(toDto)).map(Right(_))
          case Anonymous                      =>
            IO.pure(Left(SecurityError.Unauthorized))
      }

      securedServerLogicT(endpoint = createCollection, requiredPermission = Permission.ManageCollections) { principal => dto =>
        principal match
          case Authenticated(userId, _, _, _) =>
            for
              sanitizedName        <- sanitize(dto.name, 128, _ => true)
              sanitizedDescription <- sanitizeOpt(dto.description, 1280, _ => true)
              sanitizedTags        <- sanitizeTags(dto.tags)
              collection            = Collection(
                                        id          = CollectionId(java.util.UUID.randomUUID()),
                                        parentId    = dto.parentId.map(CollectionId(_)),
                                        userId      = userId,
                                        name        = sanitizedName,
                                        description = sanitizedDescription,
                                        tags        = sanitizedTags.toSet.map(Tag.user)
                                      )
              _                    <- EitherT.right[SecurityError | NotFoundError | BadRequestError](collectionsDal.insertCollection(collection))
            yield toDto(collection)
          case Anonymous                      =>
            EitherT.leftT[IO, CollectionDto](SecurityError.Unauthorized: SecurityError | NotFoundError | BadRequestError)
      }

      securedServerLogicT(endpoint = addResourceToCollection, requiredPermission = Permission.ManageCollections) {
        auth => (collectionId, bucketId, resourceId) =>
          for
            _ <- EitherT(canViewResource(auth, bucketId, resourceId).map(Either.cond(_, (), NotFoundError("not_found", "Resource not found"))))
            _ <- EitherT.right[BadRequestError | NotFoundError](collectionsDal.addResourceToCollection(collectionId, bucketId, resourceId))
          yield ()
      }

      securedServerLogicT(endpoint = removeResourceFromCollection, requiredPermission = Permission.ManageCollections) {
        auth => (collectionId, bucketId, resourceId) =>
          for
            _ <- EitherT(canAccessBucket(auth, bucketId).map(Either.cond(_, (), NotFoundError("not_found", "Resource not found"))))
            _ <- EitherT.right[BadRequestError | NotFoundError](collectionsDal.removeResourceFromCollection(collectionId, bucketId, resourceId))
          yield ()
      }

      securedServerLogic(endpoint = getResourcesInCollection, requiredPermission = Permission.ManageCollections) {
        principal => collectionId =>
          principal match
            case Authenticated(userId, _, _, _) =>
              collectionsDal.getCollectionById(collectionId).flatMap {
                case Some(collection) if collection.userId == userId =>
                  for
                    all       <- buckets.all
                    accessible = all.filter(bucket => principal.canAccessBucket(bucket.requiredRole)).map(_.id).toSet
                    resources <- collectionsDal.getResourcesInCollection(collectionId)
                  yield Right(
                    resources.filter(resource => accessible.contains(resource.bucketId) && resource.isVisibleTo(principal)).map(toDto)
                  )
                case _                                               =>
                  IO.pure(Left(NotFoundError("not_found", "Collection not found")))
              }
            case Anonymous                      =>
              IO.pure(Left(NotFoundError("not_found", "Collection not found")))
      }
    }
  }
