package condominio

import com.google.gson.JsonObject
import java.util.Locale
import java.util.UUID

internal class ApiError(val status: Int, message: String) : RuntimeException(message)

internal fun requireApi(condition: Boolean, status: Int = 400, message: String) {
    if (!condition) throw ApiError(status, message)
}

internal fun JsonObject.text(name: String, max: Int = 120, optional: Boolean = false): String? {
    val value = get(name)
    if (optional && (value == null || value.isJsonNull)) return null
    if (value?.isJsonPrimitive != true || !value.asJsonPrimitive.isString) {
        throw ApiError(400, "Campo inválido: $name")
    }
    return value.asString.also {
        requireApi(it.isNotBlank() && it.length <= max && Char(0) !in it, message = "Campo inválido: $name")
    }
}

internal fun JsonObject.required(name: String, max: Int = 120): String = checkNotNull(text(name, max))

internal fun JsonObject.number(name: String): Long {
    val value = get(name)
    if (value?.isJsonPrimitive != true || !value.asJsonPrimitive.isNumber) {
        throw ApiError(400, "Campo inválido: $name")
    }
    return value.asString.toLongOrNull() ?: throw ApiError(400, "Campo inválido: $name")
}

internal fun JsonObject.flag(name: String): Boolean? {
    val value = get(name) ?: return null
    requireApi(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean, message = "Campo inválido: $name")
    return value.asBoolean
}

internal fun uuid(value: String): UUID {
    val parsed = runCatching { UUID.fromString(value) }.getOrNull()
    return parsed?.takeIf { it.toString().equals(value, ignoreCase = true) }
        ?: throw ApiError(400, "Identificador inválido")
}

internal fun normalizeUid(value: String): String {
    val uid = value.trim().filterNot { it == ' ' || it == ':' || it == '-' }.uppercase(Locale.ROOT)
    requireApi(uid.length in setOf(8, 14, 20) && uid.matches(Regex("[0-9A-F]+")), message = "UID RFID inválido")
    return uid
}

internal fun loginName(value: String): String {
    val username = value.trim().lowercase(Locale.ROOT)
    requireApi(username.matches(Regex("[a-z0-9_.@+-]{3,64}")), message = "Usuario inválido")
    return username
}

internal fun validatedPassword(value: String): String {
    requireApi(value.length >= 10, message = "La clave debe tener al menos 10 caracteres")
    return value
}
