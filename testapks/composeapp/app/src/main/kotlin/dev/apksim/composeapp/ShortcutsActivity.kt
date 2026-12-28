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

/** apksim://shortcuts: publishes a shortcut, pins it, and says which one opened the screen (the manifest's too: xml/shortcuts). Or starts two in one go. */
class ShortcutsActivity : Activity() {
  private lateinit var title: TextView

  private fun screen(name: String) = Intent(Intent.ACTION_VIEW, Uri.parse(name), this, ShortcutsActivity::class.java)

  override fun onActivityResult(request: Int, result: Int, data: Intent?) {
    super.onActivityResult(request, result, data)
    title.text = "Answered $result"
  }

  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    val manager = getSystemService(ShortcutManager::class.java)
    fun lisbon() = ShortcutInfo.Builder(this, "lisbon").setShortLabel("Lisbon")
      .setIntent(screen("lisbon")).build()
    setResult(42)
    title = TextView(this).apply { text = "Opened by ${intent.data}" }
    setContentView(LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      fitsSystemWindows = true
      addView(title)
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
      addView(Button(context).apply {
        text = "Disable"
        isAllCaps = false
        setOnClickListener { manager.disableShortcuts(listOf("lisbon")) }
      })
      addView(Button(context).apply {
        text = "Start two"
        isAllCaps = false
        setOnClickListener {
          startActivity(screen("first"))
          startActivityForResult(screen("second"), 7)
        }
      })
    })
  }
}
