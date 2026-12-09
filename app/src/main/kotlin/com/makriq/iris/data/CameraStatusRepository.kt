package com.makriq.iris.data

import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.ServiceCode
import com.makriq.iris.protocol.status.StatusClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

enum class CameraReachability {
    CHECKING,
    ONLINE,
    OFFLINE,
    UNKNOWN,
}

/**
 * Probes real online/offline status of each camera via the 6510 status service
 * instead of displaying hardcoded placeholder statuses.
 */
class CameraStatusRepository(private val statusClient: StatusClient) {

    private val _statuses = MutableStateFlow<Map<String, CameraReachability>>(emptyMap())
    val statuses: StateFlow<Map<String, CameraReachability>> = _statuses.asStateFlow()

    suspend fun refreshAll(devices: List<CameraDevice>) = withContext(Dispatchers.IO) {
        if (devices.isEmpty()) return@withContext
        _statuses.update { current ->
            val next = current.toMutableMap()
            devices.forEach { dev ->
                if (next[dev.serial] == null) next[dev.serial] = CameraReachability.CHECKING
            }
            next
        }
        coroutineScope {
            devices.map { dev ->
                async {
                    val rps = dev.code(ServiceCode.RPS)
                    val reach = if (rps == null) {
                        CameraReachability.UNKNOWN
                    } else {
                        when (statusClient.probeOnline(dev.serial, rps)) {
                            true -> CameraReachability.ONLINE
                            false -> CameraReachability.OFFLINE
                            null -> CameraReachability.UNKNOWN
                        }
                    }
                    _statuses.update { it + (dev.serial to reach) }
                }
            }.awaitAll()
        }
    }

    fun markOnline(serial: String) {
        _statuses.update { it + (serial to CameraReachability.ONLINE) }
    }

    fun applyNodeStatuses(onlineBySerial: Map<String, Boolean>) {
        _statuses.update { current ->
            val next = current.toMutableMap()
            for ((serial, isOnline) in onlineBySerial) {
                next[serial] = if (isOnline) CameraReachability.ONLINE else CameraReachability.OFFLINE
            }
            next
        }
    }
}
