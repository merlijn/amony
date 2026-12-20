package nl.amony.modules.auth.api

import java.time.{Duration, Instant}
import java.util.UUID
import scala.jdk.DurationConverters.*

import scribe.Logging
import sttp.model.Method
import sttp.model.headers.Cookie.SameSite
import sttp.model.headers.CookieValueWithMeta

import nl.amony.modules.auth.*
import nl.amony.modules.auth.api.{Authentication, JwtDecoder}
import nl.amony.platform.tapir.error.SecurityError

val authCookieName         = "access_token"
val refreshTokenCookieName = "refresh_token"

/**
 * Cookie holding the identity provider's ID token, used as `id_token_hint` on logout. It is scoped
 * to the logout endpoint so it is not sent on other requests.
 */
val providerIdTokenCookieName = "provider_id_token"
val providerIdTokenCookiePath = "/api/auth/logout"

class ApiSecurity(authConfig: AuthConfig) extends Logging:

  private val decoder: JwtDecoder  = authConfig.decoder
  private val xsrfProtectedMethods = Set(Method.POST, Method.PUT, Method.PATCH, Method.DELETE)

  private val adminPrincipal = Authenticated(
    userId      = UserId.system,
    roles       = Set(Role.Admin, Role.Authenticated),
    displayName = Some("system")
  )

  /** Validates the double-submit token: the XSRF cookie must be present and match the request header. */
  private def requireXsrfToken(xsrfToken: Option[String], xXsrfHeader: Option[String]): Either[SecurityError, Unit] =
    for
      token  <- xsrfToken.toRight(SecurityError.Unauthorized)
      header <- xXsrfHeader.toRight(SecurityError.Unauthorized)
      _      <- if token == header then Right(()) else Left(SecurityError.Unauthorized)
    yield ()

  private def requireXsrfProtection(securityInput: SecurityInput): Either[SecurityError, Unit] =
    requireXsrfToken(securityInput.xsrfCookie, securityInput.xXsrfHeader)

  /** Authorizes an endpoint that only requires a valid double-submit token, such as refresh/logout. */
  def authorizeXsrf(securityInput: SecurityInput): Either[SecurityError, Principal] =
    requireXsrfProtection(securityInput).map(_ => Anonymous)

  /**
   * Resolves the principal from a raw access token value, without any XSRF checks.
   * Intended for non-Tapir (http4s) routes that need to evaluate access control.
   */
  def resolvePrincipal(accessToken: Option[String]): Principal =
    if !authConfig.enabled then adminPrincipal
    else
      accessToken match
        case None              => Anonymous
        case Some(accessToken) =>
          decoder.decode(accessToken) match
            case Left(_)        => Anonymous
            case Right(decoded) => decoded.copy(roles = decoded.roles + Role.Authenticated)

  private def resolveToken(securityInput: SecurityInput): Either[SecurityError, Principal] =
    val principal = resolvePrincipal(securityInput.accessToken)
    if authConfig.enabled && !principal.roles.contains(Role.Anonymous) && xsrfProtectedMethods.contains(securityInput.method) then
      requireXsrfProtection(securityInput).map(_ => principal)
    else Right(principal)

  def isLoginRequired: Boolean = authConfig.enabled && authConfig.requireLogin

  /** Whether `host` is one of the hosts the backend accepts (see `allowed-hosts`). */
  def isAllowedHost(allowedHosts: List[String], host: String): Boolean =
    val candidate = host.trim
    candidate.nonEmpty && allowedHosts.exists(_.trim.equalsIgnoreCase(candidate))

  def authorize(requiredPermission: Option[Permission] = None)(securityInput: SecurityInput): Either[SecurityError, Principal] =
    resolveToken(securityInput).flatMap { principal =>
      if isLoginRequired && principal.isAnonymous then Left(SecurityError.Unauthorized)
      else
        requiredPermission match
          case None             => Right(principal)
          case Some(permission) =>
            if hasPermission(principal, permission) then Right(principal)
            else if principal.isAnonymous then Left(SecurityError.Unauthorized)
            else Left(SecurityError.Forbidden)
    }

  def userAccess(principal: Principal): RoleAccessConfig = authConfig.access(principal)

  def hasPermission(principal: Principal, permission: Permission): Boolean = userAccess(principal).permissions.contains(permission)

  def canAccessBucket(principal: Principal, requiredRole: Option[Role]): Boolean =
    !(isLoginRequired && principal.isAnonymous) && (principal.roles.contains(Role.Admin) || requiredRole.forall(principal.roles.contains))

  def createCookies(apiAuthentication: Authentication): AuthCookies = {
    val accessTokenCookie = CookieValueWithMeta.unsafeApply(
      value    = apiAuthentication.accessToken,
      path     = Some("/"),
      httpOnly = true,
      secure   = authConfig.secureCookies,
      sameSite = Some(SameSite.Lax),
      expires  = Some(Instant.now().plus(authConfig.jwt.accessTokenExpiration.toJava))
    )

    val refreshCookie = CookieValueWithMeta.unsafeApply(
      value    = apiAuthentication.refreshToken,
      path     = Some("/"),
      httpOnly = true,
      secure   = authConfig.secureCookies,
      sameSite = Some(SameSite.Lax),
      expires  = Some(Instant.now().plus(authConfig.jwt.refreshTokenExpiration.toJava))
    )

    // The XSRF cookie is a session cookie by nature, but it must outlive browser restarts for as
    // long as the refresh token is valid, otherwise a valid refresh would be rejected for lack of XSRF.
    val xsrfCookie = CookieValueWithMeta.unsafeApply(
      value    = UUID.randomUUID().toString,
      path     = Some("/"),
      httpOnly = false,
      secure   = authConfig.secureCookies,
      sameSite = Some(SameSite.Lax),
      expires  = Some(Instant.now().plus(authConfig.jwt.refreshTokenExpiration.toJava))
    )

    val providerIdTokenCookie = apiAuthentication.providerIdToken.map { providerIdToken =>
      CookieValueWithMeta.unsafeApply(
        value    = providerIdToken.encode,
        path     = Some(providerIdTokenCookiePath),
        httpOnly = true,
        secure   = authConfig.secureCookies,
        sameSite = Some(SameSite.Lax),
        expires  = Some(Instant.now().plus(authConfig.jwt.refreshTokenExpiration.toJava))
      )
    }

    AuthCookies(Some(accessTokenCookie), Some(refreshCookie), Some(xsrfCookie), providerIdTokenCookie)
  }

  def createLogoutCookes = {
    def expiredCookie(path: String) = CookieValueWithMeta.unsafeApply(
      value    = "",
      path     = Some(path),
      httpOnly = true,
      secure   = authConfig.secureCookies,
      sameSite = Some(SameSite.Lax),
      expires  = Some(Instant.ofEpochSecond(0L))
    )

    AuthCookies(
      accessToken     = Some(expiredCookie("/")),
      refreshToken    = Some(expiredCookie("/")),
      xsrfToken       = Some(expiredCookie("/")),
      // Must repeat the cookie's own path, otherwise the browser keeps the original cookie.
      providerIdToken = Some(expiredCookie(providerIdTokenCookiePath))
    )
  }

object ApiSecurity
