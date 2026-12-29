package com.example.notiwatcher

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryTest {
  private val endpoint = "https://worker.example/path?a=b"
  private val notification = ReceivedNotification("key", "app", "私密标题", "私密正文", 100)
  private val script = ForwardScript("a", "a.js", "function forward(n) { return {body: JSON.stringify(n)} }")

  private fun send(
    attempt: Int = 1,
    target: ForwardScript = script,
    allowed: Boolean = true,
    response: () -> HttpResponse,
  ) = runBlocking {
    deliver(endpoint, target, notification, "secret", attempt, Transport { address, request, _ ->
      assertEquals(endpoint, address)
      assertTrue(request.body.contains(notification.text))
      response()
    }) { allowed }
  }

  @Test
  fun rejectsInvalidEndpoints() {
    assertEquals("worker.example", endpointUri(endpoint).host)
    for (value in listOf("http://example.com", "https://name@example.com", "https://bad host", "https://",
      "https://example.com:0", "https://example.com:65536", "https://example.com/path#fragment", "foo")
    ) {
      assertThrows(IllegalArgumentException::class.java) { endpointUri(value) }
    }
  }

  @Test
  fun retryableHttpAndNetworkFailuresUseBoundedBackoff() {
    for (status in listOf(-1, 408, 425, 429, 500, 502, 503, 599)) {
      assertEquals(Outcome(DeliveryState.PENDING, "HTTP $status", 30_000), send { HttpResponse(status) })
    }
    for (exception in listOf(IOException(), SocketTimeoutException(), UnknownHostException())) {
      assertEquals(60_000L, send(attempt = 2) { throw exception }.retryInMillis)
      assertEquals(DeliveryState.FAILED, send(attempt = MAX_ATTEMPTS) { throw exception }.state)
    }
    assertEquals(480_000L, send(5) { HttpResponse(500) }.retryInMillis)
    assertEquals(DeliveryState.FAILED, send(6) { HttpResponse(500) }.state)
  }

  @Test
  fun retryAfterIsBoundedAndCannotShortenBackoff() {
    assertEquals(90_000L, send { HttpResponse(429, 90) }.retryInMillis)
    assertEquals(30_000L, send { HttpResponse(503, 1) }.retryInMillis)
    assertEquals(86_400_000L, send { HttpResponse(503, Long.MAX_VALUE) }.retryInMillis)
  }

  @Test
  fun successRedirectPermanentErrorAndCancellationAreDistinct() {
    for (code in listOf(200, 201, 204, 299)) {
      assertEquals(DeliveryState.SENT, send { HttpResponse(code) }.state)
    }
    for (code in listOf(301, 307, 400, 401, 403, 404, 409, 422)) {
      assertEquals(DeliveryState.FAILED, send { HttpResponse(code) }.state)
    }
    assertEquals(DeliveryState.FAILED, send { throw SSLHandshakeException("invalid") }.state)
    assertThrows(CancellationException::class.java) { send { throw CancellationException() } }
  }

  @Test
  fun cancelledAndUnmatchedRulesNeverContactWorker() {
    assertEquals(DeliveryState.CANCELLED, send(allowed = false) { error("unexpected POST") }.state)
    val skip = script.copy(source = "function forward() { return null }")
    assertEquals(DeliveryState.SKIPPED, send(target = skip) { error("unexpected POST") }.state)
  }

  @Test
  fun invalidRequestsAndScriptErrorsStayLocalWithoutLoggingContents() {
    for (code in listOf(
      "throw new Error(n.text)",
      "return {bad:n.text}",
      "return {body:n.text, headers:{Host:'bad'}}",
      "return {body:n.text, headers:{a:'ok', A:'bad'}}",
      "return {body:n.text, headers:{a:'a\\nb'}}",
      "return {body:n.text, headers:{a:'x'.repeat(17000)}}",
      "return {body:'x'.repeat(1048577)}",
    )) {
      val result = send(target = script.copy(source = "function forward(n) { $code }")) {
        error("unexpected POST")
      }
      assertEquals(DeliveryState.FAILED, result.state)
      assertFalse(result.detail.contains(notification.text))
    }
  }

  @Test
  fun listeningIsOptInAndRequiresAnExactPackageName() {
    assertFalse(ForwardConfig().allows("app"))
    val selected = ForwardConfig(sources = setOf("app"))
    assertTrue(selected.allows("app"))
    assertFalse(selected.allows("app.extra"))
    assertFalse(selected.allows("App"))
    assertFalse(selected.copy(sources = emptySet()).allows("app"))
  }

  @Test
  fun appPickerSearchesNamesAndPackagesAndKeepsNonLauncherSelections() {
    val installed = listOf(SourceApp("com.xingin.xhs", "小红书"), SourceApp("co.benx.weverse", "Weverse"))
    val selected = setOf("com.xingin.xhs", "net.example.hidden")
    val known = setOf("co.benx.weverse", "net.example.hidden", "org.example.other")
    fun names(query: String, only: Boolean = false) =
      sourceChoices(installed, known, selected, query, only).map { it.packageName }
    assertEquals(listOf("com.xingin.xhs"), names(" 红书 "))
    assertEquals(listOf("co.benx.weverse"), names("BENX"))
    assertEquals(listOf("com.xingin.xhs", "net.example.hidden"), names("", true))
    assertEquals(4, names("").size)
    assertTrue(names("weverse", true).isEmpty())
    assertTrue(sourceChoices(installed, known, emptySet(), "", true).isEmpty())
  }
}
