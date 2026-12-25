package expo.modules.clip

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent

/**
 * Notices copies made in other apps.
 *
 * Android hides the clipboard from background apps and doesn't tell them when it changes. This looks
 * for signs of a copy, then shows an invisible window for a moment because the app with focus may
 * read the clipboard. A window, unlike an activity, doesn't pause the app below or end its
 * fullscreen video.
 */
class CopyService : AccessibilityService() {
  private val main = Handler(Looper.getMainLooper())
  private val windows by lazy { getSystemService(WindowManager::class.java) }
  private var probe: View? = null
  private val words by lazy {
    // Android's own translation of Copy and Cut, plus English for apps that aren't translated.
    listOf(getString(android.R.string.copy), getString(android.R.string.cut), "copy", "copied", "cut").map(::word)
  }
  private val copied = word("copied")

  override fun onServiceConnected() {
    running = true
    Sync.start(this)
    Sync.onChange?.invoke()
    // Catches a copy made while the service was off or restarting.
    main.postDelayed(::look, READ, 500)
  }

  override fun onUnbind(intent: Intent?): Boolean {
    running = false
    hide()
    Sync.onChange?.invoke()
    return super.onUnbind(intent)
  }

  override fun onInterrupt() {}

  override fun onAccessibilityEvent(event: AccessibilityEvent) {
    if (event.packageName == packageName || !isCopy(event)) return
    // Give the app a moment to finish copying, and look again in case it was slow.
    main.removeCallbacksAndMessages(READ)
    for (delay in longArrayOf(80, 900)) main.postDelayed(::look, READ, delay)
  }

  private fun isCopy(event: AccessibilityEvent): Boolean {
    // Android 13 and newer show a preview of every copy, whichever app made it.
    if (event.packageName == SYSTEM && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
      event.source?.findAccessibilityNodeInfosByViewId("$SYSTEM:id/clipboard_ui")?.isNotEmpty() == true) return true
    // Some phones replace that preview with a message, and older ones show nothing. Look for the button too.
    val text = (event.text + event.contentDescription).filterNotNull().joinToString(" ")
    if (text.length > 200) return false
    // The toolbar over selected text is a window that offers Copy. Taking focus then would hide it, and it
    // would come back and start this again. So a new window only counts if it says something was copied.
    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return copied.containsMatchIn(text)
    return words.any { it.containsMatchIn(text) }
  }

  private fun word(text: String) = Regex("(?<!\\p{L})${Regex.escape(text)}(?!\\p{L})", RegexOption.IGNORE_CASE)

  private fun look() {
    if (probe != null) return
    val view = object : View(this) {
      override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!focused || probe !== this) return
        Sync.read()
        // Android is still using the window during this callback.
        main.post { if (probe === this) hide() }
      }
    }
    // FLAG_ALT_FOCUSABLE_IM leaves an open keyboard alone.
    val flags = LayoutParams.FLAG_ALT_FOCUSABLE_IM or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL
    val params = LayoutParams(1, 1, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT)
    params.softInputMode = LayoutParams.SOFT_INPUT_STATE_UNCHANGED
    try {
      windows.addView(view, params)
      probe = view
      main.postDelayed({ if (probe === view) hide() }, 700)
    } catch (e: RuntimeException) { Log.w(TAG, "Could not check the clipboard", e) }
  }

  private fun hide() {
    val view = probe ?: return
    probe = null
    windows.removeViewImmediate(view)
  }

  companion object {
    private val READ = Any()
    private const val SYSTEM = "com.android.systemui"
    var running = false
      private set
  }
}
