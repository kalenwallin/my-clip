package expo.modules.clip

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

/** The largest clip either device sends. OkHttp cannot queue more than 16 MB. */
const val CLIP_LIMIT = 15 * 1024 * 1024
const val TAG = "MyClip"

/** A clip and the wall-clock time it was copied, in milliseconds. */
class Clip(val id: String, val mime: String, val data: ByteArray, val copied: Long, val from: String? = null,
  /** A one-time code found in a message. */
  val isCode: Boolean = false) {
  val isImage get() = mime.startsWith("image/")
}

/** Its own class so it cannot clash with another library's FileProvider. */
class ClipFiles : FileProvider()

/** Reads and writes the phone's clipboard. Call from the main thread. */
class Clips(private val context: Context, private val onCopy: (Clip) -> Unit) {
  private val board = context.getSystemService(ClipboardManager::class.java)
  private val prefs = context.getSharedPreferences("clip", Context.MODE_PRIVATE)
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private var current: ByteArray? = null

  /** Android's timestamp of the last clip seen here. Android sets a new one on every copy. */
  private var seen
    get() = prefs.getLong("seen", 0)
    set(value) = prefs.edit().putLong("seen", value).apply()

  /** Handles a new clip. Android only allows this while one of the app's windows has focus. */
  fun read(enabled: Boolean) {
    val clip = try { board.primaryClip } catch (e: RuntimeException) {
      Log.w(TAG, "Clipboard unavailable", e)
      null
    } ?: return
    val copied = clip.description.timestamp
    if (copied == seen) return
    seen = copied
    if (clip.description.label == LABEL) return
    current = null
    if (!enabled || clip.itemCount == 0) return
    // Password managers set this. Older ones use the unofficial name.
    val extras = clip.description.extras
    if (extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true ||
      extras?.getBoolean("com.google.android.apps.inputmethod.latin.IS_SENSITIVE") == true) return

    val item = clip.getItemAt(0)
    val uri = item.uri
    val type = uri?.let { context.contentResolver.getType(it) }?.takeIf { it.startsWith("image/") }
      ?: clip.description.takeIf { uri != null && it.hasMimeType("image/*") }?.getMimeType(0)
    if (uri != null && type != null) {
      worker.execute {
        try {
          val (mime, data) = encode(uri, type)
          main.post {
            if (seen == copied) current = data
            onCopy(Clip(newId(), mime, data, copied))
          }
        } catch (e: Exception) { Log.w(TAG, "Could not read the copied image", e) }
      }
      return
    }
    val text = (item.text ?: item.htmlText?.let { item.coerceToText(context) })?.toString() ?: return
    val data = text.toByteArray()
    if (data.isEmpty() || data.size > CLIP_LIMIT) return
    current = data
    onCopy(Clip(newId(), "text/plain", data, copied))
  }

  /** Puts a clip on the clipboard. This is allowed in the background. */
  fun write(clip: Clip, always: Boolean = false) {
    // Another clipboard app may already have delivered the same thing.
    if (!always && current?.contentEquals(clip.data) == true) return
    if (clip.isImage) {
      worker.execute {
        try {
          val folder = File(context.cacheDir, "clips").apply { mkdirs() }
          val old = folder.listFiles().orEmpty()
          val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(clip.mime) ?: "png"
          val file = File(folder, "${newId()}.$extension").apply { writeBytes(clip.data) }
          val uri = FileProvider.getUriForFile(context, "${context.packageName}.clips", file)
          main.post { set(ClipData(LABEL, arrayOf(clip.mime), ClipData.Item(uri)), clip) }
          // Keep the previous image in case an app is still pasting it.
          old.sortedByDescending { it.lastModified() }.drop(1).forEach { it.delete() }
        } catch (e: Exception) { Log.w(TAG, "Could not save the image", e) }
      }
    } else set(ClipData.newPlainText(LABEL, String(clip.data)), clip)
  }

  /** Copies a one-time code, and returns it as a clip to send. */
  fun copy(code: String): Clip {
    val clip = Clip(newId(), "text/plain", code.toByteArray(), System.currentTimeMillis(), isCode = true)
    set(ClipData.newPlainText(LABEL, code), clip)
    return clip
  }

  /** Reads an image to send without putting it on this phone's clipboard. */
  fun open(uri: Uri, type: String, onRead: (Clip) -> Unit) = worker.execute {
    val copied = System.currentTimeMillis()
    try {
      val (mime, data) = encode(uri, type)
      main.post { onRead(Clip(newId(), mime, data, copied)) }
    } catch (e: Exception) { Log.w(TAG, "Could not read the screenshot", e) }
  }

  private fun set(data: ClipData, clip: Clip) {
    try {
      board.setPrimaryClip(data)
      current = clip.data
    } catch (e: RuntimeException) { Log.w(TAG, "Could not set the clipboard", e) }
  }

  /** Returns the image as it is when both platforms can paste it, or converts it to JPEG. */
  private fun encode(uri: Uri, type: String): Pair<String, ByteArray> {
    if (type in PORTABLE) {
      val data = context.contentResolver.openInputStream(uri)!!.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(65536)
        while (out.size() <= CLIP_LIMIT) {
          val n = input.read(buffer)
          if (n < 0) break
          out.write(buffer, 0, n)
        }
        out.toByteArray()
      }
      if (data.size <= CLIP_LIMIT) return type to data
    }
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val longest = max(info.size.width, info.size.height)
      if (longest > 6000) {
        val scale = 6000f / longest
        decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
      }
    }
    val data = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    check(data.size <= CLIP_LIMIT) { "Image is too large" }
    return "image/jpeg" to data
  }

  private fun newId() = java.util.UUID.randomUUID().toString()

  private companion object {
    /** Marks clips written by this app so they are never sent back. */
    const val LABEL = "MyClip"
    val PORTABLE = setOf("image/png", "image/jpeg", "image/gif", "image/webp")
  }
}
