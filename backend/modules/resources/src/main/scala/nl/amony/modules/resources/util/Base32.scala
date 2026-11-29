package nl.amony.modules.resources.util

/**
 * Encodes bytes as lowercase Base32 without padding.
 *
 * Bits are consumed 5 at a time, most significant first. A trailing group of fewer than 5 bits is encoded
 * right-aligned instead of left-aligned (zero-padded) as in RFC 4648, so only inputs of a multiple of 5 bytes match a
 * standard Base32 encoder. Production code should use [[encodeAligned]].
 */
object Base32 {

  val alphabet = "abcdefghijklmnopqrstuvwxyz234567".toCharArray

  /**
   * Like [[encode]], but rejects input that is not a multiple of 5 bytes, the only length for which every 5-bit group
   * is full and the result is standard Base32.
   */
  def encodeAligned(bytes: Array[Byte]): String = {
    require(bytes.length % 5 == 0, s"Base32 input must be a multiple of 5 bytes, got ${bytes.length}")
    encode(bytes)
  }

  def encode(bytes: Array[Byte]): String = {
    val result = new Array[Char]((bytes.length * 8 + 4) / 5)

    var buffer       = 0
    var bufferedBits = 0
    var i            = 0
    var o            = 0

    while i < bytes.length do {
      buffer = (buffer << 8) | (bytes(i) & 0xff)
      bufferedBits += 8

      while bufferedBits >= 5 do {
        bufferedBits -= 5
        result(o) = alphabet((buffer >>> bufferedBits) & 0x1f)
        o += 1
      }

      buffer &= (1 << bufferedBits) - 1
      i += 1
    }

    if bufferedBits > 0 then result(o) = alphabet(buffer)

    new String(result)
  }
}
