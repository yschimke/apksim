package dev.apksim.composeapp

import android.os.Build
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Back goes to the platform's callback or to onBackPressed, as android:enableOnBackInvokedCallback says. */
@RunWith(AndroidJUnit4::class)
class BackCallbackTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  private fun <T : BackActivity> heard(activity: Class<T>): List<String> {
    ActivityScenario.launch(activity).use { scenario ->
      instrumentation.waitForIdleSync()
      instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
      instrumentation.waitForIdleSync()
      var heard = emptyList<String>()
      scenario.onActivity { heard = it.heard.toList() }
      return heard
    }
  }

  @Test
  fun anAppForAndroid16HasTheCallback() {
    assumeTrue(Build.VERSION.SDK_INT >= 36 && instrumentation.targetContext.applicationInfo.targetSdkVersion >= 36)
    assertEquals(listOf("callback"), heard(BackActivity::class.java))
  }

  @Test
  fun anActivityCanSayNo() = assertEquals(listOf("onBackPressed"), heard(OldBackActivity::class.java))
}
