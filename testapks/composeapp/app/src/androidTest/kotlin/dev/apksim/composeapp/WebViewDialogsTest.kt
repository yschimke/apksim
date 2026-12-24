package dev.apksim.composeapp

import android.content.Intent
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * A page's `alert`, `confirm` and `prompt` (issue 916). The pages are the app's own answers, so an app without the INTERNET
 * permission passes too. Only with `-e webviewDialogs true` (webview-check.py part `dialogs`).
 */
@RunWith(AndroidJUnit4::class)
class WebViewDialogsTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private lateinit var web: WebView
  private val heard = CopyOnWriteArrayList<String>()

  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  @Before fun needsAWebView() = assumeTrue("no -e webviewDialogs true", InstrumentationRegistry.getArguments().getString("webviewDialogs") == "true")

  private fun <T> onMain(block: () -> T): T {
    val result = AtomicReference<Result<T>>()
    instrumentation.runOnMainSync { result.set(runCatching(block)) }
    return result.get().getOrThrow()
  }

  private fun waitFor(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 15_000_000_000
    while (!condition()) {
      if (System.nanoTime() >= deadline) throw AssertionError("timed out waiting for $what; heard $heard")
      Thread.sleep(5)
    }
  }

  private val page = object : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
      WebResourceResponse("text/html", "utf-8", ByteArrayInputStream("<body>a page</body>".toByteArray()))
    override fun onPageFinished(view: WebView, url: String) { heard += "finished $url" }
  }

  private fun screen(client: WebViewClient, chrome: WebChromeClient? = WebChromeClient(), block: () -> Unit) {
    ActivityScenario.launch<WebViewActivity>(Intent(instrumentation.targetContext, WebViewActivity::class.java).putExtra("blank", true)).use { scenario ->
      scenario.onActivity {
        web = it.web
        web.settings.javaScriptEnabled = true
        web.webViewClient = client
        web.webChromeClient = chrome
      }
      block()
    }
  }

  private fun load(url: String) {
    val before = heard.count { it == "finished $url" }
    onMain { web.loadUrl(url) }
    waitFor("the end of $url") { heard.count { it == "finished $url" } > before }
  }

  private fun js(script: String): Any? {
    val value = AtomicReference<String>()
    onMain { web.evaluateJavascript(script) { value.set(it ?: "null") } }
    waitFor("the result of $script") { value.get() != null }
    return JSONTokener(value.get()).nextValue()
  }

  /** Runs [script] once this one is over: a dialog holds its script, and evaluateJavascript with it. */
  private fun later(script: String) = js("window.said = 'nothing'; setTimeout(() => { window.said = String($script) }); 0")

  private fun said(what: String) = waitFor("the script to have $what") { js("window.said") == what }

  @Test fun theFrameworksDialogsAreShown() = screen(page) {
    load("$AT/page")
    later("alert('look here')")
    dialog("look here")
    onView(withText(android.R.string.ok)).inRoot(isDialog()).perform(click())
    said("undefined")
    later("confirm('go on?')")
    dialog("go on?")
    onView(withText(android.R.string.ok)).inRoot(isDialog()).perform(click())
    said("true")
    later("confirm('go on?')")
    dialog("go on?")
    onView(withText(android.R.string.cancel)).inRoot(isDialog()).perform(click())
    said("false")
    later("prompt('your name?', 'nobody')")
    dialog("your name?")
    onView(isAssignableFrom(android.widget.EditText::class.java)).inRoot(isDialog()).check(matches(withText("nobody"))).perform(replaceText("Zoë"))
    onView(withText(android.R.string.ok)).inRoot(isDialog()).perform(click())
    said("Zoë")
  }

  private fun dialog(text: String) {
    waitFor("the dialog") { runCatching { onView(withText(text)).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess }
  }

  @Test fun theAppsChromeClientAnswers() {
    val waits = AtomicReference<JsResult>()
    screen(page, object : WebChromeClient() {
      override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
        heard += "alert $url $message"
        waits.set(result)
        return true
      }
      override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
        heard += "confirm $message"
        if (message == "yes") result.confirm() else result.cancel()
        return true
      }
      override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String, result: JsPromptResult): Boolean {
        heard += "prompt $message $defaultValue"
        if (message == "cancel") result.cancel() else result.confirm("$defaultValue and more")
        return true
      }
    }) {
      load("$AT/page")
      heard.clear()
      later("alert('one\\ntwo')")
      waitFor("the alert") { waits.get() != null }
      Thread.sleep(300)
      onMain { waits.get().confirm() }
      said("undefined")
      later("confirm('yes')")
      said("true")
      later("confirm('no')")
      said("false")
      later("prompt('text', 'some')")
      said("some and more")
      later("prompt('cancel')")
      said("null")
      assertEquals(listOf("alert $AT/page one\ntwo", "confirm yes", "confirm no", "prompt text some", "prompt cancel "), heard)
    }
  }

  @Test fun withoutAChromeClientEachIsCancelled() = screen(page, chrome = null) {
    load("$AT/page")
    later("[alert('x'), confirm('x'), prompt('x', 'y')]")
    said(",false,")
  }

  @Test fun aLoadLeavesAnOpenDialogBehind() {
    val waits = AtomicReference<JsResult>()
    screen(page, object : WebChromeClient() {
      override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
        waits.set(result)
        return true
      }
    }) {
      load("$AT/page")
      later("alert('wait')")
      waitFor("the alert") { waits.get() != null }
      load("$AT/next")
      onMain { waits.get().confirm() }
      assertEquals("/next", js("location.pathname"))
    }
  }

  private companion object {
    const val AT = "https://dialogs.apksim.invalid"
  }
}
