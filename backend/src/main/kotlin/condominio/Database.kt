package condominio

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Statement
import java.util.UUID

internal class Database(private val settings: Map<String, String>) {
    private fun connect(): Connection = DriverManager.getConnection(
        settings.getValue("DB_URL"), settings.getValue("DB_USER"), settings.getValue("DB_PASSWORD")
    )

    fun <T> transaction(block: (Connection) -> T): T = connect().use { connection ->
        connection.transactionIsolation = Connection.TRANSACTION_READ_COMMITTED
        connection.autoCommit = false
        try {
            val result = block(connection)
            connection.commit()
            result
        } catch (failure: Exception) {
            connection.rollback()
            throw failure
        }
    }

    fun migrate() = connect().use { db ->
        // MySQL DDL commits implicitly. The lock lasts until this connection closes.
        val lock = db.one("SELECT GET_LOCK(SHA2(CONCAT('arduinillo:', DATABASE()), 256), 30) AS acquired")
        check((lock?.get("acquired") as? Number)?.toInt() == 1) {
            "No se pudo bloquear el esquema de MySQL para inicializarlo"
        }
        val migrationTable = db.one(
            """SELECT 1 FROM information_schema.tables
                WHERE table_schema = DATABASE() AND table_name = 'schema_migration'"""
        )
        if (migrationTable != null && db.one("SELECT version FROM schema_migration WHERE version = 1") != null) {
            return@use
        }
        val sql = checkNotNull(javaClass.getResourceAsStream("/db/001_initial.sql"))
            .bufferedReader().use { it.readText() }
        db.createStatement().use { statement ->
            sql.split(';').map(String::trim).filter(String::isNotEmpty).forEach { statement.execute(it) }
        }
    }
}

internal fun loadSettings(): Map<String, String> {
    val file = listOf(Path.of(".env"), Path.of("backend", ".env")).firstOrNull(Files::exists)
    val local = mutableMapOf<String, String>()
    file?.let(Files::readAllLines)?.forEach { original ->
        val line = original.trim()
        if (line.isNotEmpty() && !line.startsWith("#")) {
            val (key, value) = line.split("=", limit = 2)
            local[key.trim()] = value.trim()
        }
    }
    return local + System.getenv()
}

internal typealias Row = Map<String, Any?>

private fun PreparedStatement.bind(values: Array<out Any?>) {
    values.forEachIndexed { index, value ->
        setObject(index + 1, if (value is UUID) value.toString() else value)
    }
}

internal fun Connection.insertId(sql: String, vararg values: Any?): Long =
    prepareStatement(sql, Statement.RETURN_GENERATED_KEYS).use { statement ->
        statement.bind(values)
        statement.executeUpdate()
        statement.generatedKeys.use { keys ->
            check(keys.next()) { "MySQL no devolvió el identificador de la fila" }
            keys.getLong(1)
        }
    }


internal fun Connection.update(sql: String, vararg values: Any?): Int =
    prepareStatement(sql).use { statement ->
        statement.bind(values)
        statement.executeUpdate()
    }

internal fun Connection.rows(sql: String, vararg values: Any?): List<Row> =
    prepareStatement(sql).use { statement ->
        statement.bind(values)
        statement.executeQuery().use { result ->
            buildList { while (result.next()) add(result.row()) }
        }
    }

internal fun Connection.one(sql: String, vararg values: Any?): Row? = rows(sql, *values).firstOrNull()

private val booleanColumns = setOf("active", "admin", "owner_active")

private fun ResultSet.row(): Row = buildMap {
    for (index in 1..metaData.columnCount) {
        val label = metaData.getColumnLabel(index)
        val value = getObject(index)
        // Connector/J can expose MySQL boolean expressions as numbers.
        put(label, if (value != null && label in booleanColumns) getBoolean(index) else value)
    }
}

internal fun Row.long(key: String): Long = (getValue(key) as Number).toLong()
internal fun Row.string(key: String): String = getValue(key) as String
