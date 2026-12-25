package dev.apksim.composeapp

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The control command `jobs run ID` as `checked` sees it, called where Control calls it (BackgroundWork). apksim only. */
@RunWith(AndroidJUnit4::class)
class JobCommandTest {
  /** The job asked for decides whether the command failed, not another that was due as well. */
  @Test
  fun anotherJobsFailureIsNotTheCommands() {
    assumeTrue("apksim's own command", Build.FINGERPRINT == "robolectric")
    val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    val jobs = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      jobs.schedule(JobInfo.Builder(3, ComponentName(app, "no.such.Job")).setMinimumLatency(0).build())  // cannot run
      assertEquals("failed no pending job 5", command(app, "jobs", "run", "5"))
      jobs.schedule(JobInfo.Builder(1, ComponentName(app, "no.such.Job")).setMinimumLatency(0).build())
      jobs.schedule(JobInfo.Builder(7, ComponentName(app, TripSyncJob::class.java)).setMinimumLatency(60_000).build())
      jobs.schedule(JobInfo.Builder(9, ComponentName(app, "no.such.Job")).setMinimumLatency(0).build())
      assertEquals("ok ran job 7", command(app, "jobs", "run", "7"))
      val own = command(app, "jobs", "run", "1")
      assertTrue(own, own.startsWith("failed job 1 failed: "))
    }
  }

  /** The answer, after `ok` or `failed` as `checked` puts it. */
  private fun command(app: Application, vararg words: String): String {
    val loader = Application::class.java.classLoader
    val type = Class.forName("dev.apksim.BackgroundWork", true, loader)
    val work = type.getDeclaredMethod("of", Application::class.java).apply { isAccessible = true }.invoke(null, app)
    val answer = type.getDeclaredMethod("run", Array<String>::class.java).apply { isAccessible = true }.invoke(work, words) as String
    val failed = Class.forName("dev.apksim.Answers", true, loader).getDeclaredMethod("isFailed", String::class.java)
      .apply { isAccessible = true }.invoke(null, answer) as Boolean
    return (if (failed) "failed " else "ok ") + answer
  }
}
