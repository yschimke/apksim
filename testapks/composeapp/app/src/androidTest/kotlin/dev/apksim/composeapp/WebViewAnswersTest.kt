package dev.apksim.composeapp

import android.content.Intent
import android.os.Looper
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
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
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * What a page asks the app for: `shouldInterceptRequest`, and `alert`, `confirm` and `prompt` (issue 916). No address here is on
 * the web, and an app without the INTERNET permission passes too. Only with `-e webviewAnswers true` (webview-check.py part `answers`).
 */
@RunWith(AndroidJUnit4::class)
class WebViewAnswersTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private lateinit var web: WebView
  private val heard = CopyOnWriteArrayList<String>()
  private val requests = CopyOnWriteArrayList<WebResourceRequest>()
  private val wrong = CopyOnWriteArrayList<String>()

  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  @Before fun needsAWebView() = assumeTrue("no -e webviewAnswers true", InstrumentationRegistry.getArguments().getString("webviewAnswers") == "true")

  private fun <T> onMain(block: () -> T): T {
    val result = AtomicReference<Result<T>>()
    instrumentation.runOnMainSync { result.set(runCatching(block)) }
    return result.get().getOrThrow()
  }

  private fun waitFor(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 15_000_000_000
    while (!condition()) {
      if (System.nanoTime() >= deadline) throw AssertionError("timed out waiting for $what; heard $heard, asked for ${requests.map { it.url }}")
      Thread.sleep(5)
    }
  }

  private fun answer(body: String, mime: String = "text/html", status: Int = 200, headers: Map<String, String> = emptyMap()) =
    WebResourceResponse(mime, "utf-8", status, "Said", headers, ByteArrayInputStream(body.toByteArray()))

  private open inner class Client(val has: (WebResourceRequest) -> WebResourceResponse? = { null }) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
      if (Looper.myLooper() == Looper.getMainLooper()) wrong += "asked on the main thread for ${request.url}"
      if (request.url.lastPathSegment != "favicon.ico") requests += request
      return has(request)
    }
    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) { heard += "started $url" }
    override fun onPageFinished(view: WebView, url: String) { heard += "finished $url" }
    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) { heard += "error ${request.url}" }
    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
      heard += "http ${request.url} ${response.statusCode}${if (request.isForMainFrame) "" else " part"}"
    }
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
      assertEquals(emptyList<String>(), wrong)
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

  private fun shows(text: String) = waitFor("$text in the page") { js("document.body ? document.body.innerText.trim() : ''") == text }

  // ---------------------------------------------------------------- shouldInterceptRequest

  @Test fun aPageAndItsPartsAreTheApps() = screen(Client {
    when (it.url.path) {
      "/index.html" -> answer("<link rel=stylesheet href=style.css><body><p id=p>grüße</p><script src=app.js></script></body>")
      "/style.css" -> answer("#p { color: rgb(1, 2, 3) }", "text/css")
      "/app.js" -> answer("document.title = 'by the script'", "text/javascript")
      "/data.json" -> answer("{\"n\": 7}", "application/json", 201, mapOf("X-From" to "the app"))
      else -> null
    }
  }) {
    load("$AT/index.html#here")
    shows("grüße")
    assertEquals("rgb(1, 2, 3)", js("getComputedStyle(p).color"))
    assertEquals("by the script", js("document.title"))
    assertEquals(AT, js("location.origin"))
    js("fetch('data.json', {headers: {'X-Asks': 'the page'}}).then(async r => window.got = r.status + ' ' + r.headers.get('x-from') + ' ' + (await r.json()).n); 0")
    waitFor("the fetch") { js("window.got || ''") == "201 the app 7" }
    assertEquals(listOf("/index.html", "/style.css", "/app.js", "/data.json").toSet(), requests.map { it.url.path }.toSet())
    assertEquals(listOf("/index.html"), requests.filter { it.isForMainFrame }.map { it.url.path })
    assertTrue(requests.all { it.method == "GET" && !it.isRedirect })
    assertEquals("the page", requests.last().requestHeaders.entries.first { it.key.equals("X-Asks", true) }.value)
    assertTrue("${requests[0].requestHeaders}", requests[0].requestHeaders.keys.any { it.equals("User-Agent", true) })
    assertEquals(listOf("started $AT/index.html#here", "finished $AT/index.html#here"), heard)
  }

  @Test fun theClientThatTakesOnlyTheAddressIsAsked() = screen(object : WebViewClient() {
    @Deprecated("the older one") override fun shouldInterceptRequest(view: WebView, url: String): WebResourceResponse? = if (url.endsWith("/old")) answer("the older way") else null
    override fun onPageFinished(view: WebView, url: String) { heard += "finished $url" }
  }) {
    load("$AT/old")
    shows("the older way")
  }

  @Test fun aTextsPartsAreTheApps() = screen(Client { if (it.url.path == "/part.js") answer("document.body.textContent = 'from ' + location.host", "text/javascript") else null }) {
    onMain { web.loadDataWithBaseURL("$AT/base/", "<body><script src=/part.js></script></body>", "text/html", "utf-8", null) }
    shows("from ${AT.substringAfter("//")}")
    assertEquals(listOf("/part.js"), requests.map { it.url.path })
  }

  @Test fun theAppsPagesLeadToEachOther() = screen(Client {
    if (it.method == "POST") answer("posted") else answer("<title>${it.url.path}</title><a id=a href=/two>one</a><form id=f method=post action=/form><input name=x value=1></form>")
  }) {
    load("$AT/one")
    js("a.click()")
    waitFor("the second page") { heard.contains("finished $AT/two") }
    onMain { web.goBack() }
    waitFor("the first page again") { heard.count { it == "finished $AT/one" } == 2 }
    assertEquals("/one", js("document.title"))
    js("f.submit()")
    waitFor("the form's page") { heard.contains("finished $AT/form") }
    shows("posted")
    assertEquals("POST", requests.last().method)
    assertTrue(requests.last().isForMainFrame)
  }

  @Test fun aFrameIsTheApps() = screen(Client { answer(if (it.url.path == "/frame") "<body>in the frame</body>" else "<iframe id=i src=/frame></iframe>") }) {
    load("$AT/outer")
    assertEquals("in the frame", js("i.contentDocument.body.textContent"))
    assertEquals(listOf(true, false), requests.map { it.isForMainFrame })
  }

  @Test fun theAppMayAnswerWithAFailure() = screen(Client {
    when (it.url.path) {
      "/missing" -> answer("<img src=gone.png><p>no such page</p>", status = 404)
      "/gone.png" -> answer("", "image/png", 410)
      "/none" -> WebResourceResponse("text/plain", "utf-8", null)
      "/broken" -> WebResourceResponse("text/html", "utf-8", object : InputStream() {
        override fun read(): Int = throw IOException("it broke")
      })
      else -> null
    }
  }) {
    load("$AT/missing")
    shows("no such page")
    waitFor("both failures") { heard.count { it.startsWith("http") } == 2 }
    assertTrue("$heard", heard.containsAll(listOf("http $AT/missing 404", "http $AT/gone.png 410 part")))
    js("fetch('/none').then(r => window.none = r.status); 0")
    waitFor("the answer without a body") { js("window.none || 0") == 404 }
    js("fetch('/broken').then(r => r.text()).then(() => window.broken = 'read', () => window.broken = 'failed'); 0")
    waitFor("the answer that breaks off") { js("window.broken || ''") == "failed" }
    js("location.href = '/elsewhere'")
    waitFor("a page the app has not") { heard.contains("error $AT/elsewhere") }
    heard.clear()
    onMain { web.goBack() }
    waitFor("the failure again") { heard.contains("http $AT/missing 404") }
  }

  @Test fun whatTheAppHasNotIsTheWebs() = screen(Client()) {
    load("$AT/nowhere")
    assertTrue("$heard", heard.contains("error $AT/nowhere"))
    assertEquals(listOf("/nowhere"), requests.map { it.url.path })
  }

  @Test fun aFrameNobodyHasIsAnError() = screen(Client { if (it.url.path == "/outer") answer("<iframe src=/missing></iframe>") else null }) {
    load("$AT/outer")
    waitFor("the frame's error") { heard.contains("error $AT/missing") }
  }

  @Test fun aSlowAnswerHoldsNothingElseUp() = screen(Client {
    if (it.url.path == "/slow") Thread.sleep(3000)
    answer(it.url.path!!)
  }) {
    onMain { web.loadUrl("$AT/slow") }
    waitFor("the first request") { requests.isNotEmpty() }
    load("$AT/quick")
    shows("/quick")
    Thread.sleep(3200)
    shows("/quick")
    assertFalse("$heard", heard.contains("finished $AT/slow"))
  }

  // ---------------------------------------------------------------- alert, confirm, prompt

  private val page = Client { answer("<body>a page</body>") }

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
    const val AT = "https://answers.apksim.invalid"
  }
}
