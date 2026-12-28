package com.lightfm.radio

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RadioBrowserClientStationsTest {

    @Test
    fun stationsResolvesMirrorBeforeSearchesAndFirstSearchWinsOnUuidCollision() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mirrorDone = AtomicBoolean(false)
        val searchBeforeMirror = AtomicBoolean(false)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        val http = HttpClient(MockEngine) {
            engine {
                this.dispatcher = dispatcher
                addHandler { request ->
                    val path = request.url.encodedPath
                    if (path.endsWith("/json/servers")) {
                        delay(30)
                        mirrorDone.set(true)
                        respond(
                            content = """[{"name":"de1.api.radio-browser.info"}]""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                    } else {
                        if (!mirrorDone.get()) searchBeforeMirror.set(true)
                        val n = inFlight.incrementAndGet()
                        maxInFlight.updateAndGet { maxOf(it, n) }
                        val first = request.url.parameters["tag"] == "mw" &&
                            request.url.parameters["is_https"] == "true"
                        delay(if (first) 80 else 5)
                        inFlight.decrementAndGet()
                        val title = if (first) "First 810 KSFO" else "Later 810 KSFO"
                        val url = if (first) "https://example.com/first" else "https://example.com/later"
                        respond(
                            content = """[{"stationuuid":"same-uuid","name":"$title","url_resolved":"$url"}]""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                    }
                }
            }
            install(ContentNegotiation) { json(LightFmJson) }
        }
        http.use {
            val stations = RadioBrowserClient(it).stations("US", state = null, am = true)
            assertFalse(searchBeforeMirror.get())
            assertTrue(maxInFlight.get() <= RADIO_BROWSER_POOL_FETCH_CONCURRENCY)
            assertTrue(maxInFlight.get() > 1)
            assertEquals(1, stations.size)
            assertEquals("First 810 KSFO", stations[0].name)
            assertEquals("https://example.com/first", stations[0].url)
        }
    }
}
