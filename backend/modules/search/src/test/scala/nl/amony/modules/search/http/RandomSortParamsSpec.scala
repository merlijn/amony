package nl.amony.modules.search.http

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

class RandomSortParamsSpec extends AnyWordSpecLike with Matchers {

  "RandomSortParams" when {

    "parsing a seed" should {

      "accept four lowercase hex digits" in {
        RandomSortParams.seed(Some("random-0000")) shouldBe Right(Some(0))
        RandomSortParams.seed(Some("random-007b")) shouldBe Right(Some(123))
        RandomSortParams.seed(Some("random-3039")) shouldBe Right(Some(12345))
        RandomSortParams.seed(Some("random-ffff")) shouldBe Right(Some(65535))
      }

      "reject malformed random sorts" in {
        RandomSortParams.seed(Some("random-")).isLeft shouldBe true
        RandomSortParams.seed(Some("random")).isLeft shouldBe true
        RandomSortParams.seed(Some("random-xyz")).isLeft shouldBe true
        RandomSortParams.seed(Some("random-123")).isLeft shouldBe true
        RandomSortParams.seed(Some("random-12345")).isLeft shouldBe true
        RandomSortParams.seed(Some("random-123g")).isLeft shouldBe true
        RandomSortParams.seed(Some("random-ABCD")).isLeft shouldBe true
      }

      "ignore other sorts" in {
        RandomSortParams.seed(Some("title-asc")) shouldBe Right(None)
        RandomSortParams.seed(Some("date_added-desc")) shouldBe Right(None)
        RandomSortParams.seed(None) shouldBe Right(None)
      }
    }

    "parsing an as_of" should {

      "pass through past values" in {
        RandomSortParams.asOf(Some(1000L), now = 2000L) shouldBe Some(1000L)
      }

      "cap future values to now" in {
        RandomSortParams.asOf(Some(3000L), now = 2000L) shouldBe Some(2000L)
      }

      "ignore missing, zero and negative values" in {
        RandomSortParams.asOf(None, now = 2000L) shouldBe None
        RandomSortParams.asOf(Some(0L), now = 2000L) shouldBe None
        RandomSortParams.asOf(Some(-1L), now = 2000L) shouldBe None
      }
    }
  }
}
