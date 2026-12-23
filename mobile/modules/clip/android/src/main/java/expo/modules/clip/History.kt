package expo.modules.clip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

/** A saved clip. The content is in a file named after [id]. [from] is null if it was copied on this phone. */
data class Entry(
  val id: String, val kind: String, val mime: String, val from: String?, val time: Long,
  val preview: String, val size: Long, val hash: String,
)

private const val MAX_AGE = 7 * 24 * 60 * 60_000L
private const val MAX_ITEMS = 100
private const val MAX_BYTES = 200L * 1024 * 1024

/** Returns what to keep, newest first: one of each content, within the limits above. */
fun trim(entries: List<Entry>, now: Long): List<Entry> {
  var bytes = 0L
  return entries.sortedByDescending { it.time }.distinctBy { it.hash }.filter { now - it.time < MAX_AGE }.take(MAX_ITEMS)
    .takeWhile { bytes += it.size; bytes <= MAX_BYTES }
}

/**
 * Saves synced clips on this phone, encrypted. Files are only touched on [worker], and results are
 * delivered on the main thread.
 */
class History(private val context: Context, private val onChange: () -> Unit) {
  private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)
  private val folder = File(context.filesDir, "history")
  private val index = AtomicFile(File(folder, "index"))
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private var entries = listOf<Entry>()

  private val on get() = prefs.getBoolean("on", true)
  @Volatile private var count = 0
  /** Goes up on every change, so the app knows when to load the list again. */
  @Volatile private var version = 0

  init {
    work {
      try {
        if (index.baseFile.exists()) entries = decode(String(decrypt(index.readFully())))
      } catch (e: Exception) {
        // The key is gone, so nothing here can be read again.
        Log.w(TAG, "Could not open the history", e)
        wipe()
      }
      keep(entries)
    }
  }

  fun state(): JSONObject = JSONObject().put("on", on).put("count", count).put("version", version)

  /** Turning it off also deletes what was saved. */
  fun setOn(value: Boolean) {
    prefs.edit().putBoolean("on", value).apply()
    if (value) onChange() else clear()
  }

  fun add(clip: Clip, kind: String) {
    if (!on) return
    work {
      // It may have been turned off since.
      if (!on) return@work
      val id = java.util.UUID.randomUUID().toString()
      val preview = if (clip.isImage) "" else String(clip.data).trim().take(300)
      val hash = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(clip.data), Base64.NO_WRAP)
      folder.mkdirs()
      File(folder, id).writeBytes(encrypt(clip.data))
      if (clip.isImage) thumbnail(clip.data)?.let { File(folder, "$id.small").writeBytes(encrypt(it)) }
      // A phone clock behind the Mac's could put a clip slightly in the future.
      val time = clip.copied.coerceAtMost(System.currentTimeMillis())
      keep(entries + Entry(id, kind, clip.mime, clip.from, time, preview, clip.data.size.toLong(), hash))
    }
  }

  fun list(done: (String) -> Unit) = work {
    if (trim(entries, System.currentTimeMillis()).size != entries.size) keep(entries)
    val list = JSONArray()
    entries.forEach {
      list.put(JSONObject().put("id", it.id).put("kind", it.kind).put("from", it.from).put("time", it.time).put("preview", it.preview))
    }
    main.post { done(list.toString()) }
  }

  /** Gives a small version of an image as a data address, or null. */
  fun small(id: String, done: (String?) -> Unit) = work {
    val data = try { read("$id.small") } catch (e: Exception) { null }
    main.post { done(data?.let { "data:image/jpeg;base64," + Base64.encodeToString(it, Base64.NO_WRAP) }) }
  }

  /** Gives the content as a new clip that remembers where it came from, or null if it is gone. */
  fun open(id: String, done: (Clip?, String) -> Unit) = work {
    val entry = entries.find { it.id == id }
    val clip = try {
      entry?.let { Clip(java.util.UUID.randomUUID().toString(), it.mime, read(id), System.currentTimeMillis(), it.from) }
    } catch (e: Exception) { null }
    main.post { done(clip, entry?.kind ?: "Text") }
  }

  fun delete(id: String) = work { keep(entries.filter { it.id != id }) }

  fun clear() = work {
    wipe()
    keep(emptyList())
  }

  private fun work(run: () -> Unit) = worker.execute {
    try { run() } catch (e: Exception) { Log.w(TAG, "History failed", e) }
  }

  /** Saves the list and deletes the files that are no longer in it. */
  private fun keep(list: List<Entry>) {
    entries = trim(list, System.currentTimeMillis())
    if (entries.isNotEmpty() || folder.exists()) {
      folder.mkdirs()
      val out = index.startWrite()
      try {
        out.write(encrypt(encode(entries).toByteArray()))
        index.finishWrite(out)
      } catch (e: Exception) {
        index.failWrite(out)
        throw e
      }
      val names = entries.mapTo(HashSet()) { it.id }
      folder.listFiles().orEmpty().forEach { if (it.name != "index" && it.name.removeSuffix(".small") !in names) it.delete() }
    }
    count = entries.size
    version++
    main.post(onChange)
  }

  private fun wipe() {
    folder.deleteRecursively()
    entries = emptyList()
  }

  private fun read(name: String) = decrypt(File(folder, name).readBytes())

  private fun encode(list: List<Entry>) = JSONArray().apply {
    list.forEach {
      put(JSONObject().put("id", it.id).put("kind", it.kind).put("mime", it.mime).put("from", it.from).put("time", it.time)
        .put("preview", it.preview).put("size", it.size).put("hash", it.hash))
    }
  }.toString()

  private fun decode(json: String) = JSONArray(json).let { list ->
    List(list.length()) { i ->
      list.getJSONObject(i).run {
        Entry(getString("id"), getString("kind"), getString("mime"), optString("from").ifEmpty { null }, getLong("time"),
          getString("preview"), getLong("size"), getString("hash"))
      }
    }
  }

  private fun thumbnail(data: ByteArray): ByteArray? = try {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val scale = 320f / max(info.size.width, info.size.height)
      if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
    }
    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
  } catch (e: Exception) { null }

  // Encryption. Android's key store holds a key that never leaves it. That is slow for large images, so
  // it only protects the key that encrypts the files.

  private val key: SecretKey by lazy {
    val saved = prefs.getString("key", null)
    if (saved != null) SecretKeySpec(decrypt(Base64.decode(saved, Base64.NO_WRAP), master()), "AES")
    else KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
      prefs.edit().putString("key", Base64.encodeToString(encrypt(it.encoded, master()), Base64.NO_WRAP)).commit()
    }
  }

  private fun master(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    return store.getKey("history", null) as SecretKey? ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
      init(KeyGenParameterSpec.Builder("history", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).build())
    }.generateKey()
  }

  /** The result starts with the 12-byte nonce. */
  private fun encrypt(data: ByteArray, with: SecretKey = key): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, with) }
    return cipher.iv + cipher.doFinal(data)
  }

  private fun decrypt(data: ByteArray, with: SecretKey = key): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, with, GCMParameterSpec(128, data, 0, 12)) }
    return cipher.doFinal(data, 12, data.size - 12)
  }
}
