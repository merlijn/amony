package nl.amony.modules.auth.api

import java.time.Instant
import scala.util.Failure

import io.circe
import io.circe.*
import pdi.jwt.JwtClaim
import scribe.Logging

import nl.amony.modules.auth.{JwtAlgorithmConfig, JwtConfig}

case class JwtClaims(roles: Set[Role], displayName: Option[String] = None, email: Option[String] = None) derives Codec

class JwtDecoder(algo: JwtAlgorithmConfig) extends Logging:
  def decode(token: String): Either[Throwable, Authenticated] =
    for
      decoded <- algo.decode(token).toEither
      content <- parser.decode[JwtClaims](decoded.content)
      subject <- decoded.subject.toRight(new IllegalStateException("Token subject is missing"))
      userId  <- UserId.parse(subject).left.map(new IllegalArgumentException(_))
    yield Authenticated(userId, content.roles, content.displayName, content.email)

class TokenManager(jwtConfig: JwtConfig) {

  private val expirationInSeconds = jwtConfig.accessTokenExpiration.toSeconds

  def refreshAuthentication(refreshToken: String): Option[Authentication] = {
    jwtConfig.algorithm.decode(refreshToken) match {
      case scala.util.Success(token) => Some(createAccessAndRefreshTokens(token.subject, token.content))
      case scala.util.Failure(_)     => None
    }
  }

  def createAccessAndRefreshTokens(
    maybeSubject: Option[String],
    roles: Set[Role],
    displayName: Option[String] = None,
    email: Option[String]       = None
  ): Authentication = {
    val content = Encoder[JwtClaims].apply(JwtClaims(roles, displayName, email)).noSpaces

    createAccessAndRefreshTokens(maybeSubject, content)
  }

  private def createAccessAndRefreshTokens(maybeSubject: Option[String], content: String): Authentication = {

    val now = Instant.now

    val accessTokenClaim = JwtClaim(
      expiration = Some(now.plusSeconds(expirationInSeconds).getEpochSecond),
      issuedAt   = Some(now.getEpochSecond),
      notBefore  = Some(now.getEpochSecond),
      subject    = maybeSubject,
      content    = content
    )

    val refreshTokenClaim = JwtClaim(
      expiration = Some(now.plusSeconds(jwtConfig.refreshTokenExpiration.toSeconds).getEpochSecond),
      issuedAt   = Some(now.getEpochSecond),
      notBefore  = Some(now.getEpochSecond),
      subject    = maybeSubject,
      content    = content
    )

    Authentication(jwtConfig.algorithm.encode(accessTokenClaim), jwtConfig.algorithm.encode(refreshTokenClaim))
  }
}
