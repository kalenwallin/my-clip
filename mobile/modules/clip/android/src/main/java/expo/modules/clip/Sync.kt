package expo.modules.clip

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import java.net.Inet4Address
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps one connection to the Mac and holds everything the app shows.
 *
 * It runs for as long as the process does. Android keeps the process while the accessibility service
 * is on, so no foreground service or permanent notification is needed. Everything here runs on the
 * main thread.
 */
@SuppressLint("StaticFieldLeak") // Holds the application context.
object Sync {
  /** Called when anything in [state] changes. */
  var onChange: (() -> Unit)? = null

  private lateinit var context: Context
  private lateinit var clips: Clips
  lateinit var history: History
    private set
  private val prefs by lazy { context.getSharedPreferences("sync", Context.MODE_PRIVATE) }
  private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
  private val main = Handler(Looper.getMainLooper())
  private val client = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.SECONDS)
    .pingInterval(60, TimeUnit.SECONDS)
    .build()

  private var started = false
  private var tailnet: Network? = null
  /** This phone's Tailscale address. */
  private var address: Inet4Address? = null
  private val offers = Offers({ isTailscale(it) || emulator }, ::changed)
  /** Whether the app is on screen. */
  private var visible = false
  private var socket: WebSocket? = null
  private var connected = false
  private var failures = 0
  /** A copy the Mac has not confirmed yet. Only the newest matters. */
  private var outbox: Clip? = null
  private var last: JSONObject? = null

  private val id get() = prefs.getString("id", null) ?: UUID.randomUUID().toString().also { save("id", it) }
  private val host get() = prefs.getString("host", null)
  private val enabled get() = prefs.getBoolean("enabled", true)
  private val name get() = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL
  private fun save(key: String, value: String?) = prefs.edit().putString(key, value).apply()
  private fun changed() { onChange?.invoke() }

  fun start(from: Context) {
    if (started) return
    started = true
    context = from.applicationContext
    clips = Clips(context) { copied(it) }
    history = History(context, ::changed)
    val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN)
      .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
    connectivity.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
      override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
        val found = link.linkAddresses.firstNotNullOfOrNull { (it.address as? Inet4Address)?.takeIf(::isTailscale) }
        val ours = found != null
        if (ours) { address = found; listen() }
        if (ours && network != tailnet) { tailnet = network; reconnect() }
        else if (!ours && network == tailnet) onLost(network)
      }
      override fun onLost(network: Network) {
        if (network != tailnet) return
        tailnet = null
        address = null
        listen()
        disconnect()
      }
    }, main)
    // Waits for the screen instead of retrying in a pocket. The clipboard is only needed when it is on.
    context.registerReceiver(object : BroadcastReceiver() {
      override fun onReceive(c: Context, intent: Intent) { if (!connected) reconnect() }
    }, IntentFilter(Intent.ACTION_SCREEN_ON))
    Screenshots(context) { uri, type ->
      if (enabled && host != null) clips.open(uri, type) { copied(it, "Screenshot") }
    }.start()
    reconnect()
  }

  // Pairing

  fun setVisible(on: Boolean) {
    visible = on
    listen()
  }

  /** Lets a Mac offer to pair, but only while someone is there to see it. */
  private fun listen() {
    val address = if (emulator) java.net.InetAddress.getByName("127.0.0.1") else address
    if (visible && host == null && address != null) offers.start(address) else offers.stop()
    changed()
  }

  /** Pairs with the Mac on screen. The number guards against an offer that changed during the tap. */
  fun accept(number: String) { offers.current?.takeIf { it.number == number }?.let { pair(it.link) } }

  /** Reads a pairing link. Returns the address to confirm, or null if it isn't one from MyClip on a tailnet. */
  fun hostOf(link: String): String? {
    val uri = Uri.parse(link.trim())
    if (uri.scheme != "myclip" || uri.host != "pair") return null
    if (uri.getQueryParameter("code").isNullOrEmpty() || uri.getQueryParameter("port")?.toIntOrNull() == null) return null
    val host = uri.getQueryParameter("host") ?: return null
    if (!host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))) return null
    val address = java.net.InetAddress.getByName(host) as? Inet4Address
    return host.takeIf { isTailscale(address) || emulator }
  }

  fun pair(link: String) {
    val host = hostOf(link) ?: return
    val uri = Uri.parse(link.trim())
    unpair()
    prefs.edit().putString("host", host).putInt("port", uri.getQueryParameter("port")!!.toInt())
      .putString("code", uri.getQueryParameter("code")).apply()
    reconnect()
    listen()
  }

  fun unpair() {
    disconnect()
    outbox = null
    last = null
    prefs.edit().remove("host").remove("port").remove("code").remove("token").remove("devices")
      .remove("clip").remove("copied").remove("toggled").putBoolean("enabled", true).apply()
    listen()
  }

  // Devices

  fun toggle(device: String, on: Boolean) {
    if (device == id) {
      // Works offline. The Mac hears about it on the next connection.
      prefs.edit().putBoolean("enabled", on).putBoolean("toggled", !connected).apply()
      if (!on) outbox = null
    }
    val list = devices()
    for (i in 0 until list.length()) list.getJSONObject(i).let { if (it.getString("id") == device) it.put("enabled", on) }
    save("devices", list.toString())
    if (connected) send(JSONObject().put("type", "toggle").put("id", device).put("enabled", on))
    changed()
  }

  private fun devices() = JSONArray(prefs.getString("devices", null) ?: "[]")

  /** Everything the app shows, as JSON. */
  fun state(): String {
    val status = when {
      host == null -> "unpaired"
      tailnet == null && !emulator -> "tailscale"
      connected -> "connected"
      else -> "connecting"
    }
    return JSONObject().put("status", status).put("id", id).put("devices", devices()).put("last", last)
      .put("service", CopyService.running).put("codes", Codes.state(context))
      .put("screenshots", Screenshots.state(context)).put("history", history.state())
      .put("listening", offers.listening)
      .put("offer", offers.current?.let { JSONObject().put("name", it.name).put("number", it.number) }).toString()
  }

  // Clips

  /** Reads the clipboard. One of the app's windows must have focus. */
  fun read() { if (started) clips.read(enabled && host != null) }

  /** Copies a one-time code here and sends it. */
  fun code(code: String) = copied(clips.copy(code))

  /** Copies something from the history here and sends it. */
  fun again(id: String, done: (Boolean) -> Unit) = history.open(id) { clip, kind ->
    if (clip != null) {
      clips.write(clip, always = true)
      copied(clip, kind)
    }
    done(clip != null)
  }

  private fun copied(clip: Clip, kind: String = kind(clip)) {
    if (!enabled || host == null) return
    prefs.edit().putLong("copied", clip.copied).remove("clip").apply()
    outbox = clip
    // A one-time code is useless in a few minutes, and better not saved.
    if (!clip.isCode) history.add(clip, kind)
    note(kind, null)
    if (!connected) return reconnect()
    send(clip)
    // While the phone sleeps, a connection can die without either side noticing.
    if (clip.data.size < 65536) main.postDelayed({ if (outbox === clip && connected) reconnect() }, 4000)
  }

  private fun received(clip: Clip) {
    if (!enabled) return
    clips.write(clip)
    prefs.edit().putString("clip", clip.id).remove("copied").apply()
    outbox = null
    if (!clip.isCode) history.add(clip, kind(clip))
    note(kind(clip), clip.from ?: "another device")
  }

  private fun kind(clip: Clip) = if (clip.isCode) "Code" else if (clip.isImage) "Image" else "Text"

  private fun note(kind: String, from: String?) {
    last = JSONObject().put("kind", kind).put("from", from).put("time", System.currentTimeMillis())
    changed()
  }

  // Connection

  private val retry = Runnable { reconnect() }

  private fun disconnect() {
    main.removeCallbacks(retry)
    socket?.cancel()
    socket = null
    connected = false
  }

  fun reconnect() {
    val host = host ?: return
    if (tailnet == null && !emulator) return
    disconnect()
    // Tied to Tailscale's network, so nothing leaves the phone unencrypted if Tailscale stops.
    val tunnel = tailnet?.let { client.newBuilder().socketFactory(it.socketFactory).build() } ?: client
    val request = Request.Builder().url("ws://$host:${prefs.getInt("port", 0)}").build()
    socket = tunnel.newWebSocket(request, object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) = on(webSocket) { hello() }
      override fun onMessage(webSocket: WebSocket, text: String) = on(webSocket) { handle(JSONObject(text)) }
      override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        val clip = try { unpack(bytes) } catch (e: Exception) { return }
        on(webSocket) { received(clip) }
      }
      override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = on(webSocket) { lost() }
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = on(webSocket) {
        Log.i(TAG, "Disconnected: $t")
        lost()
      }
    })
  }

  /** Runs on the main thread, unless a newer connection replaced this one. */
  private fun on(from: WebSocket, run: () -> Unit) { main.post { if (from === socket) run() } }

  private fun lost() {
    disconnect()
    changed()
    if (host == null || !(context.getSystemService(PowerManager::class.java).isInteractive || outbox != null)) return
    main.postDelayed(retry, minOf(60_000L, 1000L shl minOf(failures++, 6)))
  }

  private fun hello() {
    val copied = prefs.getLong("copied", 0)
    val hello = JSONObject().put("type", "hello").put("id", id).put("name", name)
      .put("clip", prefs.getString("clip", null))
    if (copied > 0) hello.put("age", (System.currentTimeMillis() - copied).coerceAtLeast(0).toDouble())
    if (prefs.getBoolean("toggled", false)) hello.put("enabled", enabled)
    val code = prefs.getString("code", null)
    if (code != null) hello.put("code", code) else hello.put("token", prefs.getString("token", null))
    send(hello)
  }

  private fun handle(message: JSONObject) {
    when (message.getString("type")) {
      "welcome" -> {
        val edit = prefs.edit().putBoolean("toggled", false)
        if (message.has("token")) edit.putString("token", message.getString("token")).remove("code")
        edit.apply()
        connected = true
        failures = 0
        outbox?.let { send(it) }
      }
      "devices" -> {
        val list = message.getJSONArray("devices")
        save("devices", list.toString())
        for (i in 0 until list.length()) list.getJSONObject(i).let {
          if (it.getString("id") == id) prefs.edit().putBoolean("enabled", it.getBoolean("enabled")).apply()
        }
        if (!enabled) outbox = null
      }
      "receipt" -> if (message.getString("clip") == outbox?.id) outbox = null
      // Removed on the Mac, or the pairing code expired.
      "denied" -> return unpair()
    }
    changed()
  }

  private fun send(message: JSONObject) { socket?.send(message.toString()) }

  /** A 4-byte length, the header as JSON, then the content. */
  private fun send(clip: Clip) {
    val json = JSONObject().put("clip", clip.id).put("mime", clip.mime)
      .put("age", (System.currentTimeMillis() - clip.copied).coerceAtLeast(0).toDouble())
    if (clip.isCode) json.put("code", true)
    val header = json.toString().toByteArray()
    val data = ByteBuffer.allocate(4 + header.size + clip.data.size).putInt(header.size).put(header).put(clip.data)
    data.flip()
    socket?.send(data.toByteString())
  }

  private fun unpack(bytes: ByteString): Clip {
    val data = bytes.asByteBuffer()
    val header = ByteArray(data.getInt()).also { data.get(it) }
    val content = ByteArray(data.remaining()).also { data.get(it) }
    val json = JSONObject(String(header))
    return Clip(json.getString("clip"), json.getString("mime"), content,
      System.currentTimeMillis() - json.getDouble("age").toLong(), json.optString("from").ifEmpty { null }, json.optBoolean("code"))
  }

  /** Tailscale gives every device an address in 100.64.0.0/10. */
  private fun isTailscale(address: Inet4Address?): Boolean {
    val bytes = address?.address ?: return false
    return bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xC0) == 64
  }

  /** Emulators reach the Mac without Tailscale. */
  private val emulator get() = android.os.Build.HARDWARE == "ranchu"
}
