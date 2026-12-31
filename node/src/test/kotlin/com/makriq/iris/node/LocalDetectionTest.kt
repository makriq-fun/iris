package com.makriq.iris.node

import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.node.NodeDetectionBoxDto
import com.makriq.iris.protocol.node.NodeDetectionDto
import com.makriq.iris.protocol.node.NodeDetectionStatsDto
import com.makriq.iris.protocol.node.NodeEventDto
import com.makriq.iris.protocol.status.AgentClient
import com.makriq.iris.protocol.status.StatusClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

class LocalDetectionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `NodeConfig parses detection defaults and per-camera overrides with sanitization`() {
        val raw = """
            {
              "detection": {
                "mode": "icsee",
                "lens": "bottom",
                "fps": 2,
                "inputWidth": 640,
                "inputHeight": 384,
                "confidence": 0.4,
                "confirm": { "hits": 2, "window": 3, "maxWindowSeconds": 4.0 },
                "cooldownSeconds": 30,
                "threads": 2
              },
              "cameras": {
                "overrides": {
                  "cam-2": {
                    "detection": {
                      "mode": "compare",
                      "lens": "top",
                      "confidence": 0.55,
                      "cpuCores": "0,1",
                      "excludeZones": [
                        { "x0": 0.0, "y0": 0.0, "x1": 0.25, "y1": 0.6 },
                        { "x0": 0.8, "y0": 0.5, "x1": 0.4, "y1": 0.6 }
                      ]
                    }
                  },
                  "cam-bad": {
                    "detection": {
                      "mode": "local",
                      "inputWidth": 635,
                      "cpuCores": "0,1;id",
                      "confirm": { "hits": 9, "window": 2, "maxWindowSeconds": 0.1 }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val cfg = NodeConfig.parse(raw)
        val def = cfg.effectiveDetection("cam-1")
        assertEquals(DetectionMode.ICSEE, def.mode)
        assertEquals(DetectionLens.BOTTOM, def.lens)
        assertEquals(640, def.inputWidth)
        assertEquals(384, def.inputHeight)

        val cam2 = cfg.effectiveDetection("cam-2")
        assertEquals(DetectionMode.COMPARE, cam2.mode)
        assertEquals(DetectionLens.TOP, cam2.lens)
        assertEquals(0.55, cam2.confidence, 1e-6)
        assertEquals("0,1", cam2.cpuCores)
        // Invalid zone (x1 < x0) must be dropped automatically.
        assertEquals(1, cam2.excludeZones.size)

        val camBad = cfg.effectiveDetection("cam-bad")
        assertEquals(DetectionMode.LOCAL, camBad.mode)
        assertEquals(640, camBad.inputWidth) // rounded to multiple of 32
        assertEquals("", camBad.cpuCores) // unsafe string rejected
        assertEquals(2, camBad.confirm.hits) // clamped to window
        assertEquals(0.5, camBad.confirm.maxWindowSeconds, 1e-6)
    }

    @Test
    fun `DetectionFilter enforces confidence, size, zones, 2in3 confirmation, and cooldown`() {
        val cfg = DetectionConfig(
            mode = DetectionMode.LOCAL,
            confidence = 0.40,
            confirm = DetectionConfirmConfig(hits = 2, window = 3, maxWindowSeconds = 4.0),
            cooldownSeconds = 30,
            minBoxHeight = 0.08,
            minBoxArea = 0.002,
            excludeZones = listOf(NormalizedRect(0.0, 0.0, 0.2, 0.7)),
        )
        val filter = DetectionFilter(cfg)

        val flowerBox = NodeDetectionBoxDto(x0 = 0.05, y0 = 0.10, x1 = 0.18, y1 = 0.55, score = 0.85)
        val tinyBox = NodeDetectionBoxDto(x0 = 0.50, y0 = 0.40, x1 = 0.52, y1 = 0.45, score = 0.90)
        val lowScore = NodeDetectionBoxDto(x0 = 0.45, y0 = 0.20, x1 = 0.55, y1 = 0.55, score = 0.35)
        val personBox = NodeDetectionBoxDto(x0 = 0.45, y0 = 0.20, x1 = 0.55, y1 = 0.55, score = 0.78)

        // Excluded flower / tiny / low-score boxes do not confirm.
        val o0 = filter.evaluate(listOf(flowerBox, tinyBox, lowScore), epochMs = 1_000L)
        assertTrue(o0.keptBoxes.isEmpty())
        assertFalse(o0.confirmed)
        assertEquals(1, o0.droppedByZone)
        assertEquals(1, o0.droppedBySize)

        // First real hit is not yet confirmed (needs 2 in 3).
        val o1 = filter.evaluate(listOf(personBox), epochMs = 10_000L)
        assertFalse(o1.confirmed)
        assertFalse(o1.emitAlert)

        // Second hit within window confirms and emits alert.
        val o2 = filter.evaluate(listOf(personBox), epochMs = 11_000L)
        assertTrue(o2.confirmed)
        assertTrue(o2.emitAlert)

        // Third hit shortly after stays confirmed (keeps HD recording alive) but respects cooldown.
        val o3 = filter.evaluate(listOf(personBox), epochMs = 15_000L)
        assertTrue(o3.confirmed)
        assertFalse(o3.emitAlert)

        // After stream reset, window history clears, but cooldown is preserved.
        filter.resetWindow()
        val o4 = filter.evaluate(listOf(personBox), epochMs = 20_000L)
        assertFalse(o4.confirmed)
        val o5 = filter.evaluate(listOf(personBox), epochMs = 21_000L)
        assertTrue(o5.confirmed)
        assertFalse(o5.emitAlert) // still within 30s cooldown since 11s

        // After cooldown expires, first hit after stale window (>4s since 21s) is not yet confirmed.
        val o6 = filter.evaluate(listOf(personBox), epochMs = 42_000L)
        assertFalse(o6.confirmed)
        assertFalse(o6.emitAlert)
        val o7 = filter.evaluate(listOf(personBox), epochMs = 43_000L)
        assertTrue(o7.confirmed)
        assertTrue(o7.emitAlert)

        assertEquals(1L, filter.filteredByZone.get())
        assertEquals(1L, filter.filteredBySize.get())
        assertEquals(2L, filter.eventsTriggered.get())
    }

    @Test
    fun `DetectorProtocol builds exact frame dimensions, filters, and parses messages`() {
        val botCfg = DetectionConfig(lens = DetectionLens.BOTTOM, inputWidth = 640, inputHeight = 384, fps = 2.0)
        assertEquals(640 to 360, DetectorProtocol.frameDimensionsFor(botCfg))
        assertEquals("fps=2,crop=iw:ih/2:0:ih/2,scale=640:360", DetectorProtocol.videoFilterFor(botCfg))

        val topCfg = DetectionConfig(lens = DetectionLens.TOP, inputWidth = 480, inputHeight = 288, fps = 1.5)
        assertEquals(480 to 270, DetectorProtocol.frameDimensionsFor(topCfg))
        assertEquals("fps=1.5,crop=iw:ih/2:0:0,scale=480:270", DetectorProtocol.videoFilterFor(topCfg))

        val fullCfg = DetectionConfig(lens = DetectionLens.FULL, inputWidth = 640, inputHeight = 384, fps = 1.0)
        assertEquals(640 to 384, DetectorProtocol.frameDimensionsFor(fullCfg))
        assertTrue(DetectorProtocol.videoFilterFor(fullCfg).contains("force_original_aspect_ratio=decrease"))

        val parsed = DetectorProtocol.parseLine(
            """{"type":"frame","seq":4,"inferMs":128.5,"detections":[{"x0":0.1,"y0":0.2,"x1":0.3,"y1":0.9,"score":0.87,"class":0,"topClass":0}]}""",
        )
        assertNotNull(parsed)
        assertEquals("frame", parsed!!.type)
        assertEquals(128.5, parsed.inferMs, 1e-6)
        val boxes = with(DetectorProtocol) { parsed.toBoxes() }
        assertEquals(1, boxes.size)
        assertEquals(0.87, boxes[0].score, 1e-6)
        assertNull(DetectorProtocol.parseLine("not-json"))
    }

    @Test
    fun `DetectionAnnotator draws crisp bounding boxes without mutating source buffer`() {
        val w = 64
        val h = 48
        val src = ByteArray(w * h * 3) { 20 }
        val boxes = listOf(
            NodeDetectionBoxDto(x0 = 0.25, y0 = 0.25, x1 = 0.75, y1 = 0.75, score = 0.9),
        )
        val annotated = DetectionAnnotator.drawBoxes(src, w, h, boxes, thickness = 2)
        // Source untouched
        assertEquals(20.toByte(), src[(12 * w + 16) * 3])
        // Top-left box corner painted bright green (34, 211, 94)
        val px = (12 * w + 16) * 3
        assertEquals(34.toByte(), annotated[px])
        assertEquals(211.toByte(), annotated[px + 1])
        assertEquals(94.toByte(), annotated[px + 2])
    }

    @Test
    fun `LatencyWindow computes last, median, and p95 accurately`() {
        val lw = LatencyWindow(capacity = 10)
        for (v in listOf(100.0, 120.0, 110.0, 130.0, 200.0)) lw.record(v)
        val (last, med, p95) = lw.snapshot()
        assertEquals(200.0, last, 0.01)
        assertEquals(120.0, med, 0.01)
        assertEquals(200.0, p95, 0.01)
    }

    @Test
    fun `NodeDatabase migrates legacy events schema and tracks compare statistics`() {
        val dbFile = File(temp.root, "legacy.db")
        // Create an older v1.5 events table without source/confidence/metadata_json
        java.sql.DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE events (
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
                    "INSERT INTO events VALUES('ev_old', 'cam2', '2026-12-29 12:00:00', 1000000, 'HUMAN', 'appEventHumanDetectAlarm:2', 0, '')",
                )
            }
        }

        val db = NodeDatabase(dbFile)
        db.use {
            val migrated = it.getEvent("ev_old")
            assertNotNull(migrated)
            assertEquals("icsee", migrated!!.source)
            assertEquals(0.0, migrated.confidence, 1e-6)

            // Add a local detection matching ev_old within 30s, and one local-only detection.
            it.insertLocalDetection(
                LocalDetectionRow(
                    id = "loc_1",
                    serial = "cam2",
                    timeText = "2026-12-29 12:00:08",
                    epochMs = 1_008_000L,
                    mode = "compare",
                    lens = "bottom",
                    confidence = 0.88,
                    boxCount = 1,
                    boxesJson = "[]",
                    imagePath = "",
                    matchedIcseeEventId = null,
                    eventId = null,
                ),
            )
            it.insertLocalDetection(
                LocalDetectionRow(
                    id = "loc_2",
                    serial = "cam2",
                    timeText = "2026-12-29 12:10:00",
                    epochMs = 1_600_000L,
                    mode = "compare",
                    lens = "bottom",
                    confidence = 0.72,
                    boxCount = 1,
                    boxesJson = "[]",
                    imagePath = "",
                    matchedIcseeEventId = null,
                    eventId = null,
                ),
            )
            // Retroactive linking matches only loc_1
            assertEquals(1, it.linkUnmatchedDetectionsToIcseeEvent("cam2", "ev_old", 1_000_000L, 30_000L))
            assertEquals("ev_old", it.getLocalDetection("loc_1")?.matchedIcseeEventId)
            assertNull(it.getLocalDetection("loc_2")?.matchedIcseeEventId)

            val counts = it.detectionComparisonCounts("cam2", sinceEpochMs = 0L, matchWindowMs = 30_000L)
            assertEquals(1, counts.icseeEvents)
            assertEquals(2, counts.localDetections)
            assertEquals(1, counts.matchedIcsee)
            assertEquals(1, counts.localOnly)
            assertEquals(0, counts.icseeOnly)
        }
    }

    @Test
    fun `RetentionWorker deletes expired local_detections and snapshot files`() {
        val dataDir = temp.newFolder("detret")
        val db = NodeDatabase(File(dataDir, "iris-node.db"))
        db.use {
            val detDir = File(dataDir, "detections/cam2").apply { mkdirs() }
            val oldImg = File(detDir, "old.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val freshImg = File(detDir, "fresh.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val now = 1_750_000_000_000L
            it.insertLocalDetection(
                LocalDetectionRow(
                    id = "d_old", serial = "cam2", timeText = "old", epochMs = now - 20L * 86_400_000L,
                    mode = "compare", lens = "bottom", confidence = 0.8, boxCount = 1,
                    boxesJson = "[]", imagePath = "detections/cam2/old.jpg",
                ),
            )
            it.insertLocalDetection(
                LocalDetectionRow(
                    id = "d_fresh", serial = "cam2", timeText = "fresh", epochMs = now - 3_600_000L,
                    mode = "compare", lens = "bottom", confidence = 0.8, boxCount = 1,
                    boxesJson = "[]", imagePath = "detections/cam2/fresh.jpg",
                ),
            )
            RetentionWorker(StorageConfig(dir = dataDir.absolutePath, retentionDays = 14), it).pruneOnce(now)
            assertFalse(oldImg.exists())
            assertNull(it.getLocalDetection("d_old"))
            assertTrue(freshImg.exists())
            assertNotNull(it.getLocalDetection("d_fresh"))
        }
    }

    @Test
    fun `HTTP API exposes detections, stats, and boxed detection images behind auth`() = testApplication {
        val dataDir = temp.newFolder("dethttp")
        val db = NodeDatabase(File(dataDir, "iris-node.db"))
        val token = db.createToken("pixel-9")
        val nowMs = Instant.now().toEpochMilli()

        val imgRel = "detections/cam2/d1.jpg"
        val imgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        File(dataDir, imgRel).apply {
            parentFile.mkdirs()
            writeBytes(imgBytes)
        }
        db.upsertEvent(
            EventRow(
                id = "ic1", serial = "cam2", timeText = "2026-12-29 12:00:00", epochMs = nowMs - 5_000L,
                kind = "HUMAN", rawEvent = "appEventHumanDetectAlarm:2", channel = 0, imagePath = "",
                source = "icsee",
            ),
        )
        db.insertLocalDetection(
            LocalDetectionRow(
                id = "d1", serial = "cam2", timeText = "2026-12-29 12:00:02", epochMs = nowMs - 3_000L,
                mode = "compare", lens = "bottom", confidence = 0.91, boxCount = 1,
                boxesJson = """[{"x0":0.2,"y0":0.3,"x1":0.4,"y1":0.8,"score":0.91,"classId":0,"topClass":0}]""",
                imagePath = imgRel, matchedIcseeEventId = "ic1",
            ),
        )

        val config = NodeConfig(
            server = ServerConfig(tls = TlsConfig(enabled = false)),
            storage = StorageConfig(dir = dataDir.absolutePath),
            cameras = CamerasConfig(
                overrides = mapOf(
                    "cam2" to CameraOverride(detection = CameraDetectionOverride(mode = DetectionMode.COMPARE)),
                ),
            ),
        )
        val hub = CameraHub(config = config, db = db)
        application {
            configureIrisNodeModule(config = config, db = db, hub = hub)
        }

        // Auth enforced
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/cameras/cam2/detections").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/cameras/cam2/detection/stats").status)

        val detResp = client.get("/api/v1/cameras/cam2/detections?limit=10") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, detResp.status)
        val dets = json.decodeFromString<List<NodeDetectionDto>>(detResp.bodyAsText())
        assertEquals(1, dets.size)
        assertEquals("compare", dets[0].mode)
        assertEquals("ic1", dets[0].matchedIcseeEventId)
        assertEquals(1, dets[0].boxes.size)
        assertTrue(dets[0].hasImage)

        val imgResp = client.get(dets[0].imagePath) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, imgResp.status)
        assertArrayEqualsHelper(imgBytes, imgResp.bodyAsBytes())

        val statsResp = client.get("/api/v1/cameras/cam2/detection/stats") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, statsResp.status)
        val stats = json.decodeFromString<NodeDetectionStatsDto>(statsResp.bodyAsText())
        assertEquals("compare", stats.mode)
        assertEquals(1, stats.icseeEvents24h)
        assertEquals(1, stats.localDetections24h)
        assertEquals(1, stats.matchedIcsee24h)
        assertEquals(0, stats.localOnly24h)
        assertEquals(0, stats.icseeOnly24h)

        val eventsResp = client.get("/api/v1/events?serial=cam2") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        val events = json.decodeFromString<List<NodeEventDto>>(eventsResp.bodyAsText())
        assertEquals("icsee", events[0].source)

        db.close()
    }

    @Test
    fun `CameraWorker persists local events and triggers HD motion only in local mode`() = runBlocking {
        val dataDir = temp.newFolder("wdet")
        val db = NodeDatabase(File(dataDir, "iris-node.db"))
        db.use {
            val cam = CameraDevice(
                serial = "cam2", name = "Gate", shared = false, adminToken = "",
                serviceCodes = emptyMap(), ownerId = "", permissions = "", rawName = "Gate",
            )
            val published = mutableListOf<EventRow>()
            val cfg = NodeConfig(
                storage = StorageConfig(dir = dataDir.absolutePath),
                recording = RecordingConfig(mode = RecordingMode.SD_CONTINUOUS_HD_MOTION),
                cameras = CamerasConfig(
                    overrides = mapOf(
                        "cam2" to CameraOverride(
                            detection = CameraDetectionOverride(mode = DetectionMode.LOCAL, saveSnapshots = false),
                        ),
                    ),
                ),
            )
            val worker = CameraWorker(
                device = cam, config = cfg, db = it, muxer = Mp4Muxer(dataDir),
                statusClient = StatusClient(), agentClient = AgentClient(), alarmClient = AlarmClient(),
                httpClient = OkHttpClient(), clientToken = "n_test",
                ensureFreshDevice = { _, _ -> cam },
                onNewEvent = { row -> published += row },
            )
            val t0 = 1_750_000_000_000L
            val scope = this
            // Attach scope without opening live camera network sockets
            val scopeField = CameraWorker::class.java.getDeclaredField("parentScope").apply { isAccessible = true }
            scopeField.set(worker, scope)

            worker.handleLocalDetection(
                LocalDetectionEvent(
                    epochMs = t0,
                    lens = DetectionLens.BOTTOM,
                    boxes = listOf(NodeDetectionBoxDto(0.3, 0.2, 0.5, 0.8, 0.89, 0, 0)),
                    maxConfidence = 0.89,
                    emitAlert = true,
                    rgbFrame = null,
                    frameWidth = 640,
                    frameHeight = 360,
                ),
            )
            delay(200)
            // Must switch primary recording quality to HD on local detection!
            assertEquals(com.makriq.iris.protocol.rps.StreamQuality.HD, worker.desiredStreamQuality(t0 + 1_000L))
            assertEquals(1, published.size)
            assertEquals("local", published[0].source)
            assertEquals(EventKind.HUMAN.name, published[0].kind)
            assertEquals(0.89, published[0].confidence, 1e-6)
            assertEquals(1, it.listLocalDetections("cam2").size)
            worker.stop()
        }
    }

    private fun assertArrayEqualsHelper(expected: ByteArray, actual: ByteArray) {
        assertTrue(expected.contentEquals(actual))
    }
}
