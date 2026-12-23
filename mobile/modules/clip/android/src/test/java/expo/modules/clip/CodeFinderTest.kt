package expo.modules.clip

import org.junit.Assert.assertEquals
import org.junit.Test

class CodeFinderTest {
  private fun check(vararg cases: Pair<String, String?>) =
    assertEquals(cases.joinToString("\n") { "${it.second} <- ${it.first}" }, cases.joinToString("\n") { "${CodeFinder.find(it.first)} <- ${it.first}" })

  @Test fun findsCodes() = check(
    "Your verification code is 482913" to "482913",
    "482913 is your Amazon OTP. Don't share it with anyone." to "482913",
    "G-482913 is your Google verification code." to "482913",
    "Your Discord code: 482-913" to "482913",
    "Your WhatsApp code: 482 913" to "482913",
    "Use PIN 4829 to sign in" to "4829",
    "<#> 48291376 is your login code. FA+9qCX9VSu" to "48291376",
    "Your code is 482913.\n\n@example.com #482913" to "482913",
    "Sign in to Example\nHere is your sign-in code\n\nEnter this code on the page where you asked to sign in. It expires in 10 minutes.\n\n482913" to "482913",
    "Chase: Your one-time code is 48291376. We'll NEVER call you for it. Call 1-800-935-9935 if you didn't ask." to "48291376",
    "Your code is 4829. It expires at 10:45 on 12/23/2026." to "4829",
    "Card ending in 9911: use code 482913 to approve $1250.00 at Store" to "482913",
    "Steam Guard code: R7K2P" to "R7K2P",
    "Your code is 2026" to "2026",
    "Tu código de verificación es 482913" to "482913",
    "Votre code de vérification est 482913" to "482913",
    "Ihr Bestätigungscode lautet 482913" to "482913",
    "【Example】验证码 482913，5分钟内有效" to "482913",
  )

  @Test fun ignoresOtherNumbers() = check(
    "Lunch at 1230?" to null,
    "Happy shopping! Spend 5000 points today" to null,
    "Use promo code SAVE2026 for 20% off orders over 1000" to null,
    "The area code is 4021" to null,
    "Getting error code 5000 again" to null,
    "Verify your order total of \$1250.00" to null,
    "Enter your code at https://example.com/482913" to null,
    "Never share your code. Questions? Call 402-555-0123 or (402) 555-0123 or 4025550123" to null,
    "Can you review my code before the 2026 launch?" to null,
    "Your card ending in 4829 was used. Verify it was you." to null,
    "Order 48291376 has shipped, use the code on the box" to null,
    "Lunch at 1230 tomorrow, code review after" to null,
    "Meet at 1230. I'll text you the door code" to null,
    "" to null,
  )
}
