package dev.apksim.composeapp

import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.PhoneLookup
import android.provider.ContactsContract.Profile
import android.provider.Settings
import android.telephony.TelephonyManager
import android.widget.TextView
import androidx.activity.ComponentActivity
import java.io.File

/**
 * apksim://debugtools?leak=1&strict=slow|context|unclosed|own&personal=1: what the `leaks` and `strictmode` commands find. `leak` keeps the activity in a
 * static for good, so it is retained once it is closed. `slow` does a slow call on the main thread that says so
 * (StrictMode.noteSlowCall), as a library that annotates its own does, three times from one place; `context` asks the
 * Application for the WindowManager, which wants an activity; `unclosed` opens a file descriptor and a database query and
 * closes neither; `own` sets policies of the app's own. `personal` reads what the device says of its owner, and shows it.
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
    val text = if (intent.data?.getQueryParameter("personal") == "1") personal() else "Debug tools"
    setContentView(TextView(this).apply { this.text = text })
  }

  @SuppressLint("HardwareIds", "MissingPermission")
  private fun personal(): String {
    fun read(name: String, body: () -> Any?) = "$name=" + runCatching(body).getOrElse { it.javaClass.simpleName }
    fun rows(uri: Uri, columns: Array<String>, where: String? = null, vararg args: String) =
      contentResolver.query(uri, columns, where, args, "display_name COLLATE NOCASE")?.use { c ->
        generateSequence { if (c.moveToNext()) columns.indices.joinToString(":") { c.getString(it) ?: "-" } else null }.joinToString(",")
      }
    return listOf(
        read("id") { Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) },
        read("phone") { getSystemService(TelephonyManager::class.java).line1Number },
        read("accounts") { AccountManager.get(this).accounts.joinToString { it.name } },
        read("clip") { getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text },
        read("apps") { packageManager.getInstalledPackages(0).size > 0 },
        read("place") { getSystemService(LocationManager::class.java).getLastKnownLocation(LocationManager.GPS_PROVIDER) },
        read("contacts") { rows(Contacts.CONTENT_URI, arrayOf(Contacts.DISPLAY_NAME, Contacts.HAS_PHONE_NUMBER)) },
        read("phones") { rows(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), "${Phone.NUMBER} LIKE ?", "%4%") },
        read("filter") { rows(Uri.withAppendedPath(Email.CONTENT_FILTER_URI, "bob"), arrayOf(Email.ADDRESS, "not_a_column")) },
        read("caller") { rows(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, "5550102"), arrayOf(PhoneLookup.DISPLAY_NAME, PhoneLookup._ID)) },
        read("me") { rows(Profile.CONTENT_URI, arrayOf(Profile.DISPLAY_NAME)) },
      )
      .joinToString("\n")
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
