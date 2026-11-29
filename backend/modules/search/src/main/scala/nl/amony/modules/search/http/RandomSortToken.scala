package nl.amony.modules.search.http

/** Encodes a `(seed, timestampMillis)` pair as a 12-character lowercase Base32 token.
  *
  * The two 30-bit halves are encoded directly, without any permutation, so the token is an encoding rather than an
  * obfuscation: the exact seed and timestamp are recoverable with [[decode]]. Keeping the two halves below 2^30 also
  * keeps the layout within JavaScript's 32-bit bitwise operations.
  *
  * Bit layout:
  *   - `left` (30 bits): top 30 bits of the 44-bit `timestampMillis`
  *   - `right` (30 bits): low 14 bits of `timestampMillis` shifted left by 16, ORed with the 16-bit `seed`
  */
private[search] object RandomSortToken:

  private val Alphabet = "abcdefghijklmnopqrstuvwxyz234567"
  private val Mask30   = 0x3fffffff

  def encode(seed: Int, timestampMillis: Long): String =
    val timestamp = timestampMillis & 0xfffffffffffL
    val left      = ((timestamp >>> 14) & Mask30).toInt
    val right     = (((timestamp & 0x3fff).toInt << 16) | (seed & 0xffff)) & Mask30

    encode30(left) + encode30(right)

  def decode(token: String): Option[(seed: Int, timestampMillis: Long)] =
    if token.length != 12 then None
    else
      for
        left  <- decode30(token.substring(0, 6))
        right <- decode30(token.substring(6, 12))
      yield
        val seed            = right & 0xffff
        val timestampMillis = (left.toLong << 14) | (right >>> 16).toLong
        (seed, timestampMillis)

  private def encode30(value: Int): String =
    val chars = new Array[Char](6)
    for i <- 0 until 6 do
      val shift = 25 - (i * 5)
      chars(i) = Alphabet.charAt((value >>> shift) & 0x1f)
    new String(chars)

  private def decode30(str: String): Option[Int] =
    if str.length != 6 then None
    else
      var result = 0
      var i      = 0
      var valid  = true
      while i < 6 && valid do
        val idx = Alphabet.indexOf(str.charAt(i))
        if idx < 0 then valid = false
        else result           = (result << 5) | idx
        i += 1
      Option.when(valid)(result)
