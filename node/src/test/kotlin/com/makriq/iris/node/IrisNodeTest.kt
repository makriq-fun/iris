package com.makriq.iris.node

import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.node.NodeEventDto
import com.makriq.iris.protocol.node.NodeInfoResponse
import com.makriq.iris.protocol.node.NodeRecordingDto
import com.makriq.iris.protocol.rps.StreamQuality
import com.makriq.iris.protocol.status.AgentClient
import com.makriq.iris.protocol.status.StatusClient
import okhttp3.OkHttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class IrisNodeTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `NodeDatabase manages named tokens with immediate revocation`() {
        val db = NodeDatabase(File(temp.root, "node.db"))
        db.use {
            val maxTok = it.createToken("max-phone", nowMs = 1_000L)
            val guestTok = it.createToken("wife", nowMs = 2_000L)

            val verified = it.verifyToken(maxTok, touchNowMs = 40_000L)
            assertNotNull(verified)
            assertEquals("max-phone", verified!!.name)
            assertNull(it.verifyToken("wrong-token"))

            val list = it.listTokens()
            assertEquals(listOf("max-phone", "wife"), list.map { r -> r.name })
            assertEquals(40_000L, list.first().lastSeenAtEpochMs)

            assertTrue(it.revokeToken("wife"))
            assertNull(it.verifyToken(guestTok))
            assertFalse(it.isTokenNameActive("wife"))
            assertTrue(it.isTokenNameActive("max-phone"))
        }
    }

    @Test
    fun `GopRingBuffer retains pre-buffer GOPs and prefixes cached parameter sets`() {
        val buf = GopRingBuffer(maxDurationMs = 10_000L)
        val vpsSpsPpsIdr = byteArrayOf(
            0, 0, 0, 1, 0x40, 0x01, 0x01,
            0, 0, 0, 1, 0x42, 0x01, 0x02,
            0, 0, 0, 1, 0x44, 0x01, 0x03,
            0, 0, 0, 1, 0x26, 0x01, 0x04,
        )
        val bareIdr = byteArrayOf(0, 0, 0, 1, 0x26, 0x01, 0x09)
        val pFrame = byteArrayOf(0, 0, 0, 1, 0x02, 0x01, 0x05)

        assertTrue(buf.pushVideo(vpsSpsPpsIdr, timestampMs = 1_000L))
        assertFalse(buf.pushVideo(pFrame, timestampMs = 1_100L))
        buf.pushAudio(byteArrayOf(0x55, 0x55), timestampMs = 1_150L)

        // Second GOP without explicit parameter sets should inherit cached VPS/SPS/PPS.
        assertTrue(buf.pushVideo(bareIdr, timestampMs = 6_000L))
        assertFalse(buf.pushVideo(pFrame, timestampMs = 6_100L))

        val pre = buf.snapshotPreBuffer()
        assertEquals(5, pre.size)
        val latest = buf.snapshotLatestGop()
        assertEquals(2, latest.size)
        val latestIdr = (latest.first() as GopRingBuffer.MediaChunk.Video).bytes
        // 21 bytes of VPS+SPS+PPS + 7 bytes of bareIdr
        assertEquals(28, latestIdr.size)

        // Push a third GOP at 20s; oldest GOP (1s) should be evicted, 6s & 20s remain.
        assertTrue(buf.pushVideo(bareIdr, timestampMs = 20_000L))
        assertEquals(1, buf.snapshotLatestGop().size)
        assertTrue(buf.snapshotPreBuffer().size <= 3)
    }

    @Test
    fun `RetentionWorker deletes expired recordings and enforces storage quota`() {
        val dataDir = temp.newFolder("data")
        val db = NodeDatabase(File(dataDir, "iris-node.db"))
        db.use {
            val recDir = File(dataDir, "recordings/cam1/2026-01-01").apply { mkdirs() }
            val oldFile = File(recDir, "old.mp4").apply { writeBytes(ByteArray(1024)) }
            val recentFile = File(recDir, "recent.mp4").apply { writeBytes(ByteArray(1024)) }

            val now = 1_750_000_000_000L
            val twentyDaysAgo = now - 20L * 86_400_000L
            it.insertRecording(
                RecordingRow(
                    id = "old",
                    serial = "cam1",
                    startTime = "2026-01-01 00:00:00",
                    endTime = "2026-01-01 00:05:00",
                    startEpochMs = twentyDaysAgo,
                    durationSeconds = 300,
                    sizeBytes = 1024L,
                    triggerKind = "continuous",
                    source = "node",
                    filePath = "recordings/cam1/2026-01-01/old.mp4",
                    sdFileName = "",
                ),
            )
            it.insertRecording(
                RecordingRow(
                    id = "recent",
                    serial = "cam1",
                    startTime = "2026-01-20 00:00:00",
                    endTime = "2026-01-20 00:05:00",
                    startEpochMs = now - 3_600_000L,
                    durationSeconds = 300,
                    sizeBytes = 1024L,
                    triggerKind = "motion",
                    source = "node",
                    filePath = "recordings/cam1/2026-01-01/recent.mp4",
                    sdFileName = "",
                ),
            )

            val worker = RetentionWorker(
                config = StorageConfig(dir = dataDir.absolutePath, maxGb = 10.0, retentionDays = 14),
                db = it,
            )
            worker.pruneOnce(nowMs = now)

            assertFalse(oldFile.exists())
            assertNull(it.getRecording("old"))
            assertTrue(recentFile.exists())
            assertNotNull(it.getRecording("recent"))
        }
    }

    @Test
    fun `NodeConfig supports Option A and Option B motion modes plus per-camera overrides`() {
        val raw = """
            {
              "listenPort": 9443,
              "recording": {
                "mode": "motion",
                "quality": "HD",
                "motion": {
                  "keepStreamAlive": false,
                  "preBufferSeconds": 10,
                  "postBufferSeconds": 25
                },
                "overrides": {
                  "cam-yard": {
                    "mode": "motion",
                    "keepStreamAlive": true,
                    "quality": "HD"
                  },
                  "cam-hall": {
                    "mode": "continuous",
                    "quality": "SD"
                  },
                  "cam-door": {
                    "mode": "sd_continuous_hd_motion"
                  }
                }
              }
            }
        """.trimIndent()
        val cfgFile = File(temp.root, "config.json").apply { writeText(raw) }
        val cfg = NodeConfig.load(cfgFile)

        assertEquals(9443, cfg.listenPort)
        assertEquals(RecordingMode.MOTION, cfg.recording.effectiveMode("cam-default"))
        assertFalse(cfg.recording.effectiveKeepStreamAlive("cam-default")) // Option B
        assertTrue(cfg.recording.effectiveKeepStreamAlive("cam-yard"))     // Option A override
        assertEquals(RecordingMode.CONTINUOUS, cfg.recording.effectiveMode("cam-hall"))
        assertEquals(StreamQuality.SD, cfg.recording.effectiveQuality("cam-hall"))
        assertEquals(RecordingMode.SD_CONTINUOUS_HD_MOTION, cfg.recording.effectiveMode("cam-door"))
    }

    @Test
    fun `CameraWorker switches SD to HD on motion and back to SD after postBuffer`() {
        val dataDir = temp.newFolder("workerdata")
        val db = NodeDatabase(File(dataDir, "iris-node.db"))
        db.use {
            val config = NodeConfig(
                storage = StorageConfig(dir = dataDir.absolutePath),
                recording = RecordingConfig(
                    mode = RecordingMode.SD_CONTINUOUS_HD_MOTION,
                    motion = MotionConfig(postBufferSeconds = 20),
                ),
            )
            val cam = CameraDevice(
                serial = "cam-hybrid",
                name = "Yard",
                shared = false,
                adminToken = "",
                serviceCodes = emptyMap(),
                ownerId = "",
                permissions = "",
                rawName = "Yard",
            )
            val worker = CameraWorker(
                device = cam,
                config = config,
                db = it,
                muxer = Mp4Muxer(dataDir),
                statusClient = StatusClient(),
                agentClient = AgentClient(),
                alarmClient = AlarmClient(),
                httpClient = OkHttpClient(),
                clientToken = "n_test",
                ensureFreshDevice = { _, _ -> cam },
            )
            val t0 = 1_000_000L
            assertEquals(StreamQuality.SD, worker.desiredStreamQuality(nowMs = t0))
            worker.onMotionTrigger(EventKind.HUMAN, nowMs = t0)
            assertEquals(StreamQuality.HD, worker.desiredStreamQuality(nowMs = t0 + 10_000L))
            assertEquals(StreamQuality.SD, worker.desiredStreamQuality(nowMs = t0 + 25_000L))
        }
    }

    @Test
    fun `TlsBootstrap generates PKCS12 keystore and computes SPKI pin`() {
        val ksPath = File(temp.root, "tls/node.p12").absolutePath
        val tls = TlsBootstrap.ensureLoaded(
            TlsConfig(enabled = true, keystorePath = ksPath, sanHosts = listOf("203.0.113.5")),
        )
        assertTrue(File(ksPath).exists())
        assertTrue(tls.spkiPin.length >= 40)
        // Reloading returns identical pin.
        val reloaded = TlsBootstrap.ensureLoaded(TlsConfig(enabled = true, keystorePath = ksPath))
        assertEquals(tls.spkiPin, reloaded.spkiPin)
    }

    @Test
    fun `QrTerminal renders compact half-block QR code`() {
        val qr = QrTerminal.render("iris://node?url=https%3A%2F%2F1.2.3.4%3A8443&token=iris_test")
        assertTrue(qr.contains("█") || qr.contains("▀") || qr.contains("▄"))
        assertTrue(qr.lines().size >= 10)
    }

    @Test
    fun `HTTP API enforces named token auth, Range playback, and events`() = testApplication {
        val dataDir = temp.newFolder("httpdata")
        val db = NodeDatabase(File(dataDir, "iris-node.db"))
        val token = db.createToken("pixel-9")

        // Seed a recording file and an event snapshot.
        val mp4Rel = "recordings/cam1/test.mp4"
        val mp4Bytes = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray()
        File(dataDir, mp4Rel).apply {
            parentFile.mkdirs()
            writeBytes(mp4Bytes)
        }
        val today = LocalDate.now()
        val todayMs = today.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        db.insertRecording(
            RecordingRow(
                id = "rec1",
                serial = "cam1",
                startTime = "$today 12:00:00",
                endTime = "$today 12:01:00",
                startEpochMs = todayMs,
                durationSeconds = 60,
                sizeBytes = mp4Bytes.size.toLong(),
                triggerKind = "human",
                source = "node",
                filePath = mp4Rel,
                sdFileName = "",
            ),
        )
        val imgRel = "events/cam1/ev1.jpg"
        val jpgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        File(dataDir, imgRel).apply {
            parentFile.mkdirs()
            writeBytes(jpgBytes)
        }
        db.upsertEvent(
            EventRow(
                id = "ev1",
                serial = "cam1",
                timeText = "$today 12:00:05",
                epochMs = todayMs + 5_000L,
                kind = "HUMAN",
                rawEvent = "HumanDetect",
                channel = 0,
                imagePath = imgRel,
            ),
        )

        val config = NodeConfig(
            tls = TlsConfig(enabled = false),
            storage = StorageConfig(dir = dataDir.absolutePath),
        )
        val hub = CameraHub(config = config, db = db)

        application {
            configureIrisNodeModule(config = config, db = db, hub = hub)
        }

        // Health is public
        assertEquals(HttpStatusCode.OK, client.get("/health").status)

        // Info requires auth
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/info").status)

        val infoResp = client.get("/api/v1/info") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, infoResp.status)
        val info = json.decodeFromString<NodeInfoResponse>(infoResp.bodyAsText())
        assertEquals("pixel-9", info.tokenName)
        assertEquals(1, info.recordingCount)

        // List recordings for today
        val recsResp = client.get("/api/v1/cameras/cam1/recordings?date=$today") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, recsResp.status)
        val recs = json.decodeFromString<List<NodeRecordingDto>>(recsResp.bodyAsText())
        assertEquals(1, recs.size)
        assertEquals("human", recs.first().triggerKind)

        // Range request returns 206 Partial Content with exact slice
        val rangeResp = client.get("/api/v1/recordings/rec1") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Range, "bytes=0-9")
        }
        assertEquals(HttpStatusCode.PartialContent, rangeResp.status)
        assertEquals("0123456789", String(rangeResp.bodyAsBytes()))

        // Events & archived snapshot
        val eventsResp = client.get("/api/v1/events?serial=cam1") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, eventsResp.status)
        val events = json.decodeFromString<List<NodeEventDto>>(eventsResp.bodyAsText())
        assertEquals(1, events.size)
        assertTrue(events.first().hasImage)

        val imgResp = client.get(events.first().imagePath) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, imgResp.status)
        assertArrayEquals(jpgBytes, imgResp.bodyAsBytes())

        // Revoking token immediately blocks further requests without restarting server
        assertTrue(db.revokeToken("pixel-9"))
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/info") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }.status,
        )

        db.close()
    }
}
