package com.example.arduinillo

import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal class ApiFailure(val status: Int, message: String) : Exception(message)

internal class AccessApi(address: String) {
    private val base = address.trim().trimEnd('/')
    var token: String? = null

    init {
        val uri = Uri.parse(base)
        val localDebug = BuildConfig.DEBUG && uri.scheme == "http" &&
                uri.host in setOf("127.0.0.1", "localhost", "10.0.2.2", "174.129.239.46")
        require((uri.scheme == "https" || localDebug) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.path.isNullOrEmpty()) { "Introduce la dirección HTTPS, sin rutas. Ejemplo https://iot.ejemplo.cl" }
    }

    fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = URL("$base/api/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 3500
            connection.readTimeout = 4500
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val error = runCatching { JSONObject(response).getString("error") }.getOrNull()
                throw ApiFailure(status, error ?: "La API respondió HTTP $status")
            }
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    fun action(path: String, body: JSONObject): JSONObject = try {
        call("POST", path, body)
    } catch (_: IOException) {
        call("POST", path, body)
    }
}

internal fun payload(vararg pairs: Pair<String, Any>): JSONObject = JSONObject().apply {
    for ((name, value) in pairs) put(name, value)
}

internal fun JSONObject.items(key: String): List<JSONObject> = getJSONArray(key).let { array ->
    List(array.length()) { array.getJSONObject(it) }
}

internal fun JSONObject.label(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback)
