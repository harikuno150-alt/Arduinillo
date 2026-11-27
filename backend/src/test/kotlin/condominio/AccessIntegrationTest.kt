package condominio

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AccessIntegrationTest {
    @Test
    fun departmentScopeRevocationAndOrderDelivery() {
        val url = System.getenv("TEST_DB_URL")
        val user = System.getenv("TEST_DB_USER")
        val password = System.getenv("TEST_DB_PASSWORD")
        assumeTrue("Configura TEST_DB_URL, TEST_DB_USER y TEST_DB_PASSWORD", url != null && user != null && password != null)
        val settings = mapOf(
            "DB_URL" to requireNotNull(url), "DB_USER" to requireNotNull(user),
            "DB_PASSWORD" to requireNotNull(password), "DEVICE_KEY" to newToken(),
            "SEED_ADMIN_PASSWORD" to newToken(), "SEED_OPERATOR_PASSWORD" to newToken()
        )
        val db = Database(settings)
        db.migrate()
        db.seed(settings)
        db.migrate()
        val executor = Executors.newFixedThreadPool(2)
        val server = createServer(db, 0, executor)
        server.start()
        try {
            val client = HttpClient.newHttpClient()
            val gson = Gson()
            fun call(method: String, path: String, auth: String? = null, body: Row? = null, status: Int = 200): JsonObject {
                val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.address.port}/api/$path"))
                if (auth != null) request.header("Authorization", auth)
                if (body != null) request.header("Content-Type", "application/json")
                val publisher = if (body == null) HttpRequest.BodyPublishers.noBody()
                    else HttpRequest.BodyPublishers.ofString(gson.toJson(body))
                val response = client.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString())
                assertEquals("$method $path ${response.body()}", status, response.statusCode())
                return JsonParser.parseString(response.body()).asJsonObject
            }
            fun login(username: String, variable: String): String {
                val response = call("POST", "login", body = mapOf("username" to username, "password" to settings.getValue(variable)))
                return "Bearer " + response["token"].asString
            }
            val admin = login("admin204", "SEED_ADMIN_PASSWORD")
            val otherAdmin = login("admin305", "SEED_ADMIN_PASSWORD")
            val resident = login("ana", "SEED_OPERATOR_PASSWORD")
            val device = "Device " + settings.getValue("DEVICE_KEY")
            val firstCredential = call("GET", "credentials", admin).getAsJsonArray("items")[0].asJsonObject
            val credentialId = firstCredential["id"].asLong
            val residentId = firstCredential["owner_id"].asLong
            assertEquals("00A1B2C3", firstCredential["uid"].asString)
            call("GET", "credentials", resident, status = 403)
            call("PUT", "credentials/$credentialId", otherAdmin, mapOf("state" to "PERDIDO"), 404)
            call("POST", "credentials", admin, mapOf(
                "uid" to "00:a1:b2:c3", "kind" to "LLAVERO", "state" to "ACTIVO", "owner_id" to residentId
            ), 409)
            val testAccount = call("POST", "users", admin, mapOf(
                "name" to "Eva", "username" to "eva", "password" to newToken()
            ))["id"].asLong
            call("PUT", "users/$testAccount", admin, mapOf("name" to "Eva P.", "active" to false))
            call("DELETE", "users/$testAccount", admin)
            val adminAccount = call("GET", "users", admin).getAsJsonArray("items")
                .also { users ->
                    assertTrue(users.all {
                        it.asJsonObject["active"].asJsonPrimitive.isBoolean &&
                            it.asJsonObject["admin"].asJsonPrimitive.isBoolean
                    })
                }
                .first { it.asJsonObject["admin"].asBoolean }.asJsonObject["id"].asLong
            call("DELETE", "users/$adminAccount", admin, status = 404)

            fun sync(vararg fields: Pair<String, Any>): JsonObject =
                call("POST", "device/sync", device, mapOf("reader_id" to "entrada", "position" to "CERRADA") + fields.toMap())

            fun scan(uid: String, request: UUID = UUID.randomUUID()) =
                sync("uid" to uid, "scan_id" to request.toString())

            val scanId = UUID.randomUUID()
            val first = scan("00A1B2C3", scanId)
            assertEquals("PERMITIDO", first["scan_result"].asString)
            val orderId = first.getAsJsonObject("order")["id"].asString
            assertFalse(scan("00A1B2C3", scanId).has("order"))
            assertEquals(orderId, sync("position" to "ABIERTA", "ack_id" to orderId)["ack_id"].asString)
            val events = call("GET", "dashboard", resident).getAsJsonArray("events")
            assertEquals("CONFIRMADA", events[0].asJsonObject["order_state"].asString)
            assertEquals(0, call("GET", "dashboard", otherAdmin).getAsJsonArray("events").size())

            for (state in listOf("PERDIDO", "BLOQUEADO", "INACTIVO")) {
                call("PUT", "credentials/$credentialId", admin, mapOf("state" to state))
                val denied = scan("00A1B2C3")
                assertEquals("DENEGADO", denied["scan_result"].asString)
                assertFalse(denied.has("order"))
            }
            val unknown = scan("DEADBEEF")
            assertEquals("DENEGADO", unknown["scan_result"].asString)
            assertTrue(db.transaction {
                it.one("SELECT id FROM access_event WHERE uid = 'DEADBEEF' AND department_id IS NULL") != null
            })
            assertFalse(call("GET", "dashboard", resident).toString().contains("DEADBEEF"))

            val review = call("POST", "requests", resident, mapOf("kind" to "REVISION", "request_id" to UUID.randomUUID()))
            val reviewId = review["id"].asString
            call("POST", "events/$reviewId/decision", otherAdmin, mapOf("allow" to true), 404)
            call("POST", "events/$reviewId/decision", admin, mapOf("allow" to false))
            assertEquals("DENEGAR", sync().getAsJsonObject("order")["position"].asString)
            sync("ack_id" to reviewId)

            val digital = mapOf("kind" to "DIGITAL", "request_id" to UUID.randomUUID())
            val requests = List(2) {
                CompletableFuture.supplyAsync { call("POST", "requests", resident, digital)["id"].asString }
            }
            val ids = requests.map { it.get(10, TimeUnit.SECONDS) }
            val event = ids.first()
            assertEquals(listOf(event, event), ids)
            val devicePolls = List(2) { CompletableFuture.supplyAsync { sync() } }
            val deliveries = devicePolls.map { it.get(10, TimeUnit.SECONDS) }.mapNotNull { it.getAsJsonObject("order") }
            assertEquals(listOf(event), deliveries.map { it["id"].asString })
            assertFalse(sync("ack_id" to event).has("order"))
            assertEquals(1L, db.transaction {
                it.one("SELECT COUNT(*) AS total FROM barrier_order WHERE id = ?", event)!!.long("total")
            })
            val digitalEvent = call("GET", "dashboard", resident).getAsJsonArray("events")
                .first { it.asJsonObject["id"].asString == event }.asJsonObject
            assertEquals("CONFIRMADA", digitalEvent["order_state"].asString)

            val manual = mapOf("kind" to "CERRAR", "request_id" to UUID.randomUUID())
            call("POST", "requests", resident, manual, 403)
            val manualId = call("POST", "requests", admin, manual)["id"].asString
            assertEquals("CERRADA", sync().getAsJsonObject("order")["position"].asString)
            sync("ack_id" to manualId)

            call("PUT", "credentials/$credentialId", admin, mapOf("state" to "ACTIVO"))
            call("PUT", "users/$residentId", admin, mapOf("active" to false))
            assertEquals("DENEGADO", scan("00A1B2C3")["scan_result"].asString)
            call("GET", "dashboard", resident, status = 401)
            assertTrue(call("GET", "dashboard", admin).toString().contains("USUARIO_INACTIVO"))
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
