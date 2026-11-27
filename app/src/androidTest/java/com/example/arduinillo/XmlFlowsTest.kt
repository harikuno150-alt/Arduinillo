package com.example.arduinillo

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.web.assertion.WebViewAssertions.webMatches
import androidx.test.espresso.web.sugar.Web.onWebView
import androidx.test.espresso.web.webdriver.DriverAtoms.findElement
import androidx.test.espresso.web.webdriver.DriverAtoms.getText
import androidx.test.espresso.web.webdriver.DriverAtoms.webClick
import androidx.test.espresso.web.webdriver.Locator
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputLayout
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class XmlFlowsTest {
    @Test
    fun loginValidatesTheXmlFieldsBeforeSending() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fill(R.id.api_address, "")
            tap(R.id.sign_in)
            scenario.onActivity { activity ->
                for ((field, message) in listOf(
                    R.id.api_address_field to R.string.required_api,
                    R.id.login_username_field to R.string.required_username,
                    R.id.login_password_field to R.string.required_password
                )) {
                    assertEquals(activity.getString(message), activity.findViewById<TextInputLayout>(field).error)
                }
            }
            login("http://iot.example.com", "ana", "example-password")
            scenario.onActivity { activity ->
                assertEquals(activity.getString(R.string.invalid_api),
                    activity.findViewById<TextInputLayout>(R.id.api_address_field).error)
            }
        }
    }

    @Test
    fun administratorAndOperatorUseTheXmlScreens() {
        val args = InstrumentationRegistry.getArguments()
        val address = args.getString("apiUrl")
        val adminPassword = args.getString("adminPassword")
        val operatorPassword = args.getString("operatorPassword")
        val deviceKey = args.getString("deviceKey")
        assumeTrue("Se requiere una API de prueba con datos demo",
            listOf(address, adminPassword, operatorPassword, deviceKey).all { !it.isNullOrEmpty() })
        val server = requireNotNull(address)
        val admin = AccessApi(server)
        admin.token = admin.call("POST", "login", payload("username" to "admin204",
            "password" to requireNotNull(adminPassword))).getString("token")
        // The test sends device authentication through the public device endpoint.
        val scan: (String) -> Unit = { uid -> simulateScan(server, requireNotNull(deviceKey), uid) }
        ActivityScenario.launch(MainActivity::class.java).use {
            login(server, "admin204", "incorrect-password")
            awaitText("Usuario o clave incorrectos")

            login(server, "admin204", requireNotNull(adminPassword))
            awaitText("Administración 204 · Depto. 204")
            tap(R.id.nav_users)
            awaitText("Ana · ana")
            tap(R.id.add_user)
            val suffix = UUID.randomUUID().toString().take(6)
            fill(R.id.user_name, "Operador XML $suffix")
            fill(R.id.username, "xml$suffix")
            fill(R.id.user_password, "example-password")
            onView(withText(R.string.save)).perform(click())
            val userTitle = "Operador XML $suffix · xml$suffix"
            awaitText(userTitle)
            onView(allOf(withId(R.id.edit_user), withParent(withParent(hasDescendant(withText(userTitle))))))
                .perform(scrollTo(), click())
            onView(withId(R.id.username_field))
                .check(matches(withEffectiveVisibility(ViewMatchers.Visibility.GONE)))
            fill(R.id.user_name, "Operador editado $suffix")
            onView(withId(R.id.user_active)).perform(click())
            onView(withText(R.string.save)).perform(click())
            confirmModal("cancel", "Cancelar")
            onView(withId(R.id.user_name)).inRoot(isDialog()).check(matches(withText("Operador editado $suffix")))
            assertTrue(admin.call("GET", "users").items("items")
                .first { it.getString("username") == "xml$suffix" }.getBoolean("active"))
            onView(withText(R.string.save)).perform(click())
            confirmModal("confirm", "Desactivar usuario")
            val edited = "Operador editado $suffix · xml$suffix"
            awaitText(edited)
            awaitText("Operador · Inactivo")

            fun openRemoval() {
                onView(allOf(withId(R.id.delete_user), withParent(withParent(hasDescendant(withText(edited))))))
                    .perform(scrollTo(), click())
            }
            openRemoval()
            confirmModal("cancel", "Cancelar")
            awaitText(edited)
            openRemoval()
            confirmModal("confirm", "Eliminar")
            awaitGone(edited)

            tap(R.id.nav_credentials)
            tap(R.id.add_credential)
            val uid = "00" + UUID.randomUUID().toString().take(6).uppercase()
            fill(R.id.rfid_uid, uid)
            onView(withId(R.id.credential_owner)).perform(click())
            onView(withText("Ana (ana)")).inRoot(isPlatformPopup()).perform(click())
            onView(withText(R.string.save)).perform(click())
            awaitText("$uid · LLAVERO")

            tap(R.id.nav_history)
            scan(uid)
            awaitEvent("Permitido", uid)

            tap(R.id.nav_credentials)
            awaitText("$uid · LLAVERO")
            onView(allOf(withId(R.id.change_state), withParent(hasDescendant(withText("$uid · LLAVERO")))))
                .perform(scrollTo(), click())
            onView(withId(R.id.credential_state)).perform(click())
            onView(withText("Perdido")).inRoot(isPlatformPopup()).perform(click())
            onView(withText(R.string.save)).perform(click())
            awaitModal("confirm", "Marcar como perdida")
            pressBack()
            onView(withText("Perdido")).inRoot(isDialog()).check(matches(isDisplayed()))
            assertEquals("ACTIVO", admin.call("GET", "credentials").items("items")
                .first { it.getString("uid") == uid }.getString("state"))
            onView(withText(R.string.save)).perform(click())
            confirmModal("confirm", "Marcar como perdida")
            awaitDisplayed(allOf(withText("Ana · PERDIDO"), withParent(hasDescendant(withText("$uid · LLAVERO")))))

            tap(R.id.nav_history)
            scan(uid)
            awaitEvent("Denegado", uid)

            tap(R.id.sign_out)
            onView(withId(R.id.api_address)).check(matches(withText(server)))
            login(server, "ana", requireNotNull(operatorPassword))
            awaitText("Ana · Depto. 204")
            onView(withId(R.id.admin_navigation))
                .check(matches(withEffectiveVisibility(ViewMatchers.Visibility.GONE)))
            onView(withId(R.id.manual_controls))
                .check(matches(withEffectiveVisibility(ViewMatchers.Visibility.GONE)))
            tap(R.id.nav_history)
            awaitEvent("Denegado", uid)
            tap(R.id.sign_out)
            onView(withId(R.id.sign_in)).check(matches(isDisplayed()))
        }
    }

    private fun simulateScan(server: String, key: String, uid: String) {
        fun sync(body: org.json.JSONObject) {
            val connection = java.net.URL("$server/api/device/sync").openConnection() as java.net.HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Device $key")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                assertEquals(200, connection.responseCode)
                connection.inputStream.use { it.readBytes() }
            } finally {
                connection.disconnect()
            }
        }
        sync(payload("reader_id" to "entrada", "position" to "CERRADA", "uid" to uid,
            "scan_id" to UUID.randomUUID().toString()))
    }

    private fun login(address: String, username: String, password: String) {
        fill(R.id.api_address, address)
        fill(R.id.login_username, username)
        fill(R.id.login_password, password)
        tap(R.id.sign_in)
    }

    private fun fill(id: Int, text: String) =
        onView(withId(id)).perform(scrollTo(), replaceText(text), closeSoftKeyboard())

    private fun tap(id: Int) = onView(withId(id)).perform(scrollTo(), click())

    private fun awaitModal(id: String, label: String) {
        val end = SystemClock.elapsedRealtime() + 6000
        while (true) {
            try {
                onWebView().withElement(findElement(Locator.ID, id)).check(webMatches(getText(), equalTo(label)))
                return
            } catch (failure: RuntimeException) {
                if (SystemClock.elapsedRealtime() >= end) throw failure
            } catch (failure: AssertionError) {
                if (SystemClock.elapsedRealtime() >= end) throw failure
            }
            SystemClock.sleep(100)
        }
    }

    private fun confirmModal(id: String, label: String) {
        awaitModal(id, label)
        onWebView().withElement(findElement(Locator.ID, id)).perform(webClick())
    }

    private fun awaitGone(label: String) {
        val end = SystemClock.elapsedRealtime() + 6000
        while (true) {
            var gone = false
            onView(withText(label)).check { _, missing -> gone = missing != null }
            if (gone) return
            check(SystemClock.elapsedRealtime() < end) { "La fila sigue visible: $label" }
            SystemClock.sleep(100)
        }
    }

    private fun awaitText(expected: String) = awaitDisplayed(withText(expected))

    private fun awaitEvent(result: String, uid: String) =
        awaitDisplayed(allOf(withId(R.id.event_result), withText(result),
            isDescendantOfA(allOf(withId(R.id.event_card), hasDescendant(withText("UID · $uid"))))))

    private fun awaitDisplayed(matcher: Matcher<View>) {
        val end = SystemClock.elapsedRealtime() + 6000
        while (true) {
            try {
                onView(matcher).check(matches(isDisplayed()))
                return
            } catch (failure: androidx.test.espresso.NoMatchingViewException) {
                if (SystemClock.elapsedRealtime() >= end) throw failure
                SystemClock.sleep(100)
            }
        }
    }
}
