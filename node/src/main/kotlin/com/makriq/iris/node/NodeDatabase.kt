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
    val pinned: Boolean = false,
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
    val source: String = "icsee",
    val confidence: Double = 0.0,
    val metadataJson: String = "",
)

data class LocalDetectionRow(
    val id: String,
    val serial: String,
    val timeText: String,
    val epochMs: Long,
    val mode: String,
    val lens: String,
    val confidence: Double,
    val boxCount: Int,
    val boxesJson: String,
    val imagePath: String,
    val matchedIcseeEventId: String? = null,
    val eventId: String? = null,
)

data class DetectionComparisonCounts(
    val icseeEvents: Int,
    val localDetections: Int,
    val matchedIcsee: Int,
    val localOnly: Int,
    val icseeOnly: Int,
)

data class StorageStats(
    val recordingCount: Int,
    val totalRecordingBytes: Long,
    val pinnedRecordingCount: Int = 0,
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
                    sd_file_name TEXT NOT NULL DEFAULT '',
                    pinned INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent(),
            )
            // Safe schema migration for existing v1.2.x databases
            runCatching {
                st.execute("ALTER TABLE recordings ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0;")
            }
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
                    image_path TEXT NOT NULL DEFAULT '',
                    source TEXT NOT NULL DEFAULT 'icsee',
                    confidence REAL NOT NULL DEFAULT 0.0,
                    metadata_json TEXT NOT NULL DEFAULT ''
                );
                """.trimIndent(),
            )
            // Safe schema migrations for existing v1.2/v1.3/v1.4/v1.5 databases
            runCatching {
                st.execute("ALTER TABLE events ADD COLUMN source TEXT NOT NULL DEFAULT 'icsee';")
            }
            runCatching {
                st.execute("ALTER TABLE events ADD COLUMN confidence REAL NOT NULL DEFAULT 0.0;")
            }
            runCatching {
                st.execute("ALTER TABLE events ADD COLUMN metadata_json TEXT NOT NULL DEFAULT '';")
            }
            st.execute(
                "CREATE INDEX IF NOT EXISTS idx_events_serial_time ON events(serial, epoch_ms DESC);",
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS local_detections (
                    id TEXT PRIMARY KEY,
                    serial TEXT NOT NULL,
                    time_text TEXT NOT NULL,
                    epoch_ms INTEGER NOT NULL,
                    mode TEXT NOT NULL,
                    lens TEXT NOT NULL,
                    confidence REAL NOT NULL,
                    box_count INTEGER NOT NULL,
                    boxes_json TEXT NOT NULL DEFAULT '[]',
                    image_path TEXT NOT NULL DEFAULT '',
                    matched_icsee_event_id TEXT,
                    event_id TEXT
                );
                """.trimIndent(),
            )
            st.execute(
                "CREATE INDEX IF NOT EXISTS idx_local_det_serial_time ON local_detections(serial, epoch_ms DESC);",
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
                duration_seconds, size_bytes, trigger_kind, source, file_path, sd_file_name, pinned
            ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
            ps.setInt(12, if (row.pinned) 1 else 0)
            ps.executeUpdate()
        }
    }

    fun setRecordingPinned(id: String, pinned: Boolean): Boolean = synchronized(lock) {
        conn.prepareStatement("UPDATE recordings SET pinned = ? WHERE id = ?").use { ps ->
            ps.setInt(1, if (pinned) 1 else 0)
            ps.setString(2, id)
            ps.executeUpdate() > 0
        }
    }

    fun listRecordingsInRange(
        serial: String,
        fromEpochMs: Long,
        toEpochMs: Long,
        pinnedOnly: Boolean = false,
    ): List<RecordingRow> = synchronized(lock) {
        val sql = if (pinnedOnly) {
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name, pinned
            FROM recordings
            WHERE serial = ? AND pinned = 1
            ORDER BY start_epoch_ms DESC
            """.trimIndent()
        } else {
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name, pinned
            FROM recordings
            WHERE serial = ? AND start_epoch_ms >= ? AND start_epoch_ms <= ?
            ORDER BY start_epoch_ms DESC
            """.trimIndent()
        }
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, serial)
            if (!pinnedOnly) {
                ps.setLong(2, fromEpochMs)
                ps.setLong(3, toEpochMs)
            }
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toRecordingRow()) }
            }
        }
    }

    fun listRecordingTimestamps(serial: String): List<Pair<Long, Boolean>> = synchronized(lock) {
        conn.prepareStatement(
            "SELECT start_epoch_ms, pinned FROM recordings WHERE serial = ? ORDER BY start_epoch_ms DESC",
        ).use { ps ->
            ps.setString(1, serial)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(rs.getLong(1) to (rs.getInt(2) != 0))
                    }
                }
            }
        }
    }

    fun findRecordingCovering(
        serial: String,
        targetEpochMs: Long,
        toleranceMs: Long = 15_000L,
    ): RecordingRow? = synchronized(lock) {
        // Search recordings that started within 1 hour before target and up to tolerance after target.
        conn.prepareStatement(
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name, pinned
            FROM recordings
            WHERE serial = ? AND start_epoch_ms >= ? AND start_epoch_ms <= ?
            ORDER BY start_epoch_ms DESC
            LIMIT 20
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serial)
            ps.setLong(2, targetEpochMs - 3_600_000L)
            ps.setLong(3, targetEpochMs + toleranceMs)
            ps.executeQuery().use { rs ->
                val candidates = buildList { while (rs.next()) add(rs.toRecordingRow()) }
                candidates.firstOrNull { row ->
                    val endMs = row.startEpochMs + row.durationSeconds.coerceAtLeast(1) * 1_000L
                    targetEpochMs in (row.startEpochMs - 3_000L)..(endMs + 3_000L)
                } ?: candidates.firstOrNull { row ->
                    val endMs = row.startEpochMs + row.durationSeconds.coerceAtLeast(1) * 1_000L
                    targetEpochMs in (row.startEpochMs - toleranceMs)..(endMs + toleranceMs)
                }
            }
        }
    }

    fun getRecording(id: String): RecordingRow? = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name, pinned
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

    /** Returns oldest UNPINNED recordings eligible for retention cleanup. */
    fun listOldestRecordings(limit: Int = 500): List<RecordingRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, start_time, end_time, start_epoch_ms, duration_seconds,
                   size_bytes, trigger_kind, source, file_path, sd_file_name, pinned
            FROM recordings WHERE pinned = 0 ORDER BY start_epoch_ms ASC LIMIT ?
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
            st.executeQuery(
                "SELECT COUNT(*), COALESCE(SUM(size_bytes), 0), COALESCE(SUM(CASE WHEN pinned != 0 THEN 1 ELSE 0 END), 0) FROM recordings",
            ).use { rs ->
                if (rs.next()) StorageStats(rs.getInt(1), rs.getLong(2), rs.getInt(3)) else StorageStats(0, 0L, 0)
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
            INSERT OR REPLACE INTO events(
                id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path,
                source, confidence, metadata_json
            )
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
            ps.setString(9, row.source)
            ps.setDouble(10, row.confidence)
            ps.setString(11, row.metadataJson)
            ps.executeUpdate()
        }
        !existed
    }

    fun listEvents(serial: String, limit: Int = 80): List<EventRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path,
                   source, confidence, metadata_json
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

    fun listEventsSince(sinceEpochMs: Long, limit: Int = 50): List<EventRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path,
                   source, confidence, metadata_json
            FROM events WHERE epoch_ms > ? ORDER BY epoch_ms ASC LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, sinceEpochMs)
            ps.setInt(2, limit.coerceIn(1, 200))
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toEventRow()) }
            }
        }
    }

    fun getEvent(id: String): EventRow? = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path,
                   source, confidence, metadata_json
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
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path,
                   source, confidence, metadata_json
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

    fun findNearestIcseeEvent(
        serial: String,
        targetEpochMs: Long,
        windowMs: Long = 30_000L,
    ): EventRow? = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, kind, raw_event, channel, image_path,
                   source, confidence, metadata_json
            FROM events
            WHERE serial = ? AND source = 'icsee' AND kind IN ('HUMAN', 'MOTION')
              AND epoch_ms BETWEEN ? AND ?
            ORDER BY ABS(epoch_ms - ?) ASC
            LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serial)
            ps.setLong(2, targetEpochMs - windowMs)
            ps.setLong(3, targetEpochMs + windowMs)
            ps.setLong(4, targetEpochMs)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toEventRow() else null }
        }
    }

    fun insertLocalDetection(row: LocalDetectionRow) = synchronized(lock) {
        conn.prepareStatement(
            """
            INSERT OR REPLACE INTO local_detections(
                id, serial, time_text, epoch_ms, mode, lens, confidence, box_count,
                boxes_json, image_path, matched_icsee_event_id, event_id
            )
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, row.id)
            ps.setString(2, row.serial)
            ps.setString(3, row.timeText)
            ps.setLong(4, row.epochMs)
            ps.setString(5, row.mode)
            ps.setString(6, row.lens)
            ps.setDouble(7, row.confidence)
            ps.setInt(8, row.boxCount)
            ps.setString(9, row.boxesJson)
            ps.setString(10, row.imagePath)
            ps.setString(11, row.matchedIcseeEventId)
            ps.setString(12, row.eventId)
            ps.executeUpdate()
        }
    }

    fun linkUnmatchedDetectionsToIcseeEvent(
        serial: String,
        icseeEventId: String,
        eventEpochMs: Long,
        windowMs: Long = 30_000L,
    ): Int = synchronized(lock) {
        conn.prepareStatement(
            """
            UPDATE local_detections
            SET matched_icsee_event_id = ?
            WHERE serial = ?
              AND matched_icsee_event_id IS NULL
              AND epoch_ms BETWEEN ? AND ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, icseeEventId)
            ps.setString(2, serial)
            ps.setLong(3, eventEpochMs - windowMs)
            ps.setLong(4, eventEpochMs + windowMs)
            ps.executeUpdate()
        }
    }

    fun listLocalDetections(serial: String, limit: Int = 80): List<LocalDetectionRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, mode, lens, confidence, box_count,
                   boxes_json, image_path, matched_icsee_event_id, event_id
            FROM local_detections WHERE serial = ? ORDER BY epoch_ms DESC LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serial)
            ps.setInt(2, limit.coerceIn(1, 500))
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toLocalDetectionRow()) }
            }
        }
    }

    fun getLocalDetection(id: String): LocalDetectionRow? = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, mode, lens, confidence, box_count,
                   boxes_json, image_path, matched_icsee_event_id, event_id
            FROM local_detections WHERE id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toLocalDetectionRow() else null }
        }
    }

    fun listLocalDetectionsOlderThan(cutoffEpochMs: Long, limit: Int = 500): List<LocalDetectionRow> = synchronized(lock) {
        conn.prepareStatement(
            """
            SELECT id, serial, time_text, epoch_ms, mode, lens, confidence, box_count,
                   boxes_json, image_path, matched_icsee_event_id, event_id
            FROM local_detections WHERE epoch_ms < ? ORDER BY epoch_ms ASC LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, cutoffEpochMs)
            ps.setInt(2, limit)
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(rs.toLocalDetectionRow()) }
            }
        }
    }

    fun deleteLocalDetection(id: String) = synchronized(lock) {
        conn.prepareStatement("DELETE FROM local_detections WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
    }

    fun detectionComparisonCounts(
        serial: String,
        sinceEpochMs: Long,
        matchWindowMs: Long = 30_000L,
    ): DetectionComparisonCounts = synchronized(lock) {
        val icseeTimes = conn.prepareStatement(
            """
            SELECT epoch_ms FROM events
            WHERE serial = ? AND source = 'icsee' AND kind IN ('HUMAN', 'MOTION') AND epoch_ms >= ?
            ORDER BY epoch_ms ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serial)
            ps.setLong(2, sinceEpochMs)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
        }
        val localTimes = conn.prepareStatement(
            """
            SELECT epoch_ms FROM local_detections
            WHERE serial = ? AND epoch_ms >= ?
            ORDER BY epoch_ms ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serial)
            ps.setLong(2, sinceEpochMs)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
        }
        val matchedIcsee = icseeTimes.count { itMs ->
            localTimes.any { lt -> kotlin.math.abs(lt - itMs) <= matchWindowMs }
        }
        val matchedLocal = localTimes.count { lt ->
            icseeTimes.any { itMs -> kotlin.math.abs(lt - itMs) <= matchWindowMs }
        }
        DetectionComparisonCounts(
            icseeEvents = icseeTimes.size,
            localDetections = localTimes.size,
            matchedIcsee = matchedIcsee,
            localOnly = (localTimes.size - matchedLocal).coerceAtLeast(0),
            icseeOnly = (icseeTimes.size - matchedIcsee).coerceAtLeast(0),
        )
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
        pinned = getInt(12) != 0,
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
        source = getString(9) ?: "icsee",
        confidence = getDouble(10),
        metadataJson = getString(11) ?: "",
    )

    private fun java.sql.ResultSet.toLocalDetectionRow() = LocalDetectionRow(
        id = getString(1),
        serial = getString(2),
        timeText = getString(3),
        epochMs = getLong(4),
        mode = getString(5),
        lens = getString(6),
        confidence = getDouble(7),
        boxCount = getInt(8),
        boxesJson = getString(9) ?: "[]",
        imagePath = getString(10) ?: "",
        matchedIcseeEventId = getString(11),
        eventId = getString(12),
    )

    companion object {
        private val RANDOM = SecureRandom()

        fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .toHex()
    }
}
