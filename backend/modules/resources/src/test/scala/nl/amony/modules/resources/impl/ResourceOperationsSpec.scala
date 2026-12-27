package nl.amony.modules.resources.impl

import java.nio.file.Files
import java.util.UUID
import scala.concurrent.duration.*

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike
import org.typelevel.otel4s.metrics.Meter
import org.typelevel.otel4s.trace.Tracer

import nl.amony.modules.auth.api.UserId
import nl.amony.modules.resources.api.*
import nl.amony.platform.subprocess.{ProcessLimiter, ProcessSettings}

class ResourceOperationsSpec extends AnyWordSpecLike with Matchers:

  given Meter[IO]  = Meter.noop[IO]
  given Tracer[IO] = Tracer.noop[IO]

  private def ops(dir: java.nio.file.Path): ResourceOperations =
    val storage = LocalDirectoryStorageConfig(
      path               = dir,
      sync               = ScanConfig(
        enabled         = false,
        syncOnStartup   = false,
        newFilesOwner   = UserId.system,
        pollInterval    = 60.seconds,
        includePatterns = List("**/*"),
        excludePatterns = Nil
      ),
      relativeUploadPath = java.nio.file.Path.of("_upload")
    )
    val store   = LocalDirectoryStore(storage)
    ResourceOperations(
      1,
      ThumbnailFormats(List(ImageFormat.Webp)),
      ThumbnailResolutions(List(512), 512, 64),
      ProcessSettings(),
      ProcessLimiter.unlimited,
      store
    )

  private def resource(path: String): ResourceInfo =
    ResourceInfo(
      bucketId    = BucketId("bucket"),
      resourceId  = ResourceId(UUID.randomUUID().toString),
      userId      = UserId.system,
      path        = ResourcePath(path),
      partialHash = "test-hash",
      size        = 1L
    )

  "ResourceOperations" when {

    "scanning content metadata" should {

      "detect the content type of an extensionless local file from its original name" in {
        val dir   = Files.createTempDirectory("amony-ops-spec")
        val local = Files.createTempFile("amony-upload-", "")
        Files.write(local, Array[Byte](0x1a, 0x45, 0xdf.toByte, 0xa3.toByte))

        val meta = ops(dir).contentMeta(ContentLocation.LocalFile(local, Some("clip.mkv"))).value.unsafeRunSync()

        meta.map(_.contentType) shouldBe Right(Some("video/x-matroska"))
      }
    }

    "deriving a resource" should {

      "return an error when the source file is gone" in {
        val operations = ops(Files.createTempDirectory("amony-ops-spec"))

        operations
          .derivedResource(resource("missing.mp4"), VideoFragment(Some(512), None, 0L, 1000L))
          .value
          .unsafeRunSync() should matchPattern { case Left(DerivedResourceError.SourceMissing(_, _)) => }
      }

      "return cached derived content without opening the source" in {
        val dir        = Files.createTempDirectory("amony-ops-spec")
        val storage    = LocalDirectoryStorageConfig(
          path               = dir,
          sync               = ScanConfig(
            enabled         = false,
            syncOnStartup   = false,
            newFilesOwner   = UserId.system,
            pollInterval    = 60.seconds,
            includePatterns = List("**/*"),
            excludePatterns = Nil
          ),
          relativeUploadPath = java.nio.file.Path.of("_upload")
        )
        val store      = LocalDirectoryStore(storage)
        val operations = ResourceOperations(
          1,
          ThumbnailFormats(List(ImageFormat.Webp)),
          ThumbnailResolutions(List(512), 512, 64),
          ProcessSettings(),
          ProcessLimiter.unlimited,
          store
        )
        val res        = resource("missing.mp4")
        val op         = VideoFragment(Some(512), None, 0L, 1000L)
        val key        = StoreKey.derived(res.resourceId, ResourceOperation.contentVersion(res), op)
        store.putBytes(key, Some(op.contentType), "cached-clip".getBytes).unsafeRunSync()

        operations.derivedResource(res, op).value.unsafeRunSync() match
          case Right(ResourceContent.Streamed(streamed)) =>
            streamed.stream.through(fs2.text.utf8.decode).compile.string.unsafeRunSync() shouldBe "cached-clip"
          case other                                     => fail(s"Expected cached streamed content, got $other")
      }

      "return an error for an invalid path" in {
        val operations = ops(Files.createTempDirectory("amony-ops-spec"))

        operations
          .derivedResource(resource("/abs.mp4"), VideoFragment(Some(512), None, 0L, 1000L))
          .value
          .unsafeRunSync() should matchPattern { case Left(DerivedResourceError.InvalidPath(_, _)) => }
      }
    }
  }
