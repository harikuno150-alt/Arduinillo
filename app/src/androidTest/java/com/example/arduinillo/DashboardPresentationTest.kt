package com.example.arduinillo

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matcher
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.startsWith
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

@RunWith(AndroidJUnit4::class)
class DashboardPresentationTest {
    @Test
    fun showsEmptyAndLiveActivityWithReadableStatusAndLongNames() {
        DashboardApi().use { api ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                login(api.url)
                awaitText("Placa desconectada")
                awaitText("Posición de la barrera sin confirmar")
                awaitText("Aún no hay accesos registrados.")

                val longName = "María Fernanda Alejandra González de los Ángeles Rodríguez Sepúlveda"
                api.dashboard = dashboard(
                    admin = true,
                    position = "CERRADA",
                    events = listOf(
                        event("review", "REVISION", "PENDIENTE", "Javiera"),
                        event("scan-ok", "RFID", "PERMITIDO", longName, uid = "00A1B2C3", order = "CONFIRMADA"),
                        event("scan-no", "RFID", "DENEGADO", "Diego", uid = "00112233", reason = "BLOQUEADO"),
                        event("digital", "DIGITAL", "PERMITIDO", "Ana", order = "EN_COLA")
                    )
                )
                awaitText("Pendiente")
                onView(withText("Pendiente")).check { view, failure ->
                    if (failure != null) throw failure
                    val source = (view.parent as ViewGroup).findViewById<View>(R.id.event_source)
                    val sourceBounds = Rect()
                    val resultBounds = Rect()
                    assertTrue(source.getGlobalVisibleRect(sourceBounds))
                    assertTrue(view.getGlobalVisibleRect(resultBounds))
                    assertTrue(!Rect.intersects(sourceBounds, resultBounds))
                }
                val pendingCard = inEventCardWith("Pendiente")
                onView(allOf(withId(R.id.allow_access), pendingCard)).perform(scrollTo()).check(matches(isDisplayed()))
                onView(allOf(withId(R.id.deny_access), pendingCard)).check(matches(isDisplayed()))
                awaitText("Placa conectada")
                awaitText("Última posición confirmada · cerrada")
                awaitText("UID · 00A1B2C3")
                awaitView(allOf(withId(R.id.event_result), withText("Permitido"), inEventCardWith("UID · 00A1B2C3")))
                    .check(matches(isDisplayed()))
                awaitText("Confirmada")
                awaitText("Denegado")
                awaitText("Credencial bloqueada")
                awaitText("En cola")
                awaitView(withText(startsWith(longName))).check { view, failure ->
                    if (failure != null) throw failure
                    val name = view as TextView
                    val layout = requireNotNull(name.layout)
                    assertTrue(layout.lineCount > 1)
                    assertEquals(name.text.length, layout.getLineEnd(layout.lineCount - 1))
                    assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
                }

                scenario.onActivity { it.findViewById<ScrollView>(R.id.main).scrollTo(0, 0) }
                onView(withId(R.id.nav_history)).perform(click())
                awaitText("Historial del departamento")
                awaitText("UID · 00112233")
                api.dashboard = dashboard(admin = false, position = "ABIERTA",
                    events = listOf(event("review", "REVISION", "PENDIENTE", "Javiera")))
                scenario.onActivity { it.findViewById<ScrollView>(R.id.main).scrollTo(0, 0) }
                onView(withId(R.id.sign_out)).perform(click())
                login(api.url)
                awaitText("Última posición confirmada · abierta")
                awaitText("Pendiente")
                onView(withId(R.id.manual_controls)).check(matches(withEffectiveVisibility(Visibility.GONE)))
                onView(withId(R.id.decision_controls)).check(matches(withEffectiveVisibility(Visibility.GONE)))
            }
        }
    }

    private fun login(url: String) {
        onView(withId(R.id.api_address)).perform(scrollTo(), replaceText(url), closeSoftKeyboard())
        onView(withId(R.id.login_username)).perform(scrollTo(), replaceText("demo"), closeSoftKeyboard())
        onView(withId(R.id.login_password)).perform(scrollTo(), replaceText("demo"), closeSoftKeyboard())
        onView(withId(R.id.sign_in)).perform(scrollTo(), click())
    }

    private fun awaitText(value: String) {
        awaitView(withText(value)).check(matches(isDisplayed()))
    }

    private fun inEventCardWith(value: String) =
        isDescendantOfA(allOf(withId(R.id.event_card), hasDescendant(withText(value))))

    private fun awaitView(matcher: Matcher<View>): androidx.test.espresso.ViewInteraction {
        val stop = SystemClock.elapsedRealtime() + 8000
        while (true) {
            try {
                return onView(matcher).perform(scrollTo())
            } catch (failure: NoMatchingViewException) {
                if (SystemClock.elapsedRealtime() >= stop) throw failure
                SystemClock.sleep(100)
            }
        }
    }

    private class DashboardApi : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}"

        @Volatile
        var dashboard = dashboard(admin = true)
        private val worker = Thread(::serve, "dashboard-fixture").apply {
            isDaemon = true
            start()
        }

        private fun serve() {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (failure: SocketException) {
                    if (server.isClosed) return
                    throw failure
                }
                client.use(::reply)
            }
        }

        private fun reply(client: Socket) {
            client.soTimeout = 3000
            val input = client.getInputStream().bufferedReader()
            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
            var bodyLength = 0
            while (true) {
                val header = input.readLine() ?: return
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) {
                    bodyLength = header.substringAfter(':').trim().toInt()
                }
            }
            repeat(bodyLength) { input.read() }
            val body = when (path) {
                "/api/login" -> payload("token" to "demo-token")
                "/api/dashboard" -> dashboard
                else -> JSONObject()
            }.toString().toByteArray(Charsets.UTF_8)
            val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            client.getOutputStream().apply {
                write(headers.toByteArray(Charsets.US_ASCII))
                write(body)
                flush()
            }
        }

        override fun close() {
            server.close()
            worker.join(3500)
        }
    }

    private companion object {
        fun dashboard(admin: Boolean, position: String = "", events: List<JSONObject> = emptyList()) = payload(
            "name" to "Ana",
            "department" to "204",
            "admin" to admin,
            "barrier" to payload("position" to position, "online" to position.isNotEmpty()),
            "events" to JSONArray(events)
        )

        fun event(
            id: String,
            source: String,
            result: String,
            name: String,
            uid: String = "",
            order: String = "",
            reason: String = "",
        ) = payload(
            "id" to id, "source" to source, "result" to result, "actor_name" to name,
            "created_at" to 1795761600000L, "uid" to uid, "order_state" to order, "reason" to reason
        )
    }
}
