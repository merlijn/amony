package nl.amony.modules.auth.http

import java.time.Instant
import scala.jdk.DurationConverters.*

import cats.data.EitherT
import cats.effect.IO
import cats.implicits.*
import io.circe.Codec
import scribe.Logging
import sttp.model.StatusCode
import sttp.model.headers.Cookie.SameSite
import sttp.model.headers.CookieValueWithMeta
import sttp.tapir.*
import sttp.tapir.Schema.annotations.customise
import sttp.tapir.json.circe.jsonBody

import nl.amony.modules.auth.AuthConfig
import nl.amony.modules.auth.api.*
import nl.amony.platform.tapir.*
import nl.amony.platform.tapir.error.{BadGatewayError, BadRequestError, ErrorResponse, NotFoundError, SecurityError}

private[auth] case class IdentityProviderDto(name: String, loginUrl: String) derives Codec, Schema
private[auth] case class LogoutResponse(logoutUrl: Option[String]) derives Codec, Schema

private[auth] case class SessionResponse(
  userId: Option[UserId],
  @customise(required) roles: Set[Role],
  displayName: Option[String],
  email: Option[String]
) derives Codec,
      Schema

private[auth] object SessionResponse:
  def fromPrincipal(principal: Principal): SessionResponse = principal match
    case Anonymous                                    => SessionResponse(None, Anonymous.roles, None, None)
    case Authenticated(id, roles, displayName, email) => SessionResponse(Some(id), roles, displayName.orElse(id.displayName), email)

private[auth] object AuthRoutes extends RoutesModule, Logging:

  val errorOutput: EndpointOutput[SecurityError] = ErrorResponse.securityErrors

  // Login can only 404 (unknown provider); the callback additionally carries 400/401/403/502.
  val loginErrorOutput: EndpointOutput[NotFoundError] = ErrorResponse.of[NotFoundError]

  val callbackErrorOutput: EndpointOutput[SecurityError | NotFoundError | BadRequestError | BadGatewayError] =
    ErrorResponse.of[SecurityError, NotFoundError, BadRequestError, BadGatewayError]

  val sessionEndpoint: Endpoint[SecurityInput, Option[String], SecurityError, (SessionResponse, AuthCookies), Any] =
    register(endpoint
      .tag("auth").name("getSession").description("Get the current session")
      .get.in("api" / "auth" / "session")
      .securityIn(securityInput)
      .in(refreshTokenCookie)
      .out(jsonBody[SessionResponse])
      .out(AuthCookies.endpointOutput)
      .errorOut(errorOutput))

  val refreshEndpoint: Endpoint[SecurityInput, String, SecurityError, AuthCookies, Any] =
    register(endpoint
      .tag("auth").name("authRefreshTokens").description("Refresh the users auth tokens")
      .post.in("api" / "auth" / "refresh")
      .securityIn(securityInput)
      .in(cookie[String](refreshTokenCookieName))
      .out(AuthCookies.endpointOutput)
      .errorOut(errorOutput))

  // Clears the local session and, when the provider has an end-session endpoint configured, returns
  // a URL the frontend navigates to so the upstream session is ended as well.
  val logoutEndpoint =
    register(endpoint
      .tag("auth").name("authLogout").description("Logout the current user")
      .post.in("api" / "auth" / "logout")
      .securityIn(securityInput)
      .in(cookie[Option[String]](providerIdTokenCookieName).description("The identity provider ID token, passed on as id_token_hint"))
      .in(requestOrigin)
      .errorOut(errorOutput)
      .out(jsonBody[LogoutResponse])
      .out(statusCode(StatusCode.Ok))
      .out(AuthCookies.endpointOutput))

  val loginEndpoint =
    register(endpoint.tag("auth").name("authLogin").description("Redirect to the identity provider for login")
      .get.in("api" / "auth" / "login" / path[String]("provider"))
      .in(requestOrigin)
      .out(RedirectResponse.endpointOutput.and(setCookie("oauth_login_state")))
      .errorOut(loginErrorOutput))

  val callbackEndpoint =
    register(endpoint.tag("auth").name("authCallback").description("Identity provider callback endpoint")
      .get.in("api" / "auth" / "callback" / path[String]("provider"))
      .in(query[String]("code").description("The OAuth 2.0 authorization code returned by the identity provider"))
      .in(query[String]("state").description("The OAuth 2.0 state parameter returned by the identity provider"))
      .in(cookie[String]("oauth_login_state").description("The state cookie to prevent CSRF attacks"))
      .in(requestOrigin)
      .out(RedirectResponse.endpointOutput)
      .out(AuthCookies.endpointOutput)
      .errorOut(callbackErrorOutput))

  val getIdentityProvidersEndpoint: Endpoint[Unit, Unit, Unit, List[IdentityProviderDto], Any] =
    register(endpoint
      .tag("auth").name("getIdentityProviders").description("Get the list of available identity providers")
      .get.in("api" / "auth" / "identity-providers")
      .out(jsonBody[List[IdentityProviderDto]]))

  /** Translates a domain authentication error into the HTTP error the callback responds with. */
  private[http] def mapAuthenticationErrorToResponse(error: AuthenticationError): SecurityError | NotFoundError | BadGatewayError = error match
    case InvalidCredentials      => SecurityError.Unauthorized
    case UnknownIdentityProvider => NotFoundError("not_found", "Resource not found")
    case MissingEmail            => SecurityError.Forbidden
    case IdentityProviderFailure => BadGatewayError("bad_gateway", "The identity provider returned an invalid response")

  def apply(loginService: FederatedLoginService, authConfig: AuthConfig)(
    using apiSecurity: ApiSecurity
  ): ServerEndpoints[IO] = {

    routes[IO] {
      securedServerLogic(endpoint = refreshEndpoint, authorize = apiSecurity.authorizeXsrf) { _ => refreshToken =>
        loginService.refresh(refreshToken).map:
          case Left(_)               => Left(SecurityError.Unauthorized)
          case Right(authentication) => Right(apiSecurity.createCookies(authentication))
      }

      securedServerLogic(endpoint = sessionEndpoint, authorize = input => Right(apiSecurity.resolvePrincipal(input.accessToken))) {
        principal => refreshToken =>
          if principal.isAnonymous && refreshToken.isDefined then
            loginService.refresh(refreshToken.get).map:
              case Right(authentication)                  =>
                Right(SessionResponse.fromPrincipal(apiSecurity.resolvePrincipal(Some(authentication.accessToken))) -> apiSecurity.createCookies(
                  authentication
                ))
              case Left(_) if apiSecurity.isLoginRequired =>
                Left(SecurityError.Unauthorized)
              case Left(_)                                =>
                Right(SessionResponse.fromPrincipal(principal) -> AuthCookies.empty)
          else if principal.isAnonymous && apiSecurity.isLoginRequired then
            IO.pure(Left(SecurityError.Unauthorized))
          else
            IO.pure(Right(SessionResponse.fromPrincipal(principal) -> AuthCookies.empty))
      }

      securedServerLogic(endpoint = logoutEndpoint, authorize = apiSecurity.authorizeXsrf) { _ => (providerIdTokenCookie, origin) =>
        val logoutUrl = providerIdTokenCookie.flatMap(ProviderIdToken.decode).flatMap(loginService.logoutUrl(_, origin))
        IO.pure(Right((LogoutResponse(logoutUrl), apiSecurity.createLogoutCookes)))
      }

      serverLogic(endpoint = loginEndpoint) { (provider, origin) =>
        loginService.identityProviders.get(provider) match
          case None                 => IO.pure(Left(NotFoundError("not_found", "Resource not found")))
          case Some(providerConfig) =>
            for
              state      <- loginService.createState(provider)
              params      = Map(
                              "client_id"     -> providerConfig.clientId,
                              "response_type" -> "code",
                              "redirect_uri"  -> origin.callbackUri(providerConfig.name),
                              "scope"         -> providerConfig.scopes.mkString(" "),
                              "state"         -> state
                            )
              redirectUri = providerConfig.authorizeUrl.addParams(params)
              stateCookie = CookieValueWithMeta.unsafeApply(
                              value    = state,
                              path     = Some("/"),
                              httpOnly = true,
                              secure   = authConfig.secureCookies,
                              sameSite = Some(SameSite.Lax),
                              expires  = Some(Instant.now().plus(authConfig.oauthStateExpiration.toJava))
                            )
            yield Right(RedirectResponse(redirectUri.toString) -> stateCookie)
      }

      serverLogicT(endpoint = callbackEndpoint) {
        case (provider, code, state, clientState, origin) =>
          for
            _              <- EitherT.fromOption[IO](loginService.identityProviders.get(provider), NotFoundError("not_found", "Resource not found"))
            _              <- EitherT.cond[IO](state == clientState, (), BadRequestError("state_mismatch", "State mismatch"))
            authentication <- loginService.login(provider, code, clientState, origin).leftMap(mapAuthenticationErrorToResponse)
          yield RedirectResponse("/") -> apiSecurity.createCookies(authentication)
      }

      serverLogic(endpoint = getIdentityProvidersEndpoint) { _ =>
        IO.pure(Right(loginService.identityProviders.values.map { provider =>
          IdentityProviderDto(
            name     = provider.name,
            loginUrl = s"/api/auth/login/${provider.name}"
          )
        }.toList))
      }
    }
  }
