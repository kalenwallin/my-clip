package expo.modules.clip

/** Finds a one-time code in a message. Has no Android dependencies, so it can be tested on its own. */
object CodeFinder {
  private val IGNORE = RegexOption.IGNORE_CASE

  /** The last line of texts made for autofill, such as "@example.com #123456". */
  private val autofill = Regex("""^@[\w.-]+\.\w+ #([A-Za-z0-9]{4,10})\b""", RegexOption.MULTILINE)
  private val links = Regex("""https?://\S+|www\.\S+|\S+@\S+\.\w+""", IGNORE)

  /** Codes that aren't for signing in. */
  private val otherCodes = Regex(
    """\b(promo(tion(al)?)?|discount|coupon|voucher|offer|referral|invite|gift|zip|postal|post|area|country|error|status|exit|source|qr|bar|dress|tracking)[ -]?codes?\b""", IGNORE)

  private val keywords = Regex(
    """(?<!\p{L})(codes?(?! (reviews?|freeze|base|of conduct))|otp|passcodes?|pin|2fa|verification|verify|one[- ]time|(temporary|login|sign-in) password|""" +
      // Spanish, Portuguese, French, Italian, German, Dutch, Polish, Turkish, Indonesian and Russian.
      """código|codigo|codice|\p{L}*code|kod\p{L}*|kode|код\p{L}*)(?!\p{L})|""" +
      """验证码|驗證碼|認証コード|確認コード|인증번호|رمز|ओटीपी|कोड""", IGNORE)

  /** 4 to 8 digits, optionally split in the middle. Skips prices, dates, times, phone and card numbers. */
  private val digits = Regex(
    """(?<![\p{L}\d#*$€£₹¥/+.,:-])(?<!\d[ )])(?:[A-Z]{1,3}-)?(\d{3}[ -]\d{3}|\d{4}[ -]\d{4}|\d{4,8})(?![\p{L}\d%$€£/]|[.,:-]\d| \d{3})""")
  private val ending = Regex("""(ending( in| with)?|ends in|last (4|four)( digits)?|account|acct\.?|card|order|invoice|ref(erence)?|case|ticket|flight)[ :#-]*(number |no\.? ?)?$""", IGNORE)

  /** Letters and digits mixed, only straight after a keyword: "Your code is X7K9Q2". */
  private val mixed = Regex("""(?<!\p{L})(?:code|passcode|otp)(?: is)?[: ]\s*(?=[A-Z]*\d)(?=\d*[A-Z])([A-Z0-9]{5,8})\b""")
  private val year = Regex("""(19|20)\d\d""")

  /** How far a code can be from the word that explains it. Emails often have a sentence in between. */
  private const val REACH = 160

  fun find(message: String): String? {
    autofill.find(message)?.let { return it.groupValues[1] }
    val text = message.replace(links, " ").replace(otherCodes, " ")
    val words = keywords.findAll(text).map { it.range }.toList()
    if (words.isEmpty()) return null
    mixed.find(text)?.let { return it.groupValues[1] }
    return digits.findAll(text)
      .filterNot { ending.containsMatchIn(text.substring(maxOf(0, it.range.first - 40), it.range.first)) }
      .map { match ->
        val distance = words.minOf {
          if (it.first < match.range.first) match.range.first - it.last
          // "482913 is your code" is one phrase. "Lunch at 1230, bring the code" isn't.
          else if (text.substring(match.range.last + 1, it.first).any { c -> c in ",.;!?\n" }) REACH + 1
          else it.first - match.range.last
        }
        // A year is usually a date, unless it is right beside the word.
        match.groupValues[1] to if (year.matches(match.groupValues[1]) && distance > 12) REACH + 1 else distance
      }
      .filter { it.second <= REACH }
      .minByOrNull { it.second }?.first?.filter(Char::isDigit)
  }
}
