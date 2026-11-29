package nl.amony.modules.search.http

/** Obfuscates a `(seed, timestampMillis)` pair into a 12-character lowercase Base32 token using a 6-round 60-bit
  * Feistel network (split into two 30-bit halves).
  *
  * Bit layout before permutation:
  *   - `left0` (30 bits): top 30 bits of the 44-bit `timestampMillis`
  *   - `right0` (30 bits): low 14 bits of `timestampMillis` shifted left by 16, ORed with the 16-bit `seed`
  */
private[search] object RandomSortToken:

  private val Alphabet = "abcdefghijklmnopqrstuvwxyz234567"
  private val Mask30   = 0x3fffffff
  private val Rounds   = 6

  def encode(seed: Int, timestampMillis: Long): String =
    val tsClamped = timestampMillis & 0xfffffffffffL
    val left0     = ((tsClamped >>> 14) & Mask30.toLong).toInt
    val tsLow     = (tsClamped & 0x3fffL).toInt
    val right0    = ((tsLow << 16) | (seed & 0xffff)) & Mask30

    var left  = left0
    var right = right0
    for r <- 0 until Rounds do
      val nextRight = (left ^ roundFunction(right, r)) & Mask30
      left  = right
      right = nextRight

    encode30(left) + encode30(right)

  def decode(token: String): Option[(seed: Int, timestampMillis: Long)] =
    if token.length != 12 then None
    else
      for
        encLeft  <- decode30(token.substring(0, 6))
        encRight <- decode30(token.substring(6, 12))
      yield
        var left  = encLeft
        var right = encRight
        for r <- (0 until Rounds).reverse do
          val prevLeft = (right ^ roundFunction(left, r)) & Mask30
          right = left
          left  = prevLeft

        val seed            = right & 0xffff
        val tsLow           = (right >>> 16) & 0x3fff
        val timestampMillis = (left.toLong << 14) | tsLow.toLong
        (seed, timestampMillis)

  private def roundFunction(value: Int, round: Int): Int =
    var h = value ^ (round * 0x9e3779b9) ^ 0x85ebca6b
    h = (h ^ (h >>> 16)) * 0x7feb352d
    h = (h ^ (h >>> 15)) * 0x846ca68b
    (h ^ (h >>> 16)) & Mask30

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
