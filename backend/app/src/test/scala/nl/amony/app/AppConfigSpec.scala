package nl.amony.app

import com.typesafe.config.ConfigFactory
import org.scalatest.wordspec.AnyWordSpecLike
import pureconfig.ConfigSource
import scribe.Logging

import nl.amony.modules.resources.api.ImageFormat
import nl.amony.platform.subprocess.HardwareDecodeMode

class AppConfigSpec extends AnyWordSpecLike with Logging {

  "AppConfig" should {
    "successfully load config" in {
      val appConfig: AppConfig = ConfigSource.fromConfig(ConfigFactory.load()).at("amony").loadOrThrow[AppConfig]
      logger.info(s"Parsed config: $appConfig")
      assert(appConfig.api.allowedHosts.nonEmpty)
      assert(appConfig.resources.previews.allowedResolutions.nonEmpty)
      assert(appConfig.resources.previews.allowedResolutions.contains(appConfig.resources.previews.defaultResolution))
      assert(appConfig.resources.previews.supportedImageFormats.nonEmpty)
      assert(appConfig.resources.previews.supportedVideoFormats == List("mp4"))
      // AVIF is dropped by default: the bundled SVT-AV1 encoder cannot encode sides below 64px.
      assert(!appConfig.resources.previews.supportedImageFormats.contains(ImageFormat.Avif))
      // Encoder arguments are configured per format rather than hardcoded in ImageFormat.
      assert(appConfig.resources.previews.formatOptions.get(ImageFormat.Avif).exists(_.contains("libsvtav1")))
      assert(appConfig.resources.previews.tiles.intervalLadder.map(_.toMillis) == List(250L, 500L, 1000L, 2000L, 5000L, 10000L))
      assert(appConfig.resources.previews.tiles.targetFrames == 200)
      assert(appConfig.resources.previews.tiles.spritePixels == 20480)
      assert(appConfig.database.poolSize == 10)
      assert(appConfig.mediaProcessing.maxConcurrent > 0)
      assert(appConfig.mediaProcessing.maxQueued > 0)
      assert(appConfig.mediaProcessing.hardwareDecode.enabled == false)
      assert(appConfig.mediaProcessing.hardwareDecode.mode == HardwareDecodeMode.Vaapi)
      assert(appConfig.mediaProcessing.hardwareDecode.vaapiDevice == "/dev/dri/renderD128")
      // Embedded Solr is the default; an external URL switches the search module to HTTP.
      assert(appConfig.search.solr.externalUrl.isEmpty)
    }

    "read an external Solr URL override" in {
      val config    = ConfigFactory.parseString("""amony.search.solr.external-url = "http://solr:8983/solr"""").withFallback(ConfigFactory.load())
      val appConfig = ConfigSource.fromConfig(config).at("amony").loadOrThrow[AppConfig]
      assert(appConfig.search.solr.externalUrl.contains("http://solr:8983/solr"))
    }
  }
}
