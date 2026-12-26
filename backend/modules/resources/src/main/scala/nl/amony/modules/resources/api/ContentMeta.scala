package nl.amony.modules.resources.api

import scala.util.{Failure, Try}

import io.circe.Json

import nl.amony.platform.subprocess.ffmpeg.tasks.FFProbeModel.{FFProbeOutput, given}
import nl.amony.platform.subprocess.magick.MagickImageMeta

case class ToolScan(toolName: String, toolData: Json) derives io.circe.Codec

case class ContentMeta(
  contentType: Option[String]              = None,
  mediaProperties: Option[MediaProperties] = None,
  toolScan: Option[ToolScan]               = None
) derives io.circe.Codec {

  /** A changed content type replaces the old scan; otherwise a failed scan keeps the properties already known. */
  def updatedWith(fresh: ContentMeta): ContentMeta =
    if fresh.contentType != contentType then fresh
    else
      copy(
        mediaProperties = if fresh.toolScan.isDefined then preserveStreamable(fresh.mediaProperties) else mediaProperties,
        toolScan        = if fresh.toolScan.isDefined then fresh.toolScan else toolScan
      )

  private def preserveStreamable(fresh: Option[MediaProperties]): Option[MediaProperties] =
    (mediaProperties, fresh) match
      case (Some(existing: VideoProperties), Some(updated: VideoProperties)) if updated.streamable.isEmpty =>
        Some(updated.copy(streamable = existing.streamable))
      case _                                                                                               => fresh
}

object ContentMeta:

  val empty: ContentMeta = ContentMeta()

  /** Metadata from a fresh scan of the resource, keeping the raw tool output even when its properties cannot be parsed. */
  def scanned(toolScan: ToolScan): ContentMeta =
    ContentMeta(mediaProperties = MediaProperties.from(toolScan).toOption, toolScan = Some(toolScan))

  /** Metadata projected from the search index, which does not store the raw tool output. */
  def indexed(
    mediaProperties: Option[MediaProperties],
    contentType: Option[String] = None
  ): ContentMeta = ContentMeta(contentType = contentType, mediaProperties = mediaProperties)

sealed trait MediaProperties derives io.circe.Codec

case class VideoProperties(
  width: Int,
  height: Int,
  fps: Float,
  durationInMillis: Int,
  codec: Option[String]           = None,
  /** Set when the video uses non-square pixels, so output must be scaled to an explicit size. */
  pixelAspectRatio: Option[Float] = None,
  /** Whether the video index is at the start of the file, allowing progressive playback. */
  streamable: Option[Boolean]     = None
) extends MediaProperties derives io.circe.Codec

case class ImageProperties(width: Int, height: Int, metaData: Map[String, String] = Map.empty) extends MediaProperties
    derives io.circe.Codec

object MediaProperties:

  def from(toolScan: ToolScan): Try[MediaProperties] = toolScan.toolName match {
    case s if s.startsWith("ffprobe/") =>
      for
        decoded <- toolScan.toolData.as[FFProbeOutput].toTry
        result  <- ffprobeOutputToContentMeta(decoded)
      yield result

    case s if s.startsWith("magick/") =>
      for
        decoded <- toolScan.toolData.as[List[MagickImageMeta]].toTry
        result  <- magickOutputToContentMeta(decoded)
      yield result

    case other => Failure(new Exception(s"Unknown tool meta source: $other"))
  }

  def magickOutputToContentMeta(magickResult: List[MagickImageMeta]): Try[ImageProperties] = magickResult.headOption
    .map(magick => ImageProperties(width = magick.image.geometry.width, height = magick.image.geometry.height, metaData = magick.image.properties))
    .toRight(new Exception("No video stream found")).toTry

  def ffprobeOutputToContentMeta(FFProbeOutput: FFProbeOutput): Try[VideoProperties] = FFProbeOutput.firstVideoStream.map {
    stream =>
      // ffmpeg autorotates while decoding, so previews must be planned from the displayed
      // dimensions rather than the coded ones.
      VideoProperties(
        width            = stream.displayWidth,
        height           = stream.displayHeight,
        durationInMillis = stream.durationMillis,
        fps              = stream.fps.toFloat,
        codec            = Some(stream.codec_name),
        pixelAspectRatio = stream.pixelAspectRatio.map(_.toFloat)
      )
  }.toRight(new Exception("No video stream found")).toTry
