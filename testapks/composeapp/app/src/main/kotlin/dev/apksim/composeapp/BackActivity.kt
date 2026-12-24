package dev.apksim.composeapp

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

/**
 * What Back does, on the screen and in [heard]: a callback of the platform's own where the app has them on
 * (android:enableOnBackInvokedCallback, on by itself for one that targets Android 16), or else onBackPressed.
 */
open class BackActivity : Activity() {
  val heard = mutableListOf<String>()
  private lateinit var label: TextView

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    label = TextView(this)
    setContentView(label)
    if (Build.VERSION.SDK_INT >= 33) {
      onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { hear("callback") }
    }
  }

  @Deprecated("what a device calls without the callbacks")
  override fun onBackPressed() = hear("onBackPressed")

  private fun hear(what: String) {
    heard += what
    label.text = "back: $heard"
  }
}

/** Says no to the callbacks in the manifest. */
class OldBackActivity : BackActivity()
