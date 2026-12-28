package dev.apksim.composeapp

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** apksim://shortcuts: publishes a shortcut, pins it, and says which one opened the screen (the manifest's too: xml/shortcuts). */
class ShortcutsActivity : Activity() {
  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    val manager = getSystemService(ShortcutManager::class.java)
    fun lisbon() = ShortcutInfo.Builder(this, "lisbon").setShortLabel("Lisbon")
      .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse("lisbon"), this, ShortcutsActivity::class.java)).build()
    setContentView(LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      fitsSystemWindows = true
      addView(TextView(context).apply { text = "Opened by ${intent.data}" })
      addView(Button(context).apply {
        text = "Publish"
        isAllCaps = false
        setOnClickListener { manager.dynamicShortcuts = listOf(lisbon()) }
      })
      addView(Button(context).apply {
        text = "Pin"
        isAllCaps = false
        setOnClickListener { manager.requestPinShortcut(ShortcutInfo.Builder(context, "lisbon").build(), null) }
      })
    })
  }
}
