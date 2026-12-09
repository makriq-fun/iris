package com.makriq.iris.node

import com.makriq.iris.protocol.toHex
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.util.Base64

data class TokenRecord(
    val name: String,
    val createdAtEpochMs: Long,
    val lastSeenAtEpochMs: Long,
)

data class RecordingRow(
    val id: String,
    val serial: String,
    val startTime: String,
    val endTime: String,
    val startEpochMs: Long,
    val durationSeconds: Int,
    val sizeBytes: Long,
    val triggerKind: String,
    val source: String,
    val filePath: String,
    val sdFileName: String,
)

data class EventRow(
    val id: String,
    val serial: String,
    val timeText: String,
    val epochMs: Long,
    val kind: String,
    val rawEvent: String,
    val channel: Int,
    val imagePath: String,
)

data class StorageStats(
    val recordingCount: Int,
    val totalRecordingBytes: Long,
)

/**
 * Thread-safe SQLite store (WAL mode) for named access tokens, recorded MP4 index,
 * and archived PMS alarm events.
 *
 * Because tokens live in SQLite with WAL enabled, CLI commands (`iris-node access add/revoke`)
 * take effect immediately without restarting the running server container.
 */
class NodeDatabase(dbFile: File) : Closeable {

    private val lock = Any()
    private val conn: Connection

    init {
        dbFile.parentFile?.mkdirs()
        conn = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL;")
            st.execute("PRAGMA busy_timeout=5000;")
            st.execute("PRAGMA synchronous=NORMAL;")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS access_tokens (
                    name TEXT PRIMARY KEY,
                    token_hash TEXT UNIQUE NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_seen_at INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent(),
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS recordings (
                    id TEXT PRIMARY KEY,
                    serial TEXT NOT NULL,
                    start_time TEXT NOT NULL,
                    end_time TEXT NOT NULL,
                    start_epoch_ms INTEGER NOT NULL,
                    duration_seconds INTEGER NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    trigger_kind TEXT NOT NULL,
                    source TEXT NOT NULL,
                    file_path TEXT NOT NULL,
                    sd_file_name TEXT NOT NULL DEFAULT ''
                );
                """.trimIndent(),
            )
            st.execute(
                "CREATE INDEX IF NOT EXISTS idx_recordings_serial_time ON recordings(serial, start_epoch_ms DESC);",
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS events (
                    id TEXT PRIMARY KEY,
                    serial TEXT NOT NULL,
                    time_text TEXT NOT NULL,
                    epoch_ms INTEGER NOT NULL,
                    kind TEXT NOT NULL,
                    raw_event TEXT NOT NULL,
                    channel INTEGER NOT NULL DEFAULT 0,
                    image_path TEXT NOT NULL DEFAULT ''
                );
                """.trimIndent(),
            )
            st.execute(
                "CREATE INDEX IF NOT EXISTS idx_events_serial_time ON events(serial, epoch_ms DESC);",
            )
        }
    }

    /** Creates a new named token and returns the raw secret (shown once). */
    fun createToken(name: String, nowMs: Long = System.currentTimeMillis()): String {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty() && cleanName.length <= 64) {
            "Token name must be 1..64 characters"
        }
        val rawBytes = ByteArray(24).also { RANDOM.nextBytes(it) }
        val secret = "iris_" + Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes)
        val hash = sha256Hex(secret)
        synchronized(lock) {
            conn.prepareStatement(
                "INSERT INTO access_tokens(name, token_hash, created_at, last_seen_at) VALUES(?, ?, ?, 0)",
            ).use { ps ->
                ps.setString(1, cleanName)
                ps.setString(2, hash)
                ps.setLong(3, nowMs)
                ps.executeUpdate()
            }
        }
        return secret
    }

    fun verifyToken(rawToken: String, touchNowMs: Long = System.currentTimeMillis()): TokenRecord? {
        if (rawToken.isBlank()) return null
        val hash = sha256Hex(rawToken.trim())
        synchronized(lock) {
            val found = conn.prepareStatement(
                "SELECT name, created_at, last_seen_at FROM access_tokens WHERE token_hash = ?",
            ).use { ps ->
                ps.setString(1, hash)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else TokenRecord(
                        name = rs.getString(1),
                        createdAtEpochMs = rs.getLong(2),
                        lastSeenAtEpochMs = rs.getLong(3),
                    )
                }
            } ?: return null

            if (touchNowMs - found.lastSeenAtEpochMs >= 30_000L) {
                conn.prepareStatement("UPDATE access_tokens SET last_seen_at = ? WHERE name = ?").use { ps ->
                    ps.setLong(1, touchNowMs)
                    ps.setString(2, found.name)
                    ps.executeUpdate()
                }
            }
            return found
        }
    }

    fun isTokenNameActive(name: String): Boolean = synchronized(lock) {
        conn.prepareStatement("SELECT 1 FROM access_tokens WHERE name = ?").use { ps ->
            ps.setString(1, name)
            ps.executeQuery().use { it.next() }
        }
    }

    fun listTokens(): List<TokenRecord> = synchronized(lock) {
        conn.prepareStatement(
            "SELECT name, created_at, last_seen_at FROM access_tokens ORDER BY created_at ASC",
        ).use { ps ->
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            TokenRecord(
                                name = rs.getString(1),
                                createdAtEpochMs = rs.getLong(2),
                                lastSeenAtEpochMs = rs.getLong(3),
                            ),
                        )
                    }
                }
            }
        }
    }

    fun revokeToken(name: String): Boolean = synchronized(lock) {
        conn.prepareStatement("DELETE FROM access_tokens WHERE name = ?").use { ps ->
            ps.setString(1, name.trim())
            ps.executeUpdate() > 0
        }
    }

    fun insertRecording(row: RecordingRow) = synchronized(lock) {
        conn.prepareStatement(
            """
            INSERT OR REPLACE INTO recordings(
                id, serial, start_time, end_time, start_epoch_ms,
                duration_seconds, size_bytes, trigger_kind, source, file_path, sd_file_name
            ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, row.id)
            ps.setString(2, row.serial)
            ps.setString(3, row.startTime)
            ps.setString(4, row.endTime)
            ps.setLong(5, row.startEpochMs)
            ps.setInt(6, row.durationSeconds)
            ps.setLong(7, row.sizeBytes)
            ps.setString(8, row.triggerKind)
            ps.setString(9, row.source)
            ps.setString(10, row.filePath)
            ps.setString(11, row.sdFileName)
            ps.executeUpdate()
        }
    }

    fun listRecordingsInRange(serial: String, fromEpochMs: Long, toEpochMs: Long): List<RecordingRow> =
        synchronized(lock) {
            conn.prepareStatement(
                """
                SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                       size_bytes, trigger_kind, source, file_path, sd_file_name
                FROM recordings
                WHERE serial = ? AND start_epoch_ms >= ? AND start_epoch_ms <= ?
                ORDER BY start_epoch_ms DESC
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, serial)
                ps.setLong(2, fromEpochMs)
                ps.setLong(3, toEpochMs)
                ps.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.toRecordingRow()) }
                }
            }
        }

    fun getRecording(id: String): RecordingRow? = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name
            FROM recordings WHERE id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toRecordingRow() else null }
        }
    }

    fun hasSdRecording(serial: String, sdFileName: String): Boolean = synchronized(lock) {
        if (sdFileName.isBlank()) return@synchronized false
        conn.prepareStatement(
            "SELECT 1 FROM recordings WHERE serial = ? AND sd_file_name = ? LIMIT 1",
        ).use { ps ->
            ps.setString(1, serial)
            ps.setString(2, sdFileName)
            ps.executeQuery().use { it.next() }
        }
    }

    fun listOldestRecordings(limit: Int = 500): List<RecordingRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name
            FROM recordings ORDER BY start_epoch_ms ASC LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setInt(1, limit)
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toRecordingRow()) }
            }
        }
    }

    fun deleteRecording(id: String) = synchronized(lock) {
        conn.prepareStatement("DELETE FROM recordings WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
    }

    fun storageStats(): StorageStats = synchronized(lock) {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*), COALESCE(SUM(size_bytes), 0) FROM recordings").use { rs ->
                if (rs.next()) StorageStats(rs.getInt(1), rs.getLong(2)) else StorageStats(0, 0L)
            }
        }
    }

    fun upsertEvent(row: EventRow): Boolean = synchronized(lock) {
        val existed = conn.prepareStatement("SELECT 1 FROM events WHERE id = ?").use { ps ->
            ps.setString(1, row.id)
            ps.executeQuery().use { it.next() }
        }
        conn.prepareStatement(
            """
            INSERT OR REPLACE INTO events(id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, row.id)
            ps.setString(2, row.serial)
            ps.setString(3, row.timeText)
            ps.setLong(4, row.epochMs)
            ps.setString(5, row.kind)
            ps.setString(6, row.rawEvent)
            ps.setInt(7, row.channel)
            ps.setString(8, row.imagePath)
            ps.executeUpdate()
        }
        !existed
    }

    fun listEvents(serial: String, limit: Int = 80): List<EventRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path
            FROM events WHERE serial = ? ORDER BY epoch_ms DESC LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serial)
            ps.setInt(2, limit.coerceIn(1, 500))
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toEventRow()) }
            }
        }
    }

    fun getEvent(id: String): EventRow? = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path
            FROM events WHERE id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toEventRow() else null }
        }
    }

    fun listEventsOlderThan(cutoffEpochMs: Long, limit: Int = 500): List<EventRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path
            FROM events WHERE epoch_ms < ? ORDER BY epoch_ms ASC LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, cutoffEpochMs)
            ps.setInt(2, limit)
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toEventRow()) }
            }
        }
    }

    fun deleteEvent(id: String) = synchronized(lock) {
        conn.prepareStatement("DELETE FROM events WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
    }

    override fun close() {
        synchronized(lock) { runCatching { conn.close() } }
    }

    private fun java.sql.ResultSet.toRecordingRow() = RecordingRow(
        id = getString(1),
        serial = getString(2),
        startTime = getString(3),
        endTime = getString(4),
        startEpochMs = getLong(5),
        durationSeconds = getInt(6),
        sizeBytes = getLong(7),
        triggerKind = getString(8),
        source = getString(9),
        filePath = getString(10),
        sdFileName = getString(11),
    )

    private fun java.sql.ResultSet.toEventRow() = EventRow(
        id = getString(1),
        serial = getString(2),
        timeText = getString(3),
        epochMs = getLong(4),
        kind = getString(5),
        rawEvent = getString(6),
        channel = getInt(7),
        imagePath = getString(8),
    )

    companion object {
        private val RANDOM = SecureRandom()

        fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .toHex()
    }
}
