package nl.amony.modules.resources.api

import nl.amony.modules.auth.api.{Anonymous, Authenticated, Principal, Role, UserId}

case class ResourceInfo(
  bucketId: BucketId,
  resourceId: ResourceId,
  userId: UserId,
  path: ResourcePath,
  size: Long,
  partialHash: String,
  fullHash: Option[String]        = None,
  fileKey: Option[String]         = None,
  contentMeta: ContentMeta        = ContentMeta.empty,
  timeAdded: Option[Long]         = None,
  timeLastModified: Option[Long]  = None,
  title: Option[String]           = None,
  description: Option[String]     = None,
  tags: Set[Tag]                  = Set.empty,
  thumbnailTimestamp: Option[Int] = None,
  visibility: Visibility          = Visibility.Public
) derives io.circe.Codec {

  /** Callers must still apply the bucket-level access check separately. */
  def isVisibleTo(principal: Principal): Boolean =
    visibility == Visibility.Public ||
      principal.roles.contains(Role.Admin) ||
      (principal match
        case Authenticated(userId, _, _, _) => userId == this.userId
        case Anonymous                      => false)

  def contentType: Option[String] = contentMeta.contentType

  def streamable: Option[Boolean] = contentMeta.mediaProperties match
    case Some(video: VideoProperties) => video.streamable
    case _                            => None

  def basicContentProperties: Option[MediaProperties] = contentMeta.mediaProperties

  def userLabels: Set[String] = tags.collect { case Tag(owner, label) if owner == TagOwner.User => label }

  def labelsByOwner: Map[String, Set[String]] = tags.groupBy(_.owner).view.mapValues(_.map(_.label).toSet).toMap

  def withTagsForOwner(owner: String, labels: Set[String]): ResourceInfo =
    copy(tags = tags.filterNot(_.owner == owner) ++ labels.map(Tag(owner, _)))
}
