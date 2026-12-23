package expo.modules.clip

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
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
        Sync.setVisible(true)
        Sync.onChange?.invoke()
      }
    }
    OnDestroy { main.post { Sync.onChange = null; Sync.setVisible(false) } }
    OnActivityEntersForeground { main.post { Sync.setVisible(true) } }
    OnActivityEntersBackground { main.post { Sync.setVisible(false) } }

    AsyncFunction("state") { Sync.state() }.runOnQueue(Queues.MAIN)
    /** The app's window has focus, so this also works without the accessibility service. */
    AsyncFunction("read") {
      Sync.read()
      // A permission may have changed while the app was in the background.
      Sync.onChange?.invoke()
    }.runOnQueue(Queues.MAIN)
    AsyncFunction("retry") { Sync.reconnect() }.runOnQueue(Queues.MAIN)
    AsyncFunction("hostOf") { link: String -> Sync.hostOf(link) }.runOnQueue(Queues.MAIN)
    AsyncFunction("pair") { link: String -> Sync.pair(link) }.runOnQueue(Queues.MAIN)
    AsyncFunction("accept") { number: String -> Sync.accept(number) }.runOnQueue(Queues.MAIN)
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
    AsyncFunction("setCodes") { on: Boolean ->
      Codes.setOn(requireNotNull(appContext.reactContext), on)
      Sync.onChange?.invoke()
    }.runOnQueue(Queues.MAIN)
    AsyncFunction("setScreenshots") { on: Boolean ->
      Screenshots.setOn(requireNotNull(appContext.reactContext), on)
      Sync.onChange?.invoke()
    }.runOnQueue(Queues.MAIN)
    AsyncFunction("history") { promise: Promise -> Sync.history.list { promise.resolve(it) } }.runOnQueue(Queues.MAIN)
    AsyncFunction("small") { id: String, promise: Promise -> Sync.history.small(id) { promise.resolve(it) } }.runOnQueue(Queues.MAIN)
    AsyncFunction("again") { id: String, promise: Promise -> Sync.again(id) { promise.resolve(it) } }.runOnQueue(Queues.MAIN)
    AsyncFunction("forget") { id: String -> Sync.history.delete(id) }.runOnQueue(Queues.MAIN)
    AsyncFunction("clearHistory") { Sync.history.clear() }.runOnQueue(Queues.MAIN)
    AsyncFunction("setHistory") { on: Boolean -> Sync.history.setOn(on) }.runOnQueue(Queues.MAIN)
    AsyncFunction("openNotificationAccess") {
      val context = requireNotNull(appContext.reactContext)
      val intent = if (Build.VERSION.SDK_INT < 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
      else Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, CodeListener::class.java).flattenToString())
      requireNotNull(appContext.currentActivity).startActivity(intent)
    }.runOnQueue(Queues.MAIN)
    AsyncFunction("allowBackground") {
      val activity = requireNotNull(appContext.currentActivity)
      @SuppressLint("BatteryLife") // Codes have to reach the Mac while the phone is locked.
      val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}"))
      activity.startActivity(intent)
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
