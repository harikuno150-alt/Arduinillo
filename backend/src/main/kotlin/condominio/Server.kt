package condominio

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.sql.SQLException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

private val gson = Gson()
private val loginSlots = Semaphore(4)

fun main(args: Array<String>) {
    val settings = loadSettings()
    val database = Database(settings)
    database.migrate()
    if (args.firstOrNull() == "seed") {
        database.seed(settings)
        println("Datos de demostración cargados.")
        return
    }

    val port = settings["PORT"]?.toInt() ?: 8080
    val server = createServer(database, port, Executors.newFixedThreadPool(12))
    server.start()
    println("API disponible en 127.0.0.1:$port")
}

internal fun createServer(database: Database, port: Int, executor: Executor): HttpServer {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 64)
    server.executor = executor
    server.createContext("/api/") { request ->
        try {
            val result = route(request, database)
            request.reply(200, result)
        } catch (error: ApiError) {
            request.reply(error.status, mapOf("error" to error.message))
        } catch (_: JsonParseException) {
            request.reply(400, mapOf("error" to "JSON inválido"))
        } catch (error: SQLException) {
            if (error.errorCode == 1062) {
                request.reply(409, mapOf("error" to "El usuario o UID ya está registrado"))
            } else {
                System.err.println("Error MySQL: ${error.sqlState}")
                request.reply(503, mapOf("error" to "Base de datos temporalmente no disponible"))
            }
        } catch (error: Exception) {
            System.err.println("Error de solicitud: ${error.javaClass.simpleName}")
            request.reply(500, mapOf("error" to "Error interno"))
        } finally {
            request.close()
        }
    }
    return server
}

private fun route(request: HttpExchange, database: Database): Any {
    val route = request.requestURI.path.removeSuffix("/")
    val method = request.requestMethod
    val now = System.currentTimeMillis()
    if (route == "/api/health" && method == "GET") {
        return database.transaction { it.one("SELECT 'ok' AS status")!! }
    }
    if (route == "/api/login" && method == "POST") {
        requireApi(loginSlots.tryAcquire(), 429, "Demasiados intentos simultáneos")
        try {
            val payload = request.json()
            return database.transaction { it.login(payload, now) }
        } finally {
            loginSlots.release()
        }
    }
    if (route == "/api/device/sync" && method == "POST") {
        val payload = request.json()
        val key = request.authorization("Device")
        return database.transaction { it.syncDevice(key, payload) }
    }

    val token = request.authorization("Bearer")
    val body = if (method in setOf("POST", "PUT") && route != "/api/logout") request.json() else JsonObject()
    return database.transaction { db ->
        var member = db.member(token, now)
        if (method != "GET") {
            db.lockBarrier(member.barrier)
            member = db.member(token, System.currentTimeMillis())
        }
        when {
            route == "/api/logout" && method == "POST" -> {
                db.update("DELETE FROM session WHERE token_hash = ?", tokenHash(token))
                mapOf("ok" to true)
            }
            route == "/api/dashboard" && method == "GET" -> db.dashboard(member, now)
            route == "/api/requests" && method == "POST" -> db.requestAccess(member, body)
            route.startsWith("/api/events/") && route.endsWith("/decision") && method == "POST" -> {
                requireApi(member.admin, 403, "Permiso de administrador requerido")
                db.decide(member, uuid(route.removePrefix("/api/events/").removeSuffix("/decision")), body)
            }
            route == "/api/users" || route.startsWith("/api/users/") -> {
                requireApi(member.admin, 403, "Permiso de administrador requerido")
                when {
                    route == "/api/users" && method == "GET" -> mapOf("items" to db.people(member))
                    route == "/api/users" && method == "POST" -> db.addPerson(member, body)
                    route.startsWith("/api/users/") && method in setOf("PUT", "DELETE") ->
                        db.changePerson(member, route.id(), body, method == "DELETE")
                    else -> throw ApiError(405, "Método no permitido")
                }
            }
            route == "/api/credentials" || route.startsWith("/api/credentials/") -> {
                requireApi(member.admin, 403, "Permiso de administrador requerido")
                when {
                    route == "/api/credentials" && method == "GET" -> mapOf("items" to db.credentials(member))
                    route == "/api/credentials" && method == "POST" -> db.addCredential(member, body)
                    route.startsWith("/api/credentials/") && method == "PUT" ->
                        db.changeCredential(member, route.id(), body)
                    else -> throw ApiError(405, "Método no permitido")
                }
            }
            else -> throw ApiError(404, "Ruta no encontrada")
        }
    }
}

private fun String.id(): Long = substringAfterLast('/').toLongOrNull()
    ?: throw ApiError(400, "Identificador inválido")

private fun HttpExchange.authorization(scheme: String): String {
    val header = requestHeaders.getFirst("Authorization").orEmpty()
    val token = header.removePrefix("$scheme ")
    requireApi(token != header && token.matches(Regex("[0-9a-fA-F]{64}")), 401, "Credencial requerida")
    return token
}

private fun HttpExchange.json(): JsonObject {
    val mime = requestHeaders.getFirst("Content-Type")?.substringBefore(';')?.trim()
    requireApi(mime == "application/json", 415, "Se requiere application/json")
    val bytes = requestBody.readNBytes(8193)
    requireApi(bytes.size <= 8192, 413, "Solicitud demasiado grande")
    val json = JsonParser.parseString(bytes.toString(Charsets.UTF_8))
    requireApi(json.isJsonObject, message = "Se requiere un objeto JSON")
    return json.asJsonObject
}

private fun HttpExchange.reply(status: Int, value: Any) {
    val bytes = gson.toJson(value).toByteArray(Charsets.UTF_8)
    responseHeaders.set("Content-Type", "application/json; charset=utf-8")
    responseHeaders.set("Cache-Control", "no-store")
    sendResponseHeaders(status, bytes.size.toLong())
    responseBody.use { it.write(bytes) }
}
