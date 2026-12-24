package nl.amony.modules.auth.api

sealed trait Principal {
  def roles: Set[Role]

  def isAnonymous: Boolean = roles.contains(Role.Anonymous)

  def hasPermission(permission: Permission)(using apiSecurity: ApiSecurity): Boolean =
    apiSecurity.hasPermission(this, permission)

  def canAccessBucket(requiredRole: Option[Role])(using apiSecurity: ApiSecurity): Boolean =
    apiSecurity.canAccessBucket(this, requiredRole)
}

case object Anonymous extends Principal {
  val roles: Set[Role] = Set(Role.Anonymous)
}

case class Authenticated(userId: UserId, roles: Set[Role], displayName: Option[String] = None, email: Option[String] = None) extends Principal
