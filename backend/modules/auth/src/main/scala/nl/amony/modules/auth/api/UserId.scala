package nl.amony.modules.auth.api

import java.util.UUID
import scala.util.Try

import io.circe.{Codec, Decoder, Encoder}
import pureconfig.ConfigReader
import pureconfig.error.CannotConvert
import sttp.tapir.Schema

opaque type UserId <: UUID = UUID

object UserId:

  def apply(id: UUID): UserId = id

  extension (id: UserId)
    def value: UUID = id

    def isSystem: Boolean = isInGroup(id, 0)

    def isApp: Boolean = isInGroup(id, 1)

    def displayName: Option[String] =
      if id == system then Some("system") else if id == superUser then Some("superuser") else None

  def parse(value: String): Either[String, UserId] =
    val candidate = value.strip()
    if !CanonicalUuid.matches(candidate) then Left(s"Invalid user id: $value")
    else
      Try(UUID.fromString(candidate)).toEither.left
        .map(_ => s"Invalid user id: $value")
        .flatMap(uuid => if isValid(uuid) then Right(UserId(uuid)) else Left(s"Invalid user id: $value"))

  def fromConfigString(value: String): Either[String, UserId] = value.strip() match
    case "system" | "admin" => Right(system)
    case other              => parse(other)

  def randomUser(): UserId = UserId(UUID.randomUUID())

  def randomApp(): UserId =
    val random = UUID.randomUUID()
    var msb    = random.getMostSignificantBits
    msb &= 0x00000000ffffffffL
    msb &= ~0xffff0000L
    msb |= 1L << 16
    msb &= ~0xf000L
    msb |= 8L << 12
    UserId(new UUID(msb, random.getLeastSignificantBits))

  val system: UserId    = UserId(UUID.fromString("00000000-0000-8000-8000-000000000000"))
  val superUser: UserId = UserId(UUID.fromString("00000000-0000-8000-8000-000000000001"))

  given schema: Schema[UserId] = Schema.schemaForUUID

  given codec: Codec[UserId] = Codec.from(
    Decoder[UUID].emap(uuid => if isValid(uuid) then Right(UserId(uuid)) else Left(s"Invalid user id: $uuid")),
    Encoder[UUID].contramap(_.value)
  )

  given configReader: ConfigReader[UserId] =
    ConfigReader.fromString[UserId](value => UserId.fromConfigString(value).left.map(CannotConvert(value, "UserId", _)))

  private val CanonicalUuid = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$".r

  private def group(id: UUID): Long = (id.getMostSignificantBits >>> 16) & 0xffffL

  private def isInGroup(id: UserId, expected: Long): Boolean =
    val uuid = id.value
    uuid.version() == 8 && (uuid.getMostSignificantBits >>> 32) == 0 && group(uuid) == expected

  private def isValid(uuid: UUID): Boolean =
    if uuid.variant() != 2 then false
    else
      uuid.version() match
        case 4 => true
        case 8 => (uuid.getMostSignificantBits >>> 32) == 0 && (group(uuid) == 0 || group(uuid) == 1)
        case _ => false
