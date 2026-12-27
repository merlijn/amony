package nl.amony.modules.resources.api

import io.circe.{Codec, Decoder, Encoder}

/** Whether a resource is visible to every user with bucket access (`Public`) or only to its owner (`Private`). */
enum Visibility(val wire: String):
  case Private extends Visibility("private")
  case Public  extends Visibility("public")

object Visibility:

  def parse(value: String): Option[Visibility] = values.find(_.wire == value.toLowerCase)

  given Codec[Visibility] = Codec.from(
    Decoder[String].emap(value => parse(value).toRight(s"Invalid visibility: $value")),
    Encoder[String].contramap(_.wire)
  )
