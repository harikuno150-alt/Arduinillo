package condominio

import com.google.gson.JsonObject
import java.sql.Connection
import java.util.UUID

private const val OPEN = "ABIERTA"
private const val CLOSE = "CERRADA"
private const val DENY = "DENEGAR"
private const val ORDER_MS = 20_000L
private const val RFID_ORDER_MS = 5_000L
private const val REVIEW_MS = 30_000L
private const val OFFLINE_MS = 8_000L

internal fun Connection.lockBarrier(id: String) {
    requireApi(one("SELECT id FROM barrier WHERE id = ? FOR UPDATE", id) != null, 404, "Barrera no encontrada")
}

internal fun Connection.dashboard(member: Member, now: Long): Map<String, Any?> {
    val barrier = one("SELECT id, position, last_seen FROM barrier WHERE id = ?", member.barrier)!!
    val lastSeen = (barrier["last_seen"] as? Number)?.toLong() ?: 0
    val events = rows(
        """SELECT e.id, e.source, e.actor_name, e.uid, e.reason, e.created_at, e.decided_by, e.expires_at,
            CASE WHEN e.result = 'PENDIENTE' AND e.expires_at <= ? THEN 'VENCIDO' ELSE e.result END AS result,
            CASE WHEN o.state IN ('EN_COLA', 'ENVIADA') AND o.expires_at <= ?
            THEN 'VENCIDA' ELSE o.state END AS order_state,
            o.position AS order_position, o.expires_at AS order_expires_at, o.confirmed_at
            FROM access_event e LEFT JOIN barrier_order o ON o.id = e.id
            WHERE e.department_id = ? ORDER BY e.created_at DESC, e.id DESC LIMIT 100""",
        now, now, member.department
    )
    return mapOf(
        "name" to member.name,
        "admin" to member.admin,
        "department" to one("SELECT name FROM department WHERE id = ?", member.department)!!["name"],
        "barrier" to (barrier + ("online" to (lastSeen > 0 && now - lastSeen <= OFFLINE_MS))),
        "events" to events
    )
}

private data class EventDraft(
    val request: UUID,
    val barrier: String,
    val source: String,
    val result: String,
    val department: Long? = null,
    val actor: Long? = null,
    val actorName: String? = null,
    val credential: Long? = null,
    val uid: String? = null,
    val reason: String? = null,
    val expires: Long? = null,
)

private fun Connection.createEvent(draft: EventDraft, now: Long): UUID {
    val id = UUID.randomUUID()
    update(
        """INSERT INTO access_event (id, request_id, barrier_id, department_id, actor_id, actor_name,
            credential_id, uid, source, result, reason, created_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        id, draft.request, draft.barrier, draft.department, draft.actor, draft.actorName,
        draft.credential, draft.uid, draft.source, draft.result, draft.reason, now, draft.expires
    )
    return id
}

private fun Connection.enqueue(id: UUID, position: String, expires: Long) {
    update("INSERT INTO barrier_order (id, position, state, expires_at) VALUES (?, ?, 'EN_COLA', ?)",
        id, position, expires)
}

internal fun Connection.requestAccess(member: Member, body: JsonObject): Row {
    val request = uuid(body.required("request_id", 36))
    val kind = body.required("kind", 10)
    requireApi(kind in setOf("DIGITAL", "REVISION", "ABRIR", "CERRAR"), message = "Solicitud inválida")
    val manual = kind == "ABRIR" || kind == "CERRAR"
    requireApi(!manual || member.admin, 403, "Permiso de administrador requerido")
    val source = if (manual) "MANUAL" else kind
    val existing = one(
        """SELECT e.id, e.source, o.position FROM access_event e LEFT JOIN barrier_order o ON o.id = e.id
            WHERE e.app_actor_id = ? AND e.request_id = ?""", member.id, request
    )
    val position = if (kind == "CERRAR") CLOSE else OPEN
    if (existing != null) {
        requireApi(existing["source"] == source && (!manual || existing["position"] == position),
            409, "El identificador ya pertenece a otra solicitud")
        return mapOf("id" to existing["id"])
    }
    val now = System.currentTimeMillis()
    val review = kind == "REVISION"
    val event = createEvent(EventDraft(
        request, member.barrier, source, if (review) "PENDIENTE" else "PERMITIDO",
        member.department, member.id, member.name, expires = if (review) now + REVIEW_MS else null
    ), now)
    if (!review) enqueue(event, position, now + ORDER_MS)
    return mapOf("id" to event)
}

internal fun Connection.decide(member: Member, id: UUID, body: JsonObject): Row {
    val allow = body.flag("allow") ?: throw ApiError(400, "Se requiere allow")
    val event = one(
        """SELECT e.result, e.expires_at, a.active AND NOT a.deleted AS active
            FROM access_event e JOIN account a ON a.id = e.actor_id
            WHERE e.department_id = ? AND e.id = ? AND e.source = 'REVISION'""", member.department, id
    ) ?: throw ApiError(404, "Intento del departamento no encontrado")
    val decision = if (allow) "PERMITIDO" else "DENEGADO"
    if (event["result"] == decision) return mapOf("id" to id)
    val now = System.currentTimeMillis()
    requireApi(event["result"] == "PENDIENTE" && event.long("expires_at") > now, 409, "Intento resuelto o vencido")
    requireApi(!allow || event["active"] == true, 409, "El residente ya no está activo")
    update("UPDATE access_event SET result = ?, decided_by = ? WHERE id = ?", decision, member.id, id)
    enqueue(id, if (allow) OPEN else DENY, now + ORDER_MS)
    return mapOf("id" to id)
}

private fun Connection.scan(barrier: String, body: JsonObject, now: Long): String? {
    val uid = body.text("uid", 40, optional = true)?.let(::normalizeUid) ?: return null
    val request = uuid(body.required("scan_id", 36))
    val existing = one(
        "SELECT uid, result FROM access_event WHERE rfid_barrier_id = ? AND request_id = ?",
        barrier, request
    )
    if (existing != null) {
        requireApi(existing["uid"] == uid, 409, "El identificador ya pertenece a otra lectura")
        return existing.string("result")
    }
    val credential = one(
        """SELECT c.id, c.state, c.owner_id, c.department_id, a.name, a.active AND NOT a.deleted AS active
            FROM credential c JOIN account a ON a.id = c.owner_id JOIN department d ON d.id = c.department_id
            WHERE c.uid = ? AND d.barrier_id = ?""", uid, barrier
    )
    val reason = when {
        credential == null -> "UID_SIN_ACCESO"
        credential["active"] != true -> "USUARIO_INACTIVO"
        credential["state"] != "ACTIVO" -> credential.string("state")
        else -> null
    }
    val result = if (reason == null) "PERMITIDO" else "DENEGADO"
    val id = createEvent(EventDraft(
        request, barrier, "RFID", result, credential?.long("department_id"),
        credential?.long("owner_id"), credential?.string("name"), credential?.long("id"), uid, reason
    ), now)
    if (reason == null) enqueue(id, OPEN, now + RFID_ORDER_MS)
    return result
}

private fun Connection.cancelRevokedOrders(barrier: String) {
    update(
        """UPDATE barrier_order o JOIN access_event e ON e.id = o.id
            LEFT JOIN account a ON a.id = e.actor_id LEFT JOIN credential c ON c.id = e.credential_id
            SET o.state = 'VENCIDA'
            WHERE e.barrier_id = ? AND o.state = 'EN_COLA' AND o.position = 'ABIERTA'
            AND (NOT a.active OR a.deleted OR (e.source = 'RFID' AND c.state <> 'ACTIVO'))""",
        barrier
    )
}

internal fun Connection.syncDevice(key: String, body: JsonObject): Map<String, Any?> {
    val barrier = body.required("reader_id", 40)
    val position = body.required("position", 10)
    requireApi(position in setOf(OPEN, CLOSE), message = "Posición inválida")
    val stored = one("SELECT id FROM barrier WHERE id = ? AND key_hash = ? FOR UPDATE", barrier, tokenHash(key))
    requireApi(stored != null, 401, "Dispositivo no autorizado")
    val now = System.currentTimeMillis()
    val ack = body.text("ack_id", 36, optional = true)?.let(::uuid)
    if (ack != null) {
        update(
            """UPDATE barrier_order o JOIN access_event e ON e.id = o.id
                SET o.state = 'CONFIRMADA', o.confirmed_at = ?
                WHERE o.id = ? AND e.barrier_id = ?
                AND o.state = 'ENVIADA'""", now, ack, barrier
        )
    }
    update("UPDATE barrier SET position = ?, last_seen = ? WHERE id = ?", position, now, barrier)
    update(
        """UPDATE barrier_order o JOIN access_event e ON e.id = o.id
            SET o.state = 'VENCIDA'
            WHERE e.barrier_id = ? AND o.state IN ('EN_COLA', 'ENVIADA')
            AND o.expires_at <= ?""", barrier, now
    )
    val scanResult = scan(barrier, body, now)
    cancelRevokedOrders(barrier)
    val inFlight = one(
        """SELECT o.id FROM barrier_order o JOIN access_event e ON e.id = o.id
            WHERE e.barrier_id = ? AND o.state = 'ENVIADA' LIMIT 1""", barrier
    )
    val order = if (inFlight == null && scanResult != "DENEGADO") one(
        """SELECT o.id, o.position, o.expires_at FROM barrier_order o JOIN access_event e ON e.id = o.id
            WHERE e.barrier_id = ? AND o.state = 'EN_COLA'
            ORDER BY e.created_at, e.id LIMIT 1""", barrier
    ) else null
    if (order != null) {
        update("UPDATE barrier_order SET state = 'ENVIADA' WHERE id = ?", order["id"])
    }
    return mapOf("scan_result" to scanResult, "order" to order, "ack_id" to ack)
}
