package expo.modules.clip

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.json.JSONObject

/** A Mac that is asking to pair. Its screen shows the same [number]. */
class Offer(val name: String, val link: String, val number: String)

/** Waits for a Mac to offer pairing. Runs only while the app is open and unpaired. Call from the main thread. */
class Offers(private val allowed: (Inet4Address) -> Boolean, private val onChange: () -> Unit) {
  private val main = Handler(Looper.getMainLooper())
  private var server: ServerSocket? = null
  var current: Offer? = null
    private set
  val listening get() = server != null

  fun start(address: InetAddress) {
    if (server?.inetAddress == address) return
    stop()
    val server = ServerSocket()
    try {
      server.reuseAddress = true
      server.bind(InetSocketAddress(address, PORT))
    } catch (e: IOException) {
      Log.w(TAG, "Could not wait for a Mac", e)
      return server.close()
    }
    this.server = server
    thread(name = "offers", isDaemon = true) {
      while (!server.isClosed) try {
        server.accept().use { socket ->
          val from = socket.inetAddress as? Inet4Address
          if (from == null || !allowed(from)) return@use
          socket.soTimeout = 2000
          val bytes = ByteArray(1024)
          var size = 0
          while (size < bytes.size && (size == 0 || bytes[size - 1] != '\n'.code.toByte())) {
            val n = socket.getInputStream().read(bytes, size, bytes.size - size)
            if (n < 0) break
            size += n
          }
          val offer = parse(String(bytes, 0, size), from) ?: return@use
          main.post { if (this.server === server) show(offer) }
        }
      } catch (e: Exception) { if (!server.isClosed) Log.i(TAG, "Ignored an offer: $e") }
    }
  }

  fun stop() {
    server?.close()
    server = null
    main.removeCallbacksAndMessages(null)
    current = null
  }

  private fun parse(line: String, from: Inet4Address): Offer? {
    val json = JSONObject(line)
    val number = json.getString("number")
    val code = json.getString("code")
    if (json.getString("type") != "offer" || !number.matches(Regex("\\d{4}")) || !code.matches(Regex("[\\w-]+"))) return null
    // Pairs with the device that sent this, whatever it says. An emulator sees its host as itself.
    val host = if (from.isLoopbackAddress) "10.0.2.2" else from.hostAddress
    return Offer(json.getString("name").take(60), "myclip://pair?host=$host&port=${json.getInt("port")}&code=$code", number)
  }

  /** The Mac repeats its offer every 2 seconds. Without a new one, it was cancelled. */
  private fun show(offer: Offer) {
    main.removeCallbacksAndMessages(null)
    main.postDelayed({ current = null; onChange() }, 7000)
    if (current?.link == offer.link && current?.number == offer.number) return
    current = offer
    onChange()
  }

  private companion object { const val PORT = 3030 }
}
