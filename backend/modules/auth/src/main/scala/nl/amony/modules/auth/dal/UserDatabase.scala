package nl.amony.modules.auth.dal

import cats.effect.{IO, Resource}
import scribe.Logging
import skunk.*
import skunk.Session
import skunk.codec.all.*
import skunk.implicits.*

private[auth] class UserDatabase(pool: Resource[IO, Session[IO]]) extends Logging:

  private val getByIdQuery: skunk.Query[java.util.UUID, UserRow] =
    sql"SELECT ${UserRow.columns} FROM users WHERE id = $uuid".query(UserRow.decoder)

  private val getByEmailQuery: skunk.Query[String, UserRow] =
    sql"SELECT ${UserRow.columns} FROM users WHERE email = ${varchar(64)}".query(UserRow.decoder)

  private val insertQuery: skunk.Command[UserRow] =
    sql"""
      INSERT INTO users (id, email, auth_provider, auth_subject, time_registered)
      VALUES ($uuid, ${varchar(64)}, ${varchar(64)}, ${varchar(64)}, $timestamptz)
    """.command.to[UserRow]

  def getById(userId: java.util.UUID): IO[Option[UserRow]] =
    pool.use(_.prepare(getByIdQuery).flatMap(_.option(userId)))

  def getByEmail(email: String): IO[Option[UserRow]] =
    pool.use(_.prepare(getByEmailQuery).flatMap(_.option(email)))

  def insert(user: UserRow): IO[Unit] =
    pool.use(_.prepare(insertQuery).flatMap(_.execute(user))).map(_ => ())
