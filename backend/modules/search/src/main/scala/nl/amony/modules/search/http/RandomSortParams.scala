package nl.amony.modules.search.http

import nl.amony.platform.tapir.error.BadRequestError

/** Parsing rules for the transparent random-sort URL parameters: `sort=random-<seed>` and `as_of=<millis>`. */
private[search] object RandomSortParams:

  val MaxSeed = 65535

  private val RandomPattern = raw"random-(\d{1,5})".r

  /** The random seed, or `Left` when the sort looks random but is malformed. `Right(None)` means it is not a random sort. */
  def seed(sort: Option[String]): Either[BadRequestError, Option[Int]] =
    sort match
      case Some(RandomPattern(seed))          =>
        val value = seed.toInt
        if value <= MaxSeed then Right(Some(value)) else invalid(sort.getOrElse(""))
      case Some(value) if isRandomSort(value) => invalid(value)
      case _                                  => Right(None)

  /** Parses the `as_of` ceiling and caps it to `now`. Invalid and non-positive values are ignored. */
  def asOf(value: Option[Long], now: Long): Option[Long] =
    value.filter(_ > 0).map(timestamp => math.min(timestamp, now))

  private def isRandomSort(value: String): Boolean =
    value == "random" || value.startsWith("random-")

  private def invalid(value: String): Either[BadRequestError, Option[Int]] =
    Left(
      BadRequestError(
        "invalid_sort",
        s"'$value' is not a valid random sort; expected 'random-<seed>' with 0 <= seed <= $MaxSeed"
      )
    )
