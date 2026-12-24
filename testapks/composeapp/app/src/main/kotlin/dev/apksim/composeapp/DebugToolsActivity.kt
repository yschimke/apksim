package dev.apksim.composeapp

import android.app.Activity
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.widget.TextView
import androidx.activity.ComponentActivity
import java.io.File

/**
 * apksim://debugtools?leak=1&strict=slow|context|unclosed|own: what the `leaks` and `strictmode` commands find. `leak` keeps the activity in a
 * static for good, so it is retained once it is closed. `slow` does a slow call on the main thread that says so
 * (StrictMode.noteSlowCall), as a library that annotates its own does, three times from one place; `context` asks the
 * Application for the WindowManager, which wants an activity; `unclosed` opens a file descriptor and a database query and
 * closes neither; `own` sets policies of the app's own.
 */
class DebugToolsActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (intent.data?.getQueryParameter("leak") == "1") held += this
    when (intent.data?.getQueryParameter("strict")) {
      "slow" -> repeat(3) { slow() }
      "unclosed" -> unclosed()
      "own" -> {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX)
        StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
      }
      "context" -> applicationContext.getSystemService(WINDOW_SERVICE)
    }
    setContentView(TextView(this).apply { text = "Debug tools" })
  }

  private fun slow() {
    StrictMode.noteSlowCall("a slow call of the app")
  }

  private fun unclosed() {
    val file = File(cacheDir, "unclosed").apply { writeText("x") }
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    openOrCreateDatabase("unclosed.db", MODE_PRIVATE, null).rawQuery("SELECT 1", null).moveToFirst()
  }

  private companion object {
    val held = mutableListOf<Activity>()
  }
}
