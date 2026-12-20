package nl.amony.modules.auth.dal

import java.time.{OffsetDateTime, ZoneOffset}

import skunk.Decoder
import skunk.codec.all.*
import skunk.implicits.sql

import nl.amony.modules.auth.api.{User, UserId}

private[auth] case class OAuthStateRow(id: Long, provider: String, created_at: OffsetDateTime)

private[auth] object OAuthStateRow {
  val columns                         = sql"id, provider, created_at"
  val decoder: Decoder[OAuthStateRow] = (int8 *: varchar(64) *: timestamptz).to[OAuthStateRow]
}

private[auth] case class UserRow(
  id: java.util.UUID,
  email: String,
  oauth_provider: String,
  oauth_subject: String,
  time_registered: OffsetDateTime,
  display_name: Option[String]
) {

  def toUser: User =
    User(
      id             = UserId(id),
      email          = email,
      authProvider   = oauth_provider,
      authSubject    = oauth_subject,
      timeRegistered = time_registered.toInstant,
      displayName    = display_name
    )
}

private[auth] object UserRow {

  val columns = sql"id, email, auth_provider, auth_subject, time_registered, display_name"

  val decoder: Decoder[UserRow] =
    (uuid *: varchar(64) *: varchar(64) *: varchar(64) *: timestamptz *: varchar(128).opt).to[UserRow]

  def fromUser(user: User): UserRow =
    UserRow(
      id              = user.id,
      email           = user.email,
      oauth_provider  = user.authProvider,
      oauth_subject   = user.authSubject,
      time_registered = user.timeRegistered.atOffset(ZoneOffset.UTC),
      display_name    = user.displayName
    )
}
