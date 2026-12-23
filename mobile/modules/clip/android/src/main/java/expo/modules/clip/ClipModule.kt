package expo.modules.clip

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class ClipModule : Module() {
  private val main = Handler(Looper.getMainLooper())

  override fun definition() = ModuleDefinition {
    Name("Clip")
    Events("change")

    OnCreate {
      main.post {
        Sync.onChange = { sendEvent("change", mapOf("state" to Sync.state())) }
        Sync.start(requireNotNull(appContext.reactContext))
        Sync.onChange?.invoke()
      }
    }
    OnDestroy { main.post { Sync.onChange = null } }

    AsyncFunction("state") { Sync.state() }.runOnQueue(Queues.MAIN)
    /** The app's window has focus, so this also works without the accessibility service. */
    AsyncFunction("read") { Sync.read() }.runOnQueue(Queues.MAIN)
    AsyncFunction("retry") { Sync.reconnect() }.runOnQueue(Queues.MAIN)
    AsyncFunction("hostOf") { link: String -> Sync.hostOf(link) }.runOnQueue(Queues.MAIN)
    AsyncFunction("pair") { link: String -> Sync.pair(link) }.runOnQueue(Queues.MAIN)
    AsyncFunction("unpair") { Sync.unpair() }.runOnQueue(Queues.MAIN)
    AsyncFunction("toggle") { id: String, enabled: Boolean -> Sync.toggle(id, enabled) }.runOnQueue(Queues.MAIN)
    /** Google Play services shows the camera, so the app doesn't need camera permission. */
    AsyncFunction("scan") { promise: Promise ->
      val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
      GmsBarcodeScanning.getClient(requireNotNull(appContext.currentActivity), options).startScan()
        .addOnSuccessListener { promise.resolve(it.rawValue) }
        .addOnCanceledListener { promise.resolve(null) }
        .addOnFailureListener { promise.reject("ERR_SCAN", it.message, it) }
      Unit
    }.runOnQueue(Queues.MAIN)
    AsyncFunction("openAccessibility") {
      val service = ComponentName(requireNotNull(appContext.reactContext), CopyService::class.java).flattenToString()
      // Highlights MyClip in the list on phones that support it.
      val extras = Bundle().apply { putString(":settings:fragment_args_key", service) }
      requireNotNull(appContext.currentActivity).startActivity(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", service)
          .putExtra(":settings:show_fragment_args", extras))
    }.runOnQueue(Queues.MAIN)
  }
}
