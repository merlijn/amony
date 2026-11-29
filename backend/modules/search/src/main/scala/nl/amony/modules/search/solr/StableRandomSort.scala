package nl.amony.modules.search.solr

import scala.util.hashing.MurmurHash3

import nl.amony.modules.search.solr.SolrSchema.FieldNames

/** Deterministic seeded random ordering implemented with built-in Solr math function queries.
  *
  * Each document is assigned two static coordinates `(random_a_i, random_b_i)` in `[0, Prime)` derived from its
  * `resourceId`. At query time, a 2D invertible affine transformation over `GF(Prime)` is derived from the user seed.
  * Because `Prime = 4093 < 2^12` and multipliers are capped at `HalfPrime = 2046`, all intermediate products and sums
  * stay below `4093 * 4092 = 16,748,556 < 2^24`, so Solr's 32-bit float function evaluation is 100% exact.
  */
private[solr] object StableRandomSort:

  val Prime: Int     = 4093
  val HalfPrime: Int = Prime / 2

  def coordinates(resourceId: String): (Int, Int) =
    val h1 = MurmurHash3.stringHash(resourceId, 0x5f3759df)
    val h2 = MurmurHash3.stringHash(resourceId, 0x9e3779b9)
    (Math.floorMod(h1, Prime), Math.floorMod(h2, Prime))

  def sortClause(seed: Int, direction: String): String =
    val h1 = splitMix64(seed.toLong)
    val h2 = splitMix64(h1)

    val a1 = 1 + Math.floorMod(h1, HalfPrime).toInt
    val b1 = 1 + Math.floorMod(h1 >>> 16, HalfPrime).toInt
    val c1 = Math.floorMod(h1 >>> 32, Prime).toInt

    val a2         = 1 + Math.floorMod(h2, HalfPrime).toInt
    val b2Original = 1 + Math.floorMod(h2 >>> 16, HalfPrime).toInt
    val b2         =
      if Math.floorMod(a1 * b2Original - a2 * b1, Prime) != 0 then b2Original
      else 1 + (b2Original % HalfPrime)
    val c2         = Math.floorMod(h2 >>> 32, Prime).toInt

    val primary   = s"mod(sum(product(${FieldNames.randomA},$a1),sum(product(${FieldNames.randomB},$b1),$c1)),$Prime) $direction"
    val secondary = s"mod(sum(product(${FieldNames.randomA},$a2),sum(product(${FieldNames.randomB},$b2),$c2)),$Prime) $direction"
    val tieBreak  = s"${FieldNames.id} $direction"

    s"$primary, $secondary, $tieBreak"

  private def splitMix64(x: Long): Long =
    var z = x + 0x9e3779b97f4a7c15L
    z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L
    z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL
    z ^ (z >>> 31)
