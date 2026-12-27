package nl.amony.modules.search.http

import scala.util.Try

import cats.effect.IO
import sttp.tapir.*
import sttp.tapir.json.circe.jsonBody

import nl.amony.modules.auth.api.*
import nl.amony.modules.resources.api.BucketId
import nl.amony.modules.resources.api.BucketRegistry
import nl.amony.modules.resources.http.toDto
import nl.amony.modules.search.SearchConfig
import nl.amony.modules.search.api.*
import nl.amony.modules.search.api.SortDirection.{Asc, Desc}
import nl.amony.modules.search.api.SortField.*
import nl.amony.platform.tapir.error.{BadRequestError, ErrorResponse, NotFoundError, SecurityError}
import nl.amony.platform.tapir.{RoutesModule, ServerEndpoints, routes}

private[search] object SearchRoutes extends RoutesModule:

  val errorOutput = ErrorResponse.standardErrorOutput

  case class SearchQueryInput(
    q: Option[String],
    n: Option[Int],
    d: Option[String],
    u: Option[String],
    sort: Option[String],
    asOf: Option[Long],
    minRes: Option[Int],
    maxRes: Option[Int],
    offset: Option[Int],
    tags: List[String],
    untagged: Option[Boolean],
    streamable: Option[Boolean],
    noThumbnail: Option[Boolean],
    contentType: List[ContentTypeGroup],
    userId: Option[String]
  )

  val q           = query[Option[String]]("q").description("The search query").example(Some("cats"))
  val n           = query[Option[Int]]("n").description("The number of results to return").example(Some(10))
  val d           = query[Option[String]]("d").description("The duration range in minutes").example(Some("10-30"))
  val u           = query[Option[String]]("u").description("The upload date range (milliseconds since UTC)").example(Some("1771751993045-"))
  val sort        = query[Option[String]]("sort").description("Sort field and direction (e.g., title-asc, random-3f2a)").example(Some("title-asc"))
  val asOf        = query[Option[Long]]("as_of")
    .description("Only include media uploaded before this time (milliseconds since UTC), capped to now. Used with random sorts.")
    .example(Some(1771751993045L))
  val minRes      = query[Option[Int]]("min_res").description("The minimum (vertical) resolution").example(Some(720))
  val maxRes      = query[Option[Int]]("max_res").description("The maximum (vertical) resolution").example(Some(1080))
  val offset      = query[Option[Int]]("offset").description("The offset for the search results").example(Some(12))
  val tag         = query[List[String]]("tag").description("Optional tags; a resource must have all of them").example(List("cats", "dogs"))
  val untagged    = query[Option[Boolean]]("untagged").description("Only return resources without tags").example(Some(false))
  val streamable  = query[Option[Boolean]]("streamable")
    .description("Only return resources whose container is streamable (true) or not (false)")
    .example(Some(false))
  val noThumbnail = query[Option[Boolean]]("no_thumbnail")
    .description("Only return videos without a custom thumbnail timestamp")
    .example(Some(false))
  val contentType = query[List[ContentTypeGroup]]("content_type")
    .description("The content type groups to include (image, video, other)")
    .example(List(ContentTypeGroup.Image, ContentTypeGroup.Video))
  val userId      = query[Option[String]]("user_id")
    .description("Only return resources owned by this user id")
    .example(Some("00000000-0000-8000-8000-000000000000"))

  val searchResourcesEndpoint: Endpoint[SecurityInput, SearchQueryInput, SecurityError | NotFoundError | BadRequestError, SearchResponseDto, Any] =
    register(
      endpoint
        .name("findResources").tag("search").description("Find resources using a search query").get
        .in(
          ("api" / "search" / "resources" / q)
            .and(n)
            .and(d)
            .and(u)
            .and(sort)
            .and(asOf)
            .and(minRes)
            .and(maxRes)
            .and(offset)
            .and(tag)
            .and(untagged)
            .and(streamable)
            .and(noThumbnail)
            .and(contentType)
            .and(userId)
        ).mapInTo[SearchQueryInput]
        .securityIn(securityInput).errorOut(errorOutput).out(jsonBody[SearchResponseDto])
    )

  private def getSortedTags(facetMap: Map[String, Long]): Seq[String] =
    facetMap.toSeq
      .sortBy { case (key, count) => (-count, key) } // negative count for descending order
      .map(_._1)

  private val durationPattern = raw"(\d*)-(\d*)".r
  private val sortPattern     = raw"(\w+)(?:-(asc|desc))?".r

  def apply(searchService: SearchService, config: SearchConfig, buckets: BucketRegistry)(
    using apiSecurity: ApiSecurity
  ): ServerEndpoints[IO] = {

    def sanitize(s: String, maxLength: Int, isCharAllowed: Char => Boolean): String = s.filter(isCharAllowed).take(maxLength)

    routes[IO] {
      securedServerLogic(endpoint = searchResourcesEndpoint, requiredPermission = Permission.SearchResources) {
        auth => queryDto =>

          def parseRange(s: Option[String]): (Option[Long], Option[Long]) = s match
            case Some(durationPattern("", ""))   => (None, None)
            case Some(durationPattern(min, ""))  => (Try(min.toLong).toOption, None)
            case Some(durationPattern("", max))  => (None, Try(max.toLong).toOption)
            case Some(durationPattern(min, max)) => (Try(min.toLong).toOption, Try(max.toLong).toOption)
            case _                               => (None, None)

          val (minDuration, maxDuration)     = parseRange(queryDto.d)
          val (minUploadDate, maxUploadDate) = parseRange(queryDto.u)

          val now = System.currentTimeMillis()

          val sortOrError: Either[BadRequestError, (SortOption, Option[Long])] = RandomSortParams.seed(queryDto.sort) match
            case Left(error)       => Left(error)
            case Right(Some(seed)) =>
              Right((SortOption(SortField.Random(seed), Desc), RandomSortParams.asOf(queryDto.asOf, now)))
            case Right(None)       =>
              val sortOption = queryDto.sort match
                case Some(sortPattern(field, dir)) =>
                  val sortField: SortField = field match
                    case "title"      => Title
                    case "size"       => Size
                    case "duration"   => Duration
                    case "date_added" => DateAdded
                    case _            => Title
                  SortOption(sortField, if dir == "desc" then Desc else Asc)
                case _                             => SortOption(Title, Asc)
              Right((sortOption, None))

          val userIdOrError: Either[BadRequestError, Option[UserId]] = queryDto.userId match
            case None         => Right(None)
            case Some(userId) =>
              UserId.parse(userId).map(Some(_)).left.map(error => BadRequestError("invalid_user_id", error))

          val paramsOrError =
            for
              sortParams <- sortOrError
              userId     <- userIdOrError
            yield (sortParams, userId)

          paramsOrError match
            case Left(error)                                   => IO.pure(Left(error))
            case Right(((sortOption, sessionCeiling), userId)) =>
              val effectiveMaxUploadDate = (maxUploadDate, sessionCeiling) match
                case (Some(explicitMax), Some(sessionMax)) => Some(math.min(explicitMax, sessionMax))
                case (explicitMax, sessionMax)             => explicitMax.orElse(sessionMax)

              val visibilityAccess = auth match
                case Authenticated(userId, roles, _, _) if roles.contains(Role.Admin) => VisibilityAccess.Unrestricted
                case Authenticated(userId, _, _, _)                                   => VisibilityAccess.PublicOrOwn(Some(userId))
                case Anonymous                                                        => VisibilityAccess.PublicOrOwn(None)

              def query(excludeBuckets: Set[BucketId]) = Query(
                q                = queryDto.q.map(s => sanitize(s, 64, c => c.isLetterOrDigit || c.isWhitespace)),
                n                = Math.min(queryDto.n.getOrElse(config.defaultNumberOfResults), config.maximumNumberOfResults),
                offset           = queryDto.offset.map(n => Math.max(0, n)),
                // URL-passed tags are assumed to have owner=user for now.
                includeTags      =
                  if queryDto.untagged.contains(true) then Set.empty
                  else queryDto.tags.map(s => sanitize(s, 32, c => c.isLetterOrDigit)).filter(_.nonEmpty).toSet,
                excludeBuckets   = excludeBuckets,
                resolutionRange  = ResolutionRange(min = queryDto.minRes, max = queryDto.maxRes),
                durationRange    = DurationRange(minDuration, maxDuration),
                uploadDateRange  = UploadDateRange(minUploadDate, effectiveMaxUploadDate),
                sort             = Some(sortOption),
                untagged         = queryDto.untagged.filter(identity),
                streamable       = queryDto.streamable,
                noThumbnail      = queryDto.noThumbnail.filter(identity),
                contentTypes     = queryDto.contentType.toSet,
                userId           = userId,
                visibilityAccess = visibilityAccess
              )

              for
                allBuckets <- buckets.all
                excluded    = allBuckets.filterNot(bucket => auth.canAccessBucket(bucket.requiredRole)).map(_.id).toSet
                response   <- searchService.searchMedia(query(excluded))
              yield Right(SearchResponseDto(
                offset  = response.offset,
                total   = response.total,
                results = response.results.map(toDto),
                tags    = getSortedTags(response.tags)
              ))
      }
    }
  }
