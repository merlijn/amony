package nl.amony.modules.search.http

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

class RandomSortTokenSpec extends AnyWordSpecLike with Matchers {

  "RandomSortToken" should {

    "match the frontend TypeScript encoding and decode back to the exact seed and timestamp" in {
      val vectors = List(
        (12345, 1795971600123L, "bm562rdcn3rl"),
        (0, 0L, "dt3z5ndbme5p"),
        (65535, 1732899123456L, "rqjlkwbs2sdz")
      )

      vectors.foreach { case (seed, timestamp, expectedToken) =>
        val token = RandomSortToken.encode(seed, timestamp)
        token shouldBe expectedToken
        RandomSortToken.decode(token) shouldBe Some((seed, timestamp))
      }
    }

    "produce a different obfuscated token when the timestamp changes by 1 millisecond" in {
      val t1 = RandomSortToken.encode(12345, 1795971600000L)
      val t2 = RandomSortToken.encode(12345, 1795971600001L)

      t1 should not equal t2
      RandomSortToken.decode(t1) shouldBe Some((12345, 1795971600000L))
      RandomSortToken.decode(t2) shouldBe Some((12345, 1795971600001L))
    }

    "reject malformed tokens" in {
      RandomSortToken.decode("too-short") shouldBe None
      RandomSortToken.decode("123456789012") shouldBe None
      RandomSortToken.decode("UPPERCASE123") shouldBe None
    }
  }
}
