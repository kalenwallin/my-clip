package expo.modules.clip

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore.Images.Media
import android.util.Log
import org.json.JSONObject

/**
 * Notices new screenshots by watching Android's photo library. Call from the main thread.
 *
 * [onFound] gets each one once, as its address and type.
 */
class Screenshots(private val context: Context, private val onFound: (Uri, String) -> Unit) {
  private val main = Handler(Looper.getMainLooper())
  private val started = System.currentTimeMillis() / 1000
  /** Screenshots already handled, with their size. A scrolling screenshot can replace the first one. */
  private val seen = HashSet<Pair<Long, Long>>()
  private val look = Runnable { look() }

  fun start() {
    context.contentResolver.registerContentObserver(Media.EXTERNAL_CONTENT_URI, true, object : ContentObserver(main) {
      // Saving one file reports several changes.
      override fun onChange(self: Boolean) {
        main.removeCallbacks(look)
        main.postDelayed(look, 150)
      }
    })
  }

  private fun look() {
    if (!isAllowed(context)) return
    // Still remembers what was taken while off, so turning it on doesn't send it.
    val on = isOn(context)
    // Skips old screenshots that were moved, restored or edited.
    val since = maxOf(started, System.currentTimeMillis() / 1000 - 60)
    try {
      context.contentResolver.query(
        Media.EXTERNAL_CONTENT_URI, arrayOf(Media._ID, Media.SIZE, Media.MIME_TYPE),
        "${Media.RELATIVE_PATH} LIKE '%Screenshots/%' AND ${Media.IS_PENDING} = 0 AND ${Media.SIZE} > 0 AND ${Media.DATE_ADDED} >= ?",
        arrayOf(since.toString()), "${Media._ID} DESC",
      )?.use {
        var newest = true
        while (it.moveToNext()) {
          val id = it.getLong(0)
          // Only the newest clip is kept, so an older one is not worth sending.
          if (seen.add(id to it.getLong(1)) && newest && on) {
            onFound(ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, id), it.getString(2) ?: "image/*")
          }
          newest = false
        }
      }
    } catch (e: RuntimeException) { Log.w(TAG, "Could not look for screenshots", e) }
  }

  companion object {
    private val PERMISSION =
      if (Build.VERSION.SDK_INT < 33) Manifest.permission.READ_EXTERNAL_STORAGE else Manifest.permission.READ_MEDIA_IMAGES

    private fun prefs(context: Context) = context.getSharedPreferences("screenshots", Context.MODE_PRIVATE)
    private fun isOn(context: Context) = prefs(context).getBoolean("on", true)
    fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()
    /** False when the user only shared some photos, because new screenshots are not among them. */
    private fun isAllowed(context: Context) = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun state(context: Context): JSONObject = JSONObject().put("on", isOn(context)).put("photos", isAllowed(context))
  }
}
