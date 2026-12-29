package com.makriq.iris.data

import android.content.Context
import com.makriq.iris.BuildConfig
import com.makriq.iris.media.ArchiveItem
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.ams.AmsClient
import com.makriq.iris.protocol.status.AgentClient
import com.makriq.iris.protocol.status.StatusClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    val settings = SettingsRepository(appContext)
    val secureStore = SecureStore(appContext)

    val http = AmsClient.defaultHttpClient()
    val ams = AmsClient(http = http)
    val status = StatusClient(http = http)
    val agent = AgentClient()
    val alarm = AlarmClient(http = http)

    val account = AccountRepository(ams, secureStore)
    val cameraStatus = CameraStatusRepository(status)
    val snapshots = SnapshotStore(appContext)
    val updater = AppUpdater(appContext, http, BuildConfig.VERSION_NAME)

    /** Coil 3 image loader sharing our pinned TLS OkHttpClient (or active Iris Node client). */
    val imageLoader: ImageLoader = ImageLoader.Builder(appContext)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { account.activeNodeHttpClient() ?: http }))
        }
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(appContext, 0.20)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(appContext.cacheDir, "coil_images").toOkioPath())
                .maxSizeBytes(48L * 1024 * 1024)
                .build()
        }
        .crossfade(true)
        .build()

    val clientToken: String get() = settings.clientToken()

    private val archiveTokenSeq = AtomicLong(0L)

    @Volatile
    private var pendingArchivePlayback: PendingArchivePlayback? = null

    fun stageArchivePlayback(
        serial: String,
        item: ArchiveItem,
        playlist: List<ArchiveItem>,
        seekMs: Long = 0L,
    ): Long {
        val token = archiveTokenSeq.incrementAndGet()
        pendingArchivePlayback = PendingArchivePlayback(
            token = token,
            serial = serial,
            item = item,
            playlist = playlist,
            seekMs = seekMs.coerceAtLeast(0L),
        )
        return token
    }

    fun consumeArchivePlayback(token: Long, serial: String): PendingArchivePlayback? {
        if (token == 0L) return null
        val staged = pendingArchivePlayback ?: return null
        if (staged.token != token || staged.serial != serial) return null
        pendingArchivePlayback = null
        return staged
    }
}

data class PendingArchivePlayback(
    val token: Long,
    val serial: String,
    val item: ArchiveItem,
    val playlist: List<ArchiveItem>,
    val seekMs: Long = 0L,
)
