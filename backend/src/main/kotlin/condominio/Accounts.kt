package condominio

import com.google.gson.JsonObject
import java.sql.Connection

internal data class Member(
    val id: Long,
    val department: Long,
    val barrier: String,
    val admin: Boolean,
    val name: String,
)

private const val MEMBERSHIP = """
    FROM account a
    LEFT JOIN resident r ON r.account_id = a.id
    JOIN department d ON d.admin_id = a.id OR d.id = r.department_id
"""
private const val PROFILE = """
    SELECT a.id, a.name, d.id AS department, d.barrier_id, d.admin_id, d.name AS department_name
"""

internal fun Connection.member(token: String, now: Long): Member {
    val profile = one(
        "$PROFILE $MEMBERSHIP JOIN app_session s ON s.account_id = a.id " +
            "WHERE s.token_hash = ? AND s.expires_at > ? AND a.active AND NOT a.deleted",
        tokenHash(token), now
    ) ?: throw ApiError(401, "Sesión vencida o cuenta desactivada")
    val id = profile.long("id")
    return Member(id, profile.long("department"), profile.string("barrier_id"),
        id == profile.long("admin_id"), profile.string("name"))
}

internal fun Connection.login(body: JsonObject, now: Long): Row {
    val username = loginName(body.required("username", 64))
    val password = body.required("password", 128)
    val row = one(
        "SELECT a.id, a.password_hash $MEMBERSHIP WHERE a.username = ? AND a.active AND NOT a.deleted",
        username
    )
    val dummy = "00000000000000000000000000000000:" + "0".repeat(64)
    val correct = matchesPassword(password, row?.string("password_hash") ?: dummy)
    if (!correct || row == null) throw ApiError(401, "Usuario o clave incorrectos")
    val token = newToken()
    update("DELETE FROM app_session WHERE expires_at <= ?", now)
    update("INSERT INTO app_session VALUES (?, ?, ?)", tokenHash(token), row.long("id"), now + 8 * 3_600_000L)
    return mapOf("token" to token)
}

internal fun Connection.people(member: Member): List<Row> = rows(
    """SELECT a.id, a.username, a.name, a.active, (a.id = d.admin_id) AS admin
        $MEMBERSHIP WHERE NOT a.deleted AND d.id = ? ORDER BY a.name, a.id""",
    member.department
)

internal fun Connection.addPerson(member: Member, body: JsonObject): Row {
    val id = insertId(
        "INSERT INTO account (username, name, password_hash) VALUES (?, ?, ?)",
        loginName(body.required("username", 64)), body.required("name").trim(),
        passwordHash(validatedPassword(body.required("password", 128)))
    )
    update("INSERT INTO resident VALUES (?, ?)", id, member.department)
    return mapOf("id" to id)
}

internal fun Connection.changePerson(member: Member, id: Long, body: JsonObject, delete: Boolean): Row {
    val current = one(
        """SELECT a.name, a.active, a.password_hash FROM account a JOIN resident r ON r.account_id = a.id
            WHERE a.id = ? AND r.department_id = ? AND NOT a.deleted""", id, member.department
    ) ?: throw ApiError(404, "Operador del departamento no encontrado")
    if (delete) {
        update("UPDATE account SET deleted = TRUE, active = FALSE WHERE id = ?", id)
    } else {
        val active = body.flag("active") ?: (current.getValue("active") as Boolean)
        val name = body.text("name", optional = true)?.trim() ?: current.string("name")
        val password = body.text("password", 128, optional = true)
        val hash = password?.let { passwordHash(validatedPassword(it)) } ?: current.string("password_hash")
        update("UPDATE account SET name = ?, active = ?, password_hash = ? WHERE id = ?", name, active, hash, id)
    }
    if (delete || body.flag("active") == false || body.has("password")) {
        update("DELETE FROM app_session WHERE account_id = ?", id)
    }
    return mapOf("id" to id)
}

internal fun Connection.credentials(member: Member): List<Row> = rows(
    """SELECT c.id, c.uid, c.kind, c.state, c.owner_id, a.name AS owner_name,
        c.registered_by, a.active AND NOT a.deleted AS owner_active
        FROM credential c JOIN account a ON a.id = c.owner_id
        WHERE c.department_id = ? ORDER BY c.id DESC""", member.department
)

private fun JsonObject.credentialState(): String = required("state", 10).also {
    requireApi(it in setOf("ACTIVO", "INACTIVO", "PERDIDO", "BLOQUEADO"), message = "Estado inválido")
}

internal fun Connection.addCredential(member: Member, body: JsonObject): Row {
    val owner = body.number("owner_id")
    val validOwner = people(member).any { it.long("id") == owner }
    requireApi(validOwner, 404, "Titular del departamento no encontrado")
    val kind = body.required("kind", 10)
    requireApi(kind in setOf("TARJETA", "LLAVERO"), message = "Tipo de credencial inválido")
    val id = insertId(
        """INSERT INTO credential (uid, kind, state, department_id, owner_id, registered_by)
            VALUES (?, ?, ?, ?, ?, ?)""",
        normalizeUid(body.required("uid", 40)), kind, body.credentialState(), member.department, owner, member.id
    )
    return mapOf("id" to id)
}

internal fun Connection.changeCredential(member: Member, id: Long, body: JsonObject): Row {
    val count = update("UPDATE credential SET state = ? WHERE id = ? AND department_id = ?",
        body.credentialState(), id, member.department)
    requireApi(count == 1, 404, "Credencial del departamento no encontrada")
    return mapOf("id" to id)
}

internal fun Database.seed(settings: Map<String, String>) = transaction { db ->
    check(db.one("SELECT version FROM schema_migration WHERE version = 1 FOR UPDATE") != null) {
        "Inicializa el esquema antes de cargar los datos de demostración"
    }
    check(db.one("SELECT id FROM department LIMIT 1") == null) { "Los datos de demostración ya están cargados" }
    val key = settings.getValue("DEVICE_KEY")
    require(key.matches(Regex("[0-9a-fA-F]{64}"))) { "DEVICE_KEY requiere 64 caracteres hexadecimales" }
    db.update("INSERT INTO barrier (id, key_hash) VALUES ('entrada', ?)", tokenHash(key))
    fun addDepartment(department: String, suffix: String, residentName: String): Pair<Long, Long> {
        fun account(username: String, name: String, variable: String): Long = db.insertId(
            "INSERT INTO account (username, name, password_hash) VALUES (?, ?, ?)",
            username, name, passwordHash(validatedPassword(settings.getValue(variable)))
        )
        val admin = account("admin$suffix", "Administración $department", "SEED_ADMIN_PASSWORD")
        val id = db.insertId(
            "INSERT INTO department (name, admin_id, barrier_id) VALUES (?, ?, 'entrada')",
            department, admin
        )
        val resident = account(residentName.lowercase(), residentName, "SEED_OPERATOR_PASSWORD")
        db.update("INSERT INTO resident VALUES (?, ?)", resident, id)
        return id to resident
    }
    val (department, resident) = addDepartment("204", "204", "Ana")
    addDepartment("305", "305", "Diego")
    db.update(
        """INSERT INTO credential (uid, kind, state, department_id, owner_id, registered_by)
            SELECT '00A1B2C3', 'LLAVERO', 'ACTIVO', id, ?, admin_id FROM department WHERE id = ?""",
        resident, department
    )
}
