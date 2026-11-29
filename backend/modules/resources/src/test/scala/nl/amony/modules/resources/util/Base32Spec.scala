package nl.amony.modules.resources.util

import org.apache.commons.codec.binary.Base32 as ApacheBase32
import org.scalatest.wordspec.AnyWordSpecLike

class Base32Spec extends AnyWordSpecLike {

  "Base32" when {

    "encoding known byte sequences" should {

      "encode single bytes, two bytes and five bytes correctly" in {
        // single byte
        assert(Base32.encode(Array(0x00.toByte)) == "aa") // 00000|000
        assert(Base32.encode(Array(0x01.toByte)) == "ab") // 00000|001
        assert(Base32.encode(Array(0x88.toByte)) == "ra") // 10001|000
        assert(Base32.encode(Array(0xff.toByte)) == "7h") // 11111|111

        // 2 bytes
        assert(Base32.encode(Array(0x00.toByte, 0x00.toByte)) == "aaaa") // 00000|00000|00000|0
        assert(Base32.encode(Array(0x88.toByte, 0x88.toByte)) == "rcea") // 10001|00010|00100|0
        assert(Base32.encode(Array(0xff.toByte, 0xff.toByte)) == "777b") // 11111|11111|11111|1

        // 5 bytes
        assert(Base32.encode(Array(
          0x00.toByte,
          0x00.toByte,
          0x00.toByte,
          0x00.toByte,
          0x00.toByte
        )) == "aaaaaaaa") // 00000|00000|00000|00000|00000|00000|00000|00000
        assert(Base32.encode(Array(
          0x88.toByte,
          0x88.toByte,
          0x88.toByte,
          0x88.toByte,
          0x88.toByte
        )) == "rceircei") // 10001|00010|00100|01000|10001|00010|00100|01000
        assert(Base32.encode(Array(
          0xff.toByte,
          0xff.toByte,
          0xff.toByte,
          0xff.toByte,
          0xff.toByte
        )) == "77777777") // 11111|11111|11111|11111|11111|11111|11111|11111
      }
    }

    "encoding edge cases" should {

      "encode an empty array to an empty string" in
        assert(Base32.encode(Array.emptyByteArray) == "")

      "match a bit-by-bit reference implementation for any length" in {
        def reference(bytes: Array[Byte]): String =
          bytes
            .flatMap(b => (7 to 0 by -1).map(i => (b >> i) & 1))
            .grouped(5)
            .map(group => Base32.alphabet(group.foldLeft(0)((acc, bit) => (acc << 1) | bit)))
            .mkString

        val rnd = new scala.util.Random(42)

        (0 to 25).foreach { length =>
          val bytes = rnd.nextBytes(length)
          assert(Base32.encode(bytes) == reference(bytes), s"length $length")
        }
      }

      "encode aligned input and reject input that is not a multiple of 5 bytes" in {
        assert(Base32.encodeAligned(Array.fill[Byte](15)(0)) == "a" * 24)
        assert(Base32.encodeAligned(Array.emptyByteArray) == "")

        assertThrows[IllegalArgumentException](Base32.encodeAligned(Array[Byte](1)))
        assertThrows[IllegalArgumentException](Base32.encodeAligned(Array[Byte](1, 2, 3)))
      }
    }

    "encoding an arbitrary byte sequence" should {

      "match the Apache Commons Codec implementation" in {
        val rnd          = new scala.util.Random()
        val apacheBase32 = new ApacheBase32()

        (0 until 100).foreach { _ =>
          // we use a multiple of 5 bytes since standard base 32 encoding uses padding and we don't
          val bytes = rnd.nextBytes((rnd.nextInt(3) + 1) * 5)
          assert(Base32.encode(bytes) == apacheBase32.encodeAsString(bytes).toLowerCase)
        }
      }
    }
  }
}
