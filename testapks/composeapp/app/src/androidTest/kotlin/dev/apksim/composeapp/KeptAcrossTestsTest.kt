package dev.apksim.composeapp

import android.app.ActivityManager
import android.content.Context
import android.media.MediaRouter
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a library keeps in a static and uses from one test to the next, as here: androidx's MediaRouter the framework's
 * routes, and Firebase Messaging an ActivityManager. On a device both last as long as the process.
 */
@RunWith(AndroidJUnit4::class)
class KeptAcrossTestsTest {
  private fun use(name: String) {
    route.name = name
    assertEquals(name, route.name)
    assertEquals("the app runs", 1, processes.runningAppProcesses.count { it.pid == Process.myPid() })
  }

  @Test fun inOneTest() = use("one")

  @Test fun andInTheNext() = use("next")

  private companion object {
    val context: Context by lazy { ApplicationProvider.getApplicationContext() }
    val processes: ActivityManager by lazy { context.getSystemService(ActivityManager::class.java) }
    val route: MediaRouter.UserRouteInfo by lazy {
      val router = context.getSystemService(MediaRouter::class.java)
      router.createUserRoute(router.createRouteCategory("Devices", false))
    }
  }
}
