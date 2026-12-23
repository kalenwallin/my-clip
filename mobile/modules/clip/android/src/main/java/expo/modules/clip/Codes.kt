package expo.modules.clip

import android.Manifest
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/** Copies one-time codes as they arrive. Call from the main thread. */
object Codes {
  /** Codes already copied, and when. */
  private val seen = HashMap<String, Long>()
  private const val REPEAT = 10 * 60_000L

  private fun prefs(context: Context) = context.getSharedPreferences("codes", Context.MODE_PRIVATE)
  fun isOn(context: Context) = prefs(context).getBoolean("on", true)
  fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()

  fun state(context: Context): JSONObject = JSONObject().put("on", isOn(context))
    .put("texts", context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED)
    .put("notifications", Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
      .split(":").contains(ComponentName(context, CodeListener::class.java).flattenToString()))
    .put("battery", context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))

  /**
   * Copies the code in a message, if there is one. A text also shows a notification, and apps update
   * their notifications, so [repeat] says whether to copy a code that was just copied.
   */
  fun check(context: Context, message: String, repeat: Boolean) {
    if (!isOn(context)) return
    val code = CodeFinder.find(message) ?: return
    val now = System.currentTimeMillis()
    seen.values.removeAll { now - it > REPEAT }
    if (seen.put(code, now) != null && !repeat) return
    // Keeps the phone awake long enough to reach the Mac.
    context.getSystemService(PowerManager::class.java)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyClip:code").acquire(20_000)
    Sync.start(context)
    Sync.code(code)
  }
}

/** Texts come straight from Android, which is faster than waiting for the messaging app. */
class TextReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
    // A long text arrives in parts.
    val message = Telephony.Sms.Intents.getMessagesFromIntent(intent).orEmpty().joinToString("") { it?.messageBody.orEmpty() }
    Codes.check(context.applicationContext, message, repeat = true)
  }
}

/** Reads codes from email and chat notifications. */
class CodeListener : NotificationListenerService() {
  private val main = Handler(Looper.getMainLooper())

  override fun onListenerConnected() { main.post { Sync.start(this); Sync.onChange?.invoke() } }
  override fun onListenerDisconnected() { main.post { Sync.onChange?.invoke() } }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    val notification = sbn.notification
    if (sbn.isOngoing || notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
    if (notification.category !in CATEGORIES && sbn.packageName !in APPS) return
    // An old message can be posted again, for example after a restart.
    if (notification.`when` > 0 && System.currentTimeMillis() - notification.`when` > 10 * 60_000) return
    val message = read(notification.extras)
    main.post { Codes.check(applicationContext, message, repeat = false) }
  }

  private fun read(extras: Bundle): String {
    // A chat repeats its earlier messages, so only read the newest one.
    @Suppress("DEPRECATION")
    val chat = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
    if (!chat.isNullOrEmpty()) return (chat.last() as? Bundle)?.getCharSequence("text")?.toString().orEmpty()
    val body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT)
    return listOfNotNull(extras.getCharSequence(Notification.EXTRA_TITLE), extras.getCharSequence(Notification.EXTRA_TEXT), body)
      .distinctBy { it.toString() }.joinToString("\n")
  }

  private companion object {
    val CATEGORIES = setOf(Notification.CATEGORY_EMAIL, Notification.CATEGORY_MESSAGE)
    /** In case one of these leaves out the category. */
    val APPS = setOf("com.google.android.gm", "com.google.android.apps.messaging", "com.samsung.android.messaging",
      "com.samsung.android.email.provider", "com.microsoft.office.outlook", "com.whatsapp")
  }
}
