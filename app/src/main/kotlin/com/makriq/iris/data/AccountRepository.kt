package com.makriq.iris.data

import com.makriq.iris.protocol.ams.AccountSession
import com.makriq.iris.protocol.ams.AmsApi
import com.makriq.iris.protocol.ams.AmsRegions
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.LoginOutcome
import com.makriq.iris.protocol.node.NodeCameraDto
import com.makriq.iris.protocol.node.NodeConnectionUri
import com.makriq.iris.protocol.node.NodeInfoResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import javax.net.ssl.SSLHandshakeException

sealed interface AccountState {
    data object Restoring : AccountState
    data object SignedOut : AccountState

    data class SignedIn(
        val login: String,
        val session: AccountSession,
        val devices: List<CameraDevice>,
        val devicesFetchedAtMillis: Long,
        val refreshing: Boolean = false,
    ) : AccountState

    data class NodeSignedIn(
        val connection: NodeConnectionUri,
        val info: NodeInfoResponse,
        val devices: List<CameraDevice>,
        val nodeCameras: Map<String, NodeCameraDto>,
        val refreshing: Boolean = false,
    ) : AccountState
}

sealed interface SignInResult {
    data object Success : SignInResult
    data class Failure(val message: String, val hint: String? = null) : SignInResult
}

/**
 * Thread-safe account & device repository supporting both:
 * - Direct iCSee cloud account sessions (with automatic `rps`/`pms` authcode refresh)
 * - Self-hosted Iris Node sessions (no iCSee login required on the phone)
 */
class AccountRepository(
    private val ams: AmsApi,
    private val secure: SecretStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val _state = MutableStateFlow<AccountState>(AccountState.Restoring)
    val state: StateFlow<AccountState> = _state.asStateFlow()

    private val _hasStoredPassword = MutableStateFlow(false)
    val hasStoredPassword: StateFlow<Boolean> = _hasStoredPassword.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    @Volatile
    private var activeNodeClient: NodeClient? = null

    val currentNodeClient: NodeClient? get() = activeNodeClient

    fun activeNodeHttpClient(): OkHttpClient? = activeNodeClient?.http

    suspend fun restore() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val raw = secure.read()
            if (raw == null) {
                activeNodeClient = null
                _state.value = AccountState.SignedOut
                _hasStoredPassword.value = false
                return@withLock
            }

            // Try Iris Node stored session first
            val storedNode = runCatching {
                json.decodeFromString(StoredNodeSession.serializer(), raw)
            }.getOrNull()?.takeIf { it.mode == "node" && it.baseUrl.isNotBlank() && it.token.isNotBlank() }

            if (storedNode != null) {
                val uri = NodeConnectionUri(storedNode.baseUrl, storedNode.token, storedNode.tlsPin)
                val client = NodeClient(uri)
                activeNodeClient = client
                _hasStoredPassword.value = false
                val cachedDevices = storedNode.cameras.map { it.toCameraDevice() }
                val cachedMap = storedNode.cameras.associateBy { it.serial }
                _state.value = AccountState.NodeSignedIn(
                    connection = uri,
                    info = storedNode.lastInfo,
                    devices = cachedDevices,
                    nodeCameras = cachedMap,
                )
                refreshNodeLocked(client)
                return@withLock
            }

            // Fallback to Direct iCSee session (100% backwards compatible)
            val stored = runCatching { json.decodeFromString(StoredAccount.serializer(), raw) }.getOrNull()
            if (stored == null) {
                activeNodeClient = null
                _state.value = AccountState.SignedOut
                _hasStoredPassword.value = false
                return@withLock
            }
            activeNodeClient = null
            _hasStoredPassword.value = stored.password != null
            val devices = stored.devices.map { it.toDevice() }
            _state.value = AccountState.SignedIn(
                login = stored.login,
                session = stored.session(),
                devices = devices,
                devicesFetchedAtMillis = stored.devicesFetchedAtMillis,
            )
            if (stored.session().isExpired(clock() / 1000)) {
                val renewed = renewLocked(stored, force = true)
                if (!renewed) {
                    if (_notice.value == null) {
                        _notice.value = "Сессия истекла. Войдите снова."
                    }
                    _state.value = AccountState.SignedOut
                }
            } else {
                renewLocked(stored, force = false)
            }
        }
    }

    suspend fun signIn(
        login: String,
        password: String,
        regionId: String,
        rememberPassword: Boolean,
    ): SignInResult = withContext(Dispatchers.IO) {
        val regions = if (regionId == "auto") {
            AmsRegions.all
        } else {
            listOfNotNull(AmsRegions.byId(regionId)).ifEmpty { AmsRegions.all }
        }
        val isoCode = if (regionId == "auto") "" else regions.first().defaultIso
        val outcome = ams.login(
            account = login.trim(),
            password = password,
            isoCode = isoCode,
            regions = regions,
        )
        when (outcome) {
            is LoginOutcome.Success -> mutex.withLock {
                activeNodeClient = null
                val devices = runCatching { ams.devices(outcome.session) }.getOrDefault(emptyList())
                val now = clock()
                val resolvedIso = AmsRegions.byId(outcome.session.regionId)?.defaultIso ?: "RU"
                persistIcsee(
                    login = login.trim(),
                    session = outcome.session,
                    devices = devices,
                    devicesFetchedAtMillis = now,
                    password = if (rememberPassword) password else null,
                    isoCode = resolvedIso,
                )
                _hasStoredPassword.value = rememberPassword
                _notice.value = null
                _state.value = AccountState.SignedIn(
                    login = login.trim(),
                    session = outcome.session,
                    devices = devices,
                    devicesFetchedAtMillis = now,
                )
                SignInResult.Success
            }

            is LoginOutcome.Rejected -> SignInResult.Failure(
                message = "Неверный логин или пароль",
                hint = "Проверьте данные аккаунта iCSee. После трёх ошибок вход временно блокируется.",
            )

            is LoginOutcome.UnknownAccount -> SignInResult.Failure(
                message = "Аккаунт не найден",
                hint = "Проверьте почту или выберите режим «Авто» для поиска региона.",
            )

            is LoginOutcome.Failed -> SignInResult.Failure(
                message = "Нет связи с сервером",
                hint = "Проверьте подключение к интернету и повторите попытку.",
            )
        }
    }

    suspend fun signInNode(
        baseUrl: String,
        token: String,
        tlsPin: String?,
    ): SignInResult = withContext(Dispatchers.IO) {
        val normalizedUrl = NodeConnectionUri.normalizeBaseUrl(baseUrl)
        val cleanToken = token.trim()
        val cleanPin = tlsPin?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedUrl.isBlank() || cleanToken.isBlank()) {
            return@withContext SignInResult.Failure(
                message = "Заполните адрес и токен",
                hint = "Вставьте ссылку iris://node?... или введите данные вручную.",
            )
        }
        val uri = NodeConnectionUri(normalizedUrl, cleanToken, cleanPin)
        val client = NodeClient(uri)
        val info = try {
            client.fetchInfo()
        } catch (err: NodeHttpException) {
            return@withContext when (err.statusCode) {
                401, 403 -> SignInResult.Failure(
                    message = "Неверный токен доступа",
                    hint = "Проверьте токен или создайте новый командой iris-node access add <имя>.",
                )
                else -> SignInResult.Failure(
                    message = "Сервер вернул ошибку ${err.statusCode}",
                    hint = "Проверьте адрес сервера Iris Node.",
                )
            }
        } catch (_: SSLHandshakeException) {
            return@withContext SignInResult.Failure(
                message = "Ошибка TLS-сертификата",
                hint = "Если сервер работает по IP без домена, укажите отпечаток TLS из ссылки iris://node?...",
            )
        } catch (err: Throwable) {
            return@withContext SignInResult.Failure(
                message = "Не удалось подключиться к серверу",
                hint = err.message ?: "Проверьте адрес, порт и доступность сервера.",
            )
        }

        val cameras = runCatching { client.fetchCameras() }.getOrDefault(emptyList())
        mutex.withLock {
            activeNodeClient = client
            persistNode(uri, info, cameras)
            _hasStoredPassword.value = false
            _notice.value = null
            _state.value = AccountState.NodeSignedIn(
                connection = uri,
                info = info,
                devices = cameras.map { it.toCameraDevice() },
                nodeCameras = cameras.associateBy { it.serial },
            )
        }
        SignInResult.Success
    }

    suspend fun refreshIfNeeded(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            when (_state.value) {
                is AccountState.NodeSignedIn -> {
                    val client = activeNodeClient ?: return@withLock false
                    refreshNodeLocked(client)
                }
                is AccountState.SignedIn -> {
                    val stored = readStoredIcsee() ?: return@withLock false
                    if (!force && stored.expiresAt - clock() / 1000 > REFRESH_WINDOW_SECONDS) {
                        return@withLock true
                    }
                    if (renewLocked(stored, force = true)) {
                        true
                    } else {
                        val current = _state.value
                        if (current is AccountState.SignedIn &&
                            current.session.expiresAtEpochSeconds > clock() / 1000
                        ) {
                            true
                        } else {
                            _notice.value = "Не удалось продлить сессию. Войдите снова."
                            _state.value = AccountState.SignedOut
                            false
                        }
                    }
                }
                else -> false
            }
        }
    }

    suspend fun refreshDevices(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            when (_state.value) {
                is AccountState.NodeSignedIn -> {
                    val client = activeNodeClient ?: return@withLock false
                    refreshNodeLocked(client)
                }
                is AccountState.SignedIn -> refreshDevicesLocked()
                else -> false
            }
        }
    }

    /**
     * Returns [CameraDevice] with fresh `rps`/`pms` authcodes (in Direct iCSee mode),
     * or returns the Node camera descriptor (in Iris Node mode).
     */
    suspend fun ensureFreshDevice(serial: String, force: Boolean = false): CameraDevice? =
        withContext(Dispatchers.IO) {
            when (val current = _state.value) {
                is AccountState.NodeSignedIn -> {
                    if (force) {
                        mutex.withLock {
                            activeNodeClient?.let { refreshNodeLocked(it) }
                        }
                    }
                    (_state.value as? AccountState.NodeSignedIn)?.devices?.firstOrNull { it.serial == serial }
                }
                is AccountState.SignedIn -> {
                    val age = clock() - current.devicesFetchedAtMillis
                    if (force || age > CODES_TTL_MS) {
                        mutex.withLock {
                            val latest = _state.value as? AccountState.SignedIn ?: return@withLock
                            if (force || clock() - latest.devicesFetchedAtMillis > CODES_TTL_MS) {
                                refreshDevicesLocked()
                            }
                        }
                    }
                    (_state.value as? AccountState.SignedIn)?.devices?.firstOrNull { it.serial == serial }
                }
                else -> null
            }
        }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        mutex.withLock {
            activeNodeClient = null
            secure.clear()
            _hasStoredPassword.value = false
            _notice.value = null
            _state.value = AccountState.SignedOut
        }
    }

    suspend fun forgetPassword() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val stored = readStoredIcsee()
            _hasStoredPassword.value = false
            if (stored == null) return@withLock
            persistIcsee(
                login = stored.login,
                session = stored.session(),
                devices = stored.devices.map { it.toDevice() },
                devicesFetchedAtMillis = stored.devicesFetchedAtMillis,
                password = null,
                isoCode = stored.isoCode,
            )
        }
    }

    fun camera(serial: String): CameraDevice? = when (val st = _state.value) {
        is AccountState.SignedIn -> st.devices.firstOrNull { it.serial == serial }
        is AccountState.NodeSignedIn -> st.devices.firstOrNull { it.serial == serial }
        else -> null
    }

    fun clearNotice() {
        _notice.value = null
    }

    private suspend fun refreshNodeLocked(client: NodeClient): Boolean {
        val current = _state.value as? AccountState.NodeSignedIn ?: return false
        _state.value = current.copy(refreshing = true)
        val info = try {
            client.fetchInfo()
        } catch (err: NodeHttpException) {
            if (err.statusCode == 401 || err.statusCode == 403) {
                activeNodeClient = null
                secure.clear()
                _notice.value = "Доступ к серверу Iris Node был отозван. Войдите снова."
                _state.value = AccountState.SignedOut
                return false
            }
            _state.value = current.copy(refreshing = false)
            return false
        } catch (_: Throwable) {
            _state.value = current.copy(refreshing = false)
            return false
        }

        val cameras = runCatching { client.fetchCameras() }.getOrElse {
            _state.value = current.copy(info = info, refreshing = false)
            return true
        }
        persistNode(current.connection, info, cameras)
        _state.value = current.copy(
            info = info,
            devices = cameras.map { it.toCameraDevice() },
            nodeCameras = cameras.associateBy { it.serial },
            refreshing = false,
        )
        return true
    }

    private suspend fun refreshDevicesLocked(): Boolean {
        val current = _state.value as? AccountState.SignedIn ?: return false
        _state.value = current.copy(refreshing = true)
        val devices = runCatching { ams.devices(current.session) }.getOrNull()
        if (devices == null) {
            _state.value = current.copy(refreshing = false)
            if (current.session.isExpired(clock() / 1000)) {
                readStoredIcsee()?.let { renewLocked(it, force = true) }
            }
            return false
        }
        val now = clock()
        val stored = readStoredIcsee()
        persistIcsee(
            login = current.login,
            session = current.session,
            devices = devices,
            devicesFetchedAtMillis = now,
            password = stored?.password,
            isoCode = stored?.isoCode ?: "RU",
        )
        _state.value = current.copy(
            devices = devices,
            devicesFetchedAtMillis = now,
            refreshing = false,
        )
        return true
    }

    private suspend fun renewLocked(stored: StoredAccount, force: Boolean): Boolean {
        if (!force && stored.expiresAt - clock() / 1000 > REFRESH_WINDOW_SECONDS) return true
        val password = stored.password ?: return false
        val region = AmsRegions.byId(stored.regionId) ?: AmsRegions.all.first()
        val outcome = runCatching {
            ams.login(stored.login, password, stored.isoCode, listOf(region))
        }.getOrNull() ?: return false
        return when (outcome) {
            is LoginOutcome.Success -> {
                val now = clock()
                val devices = runCatching { ams.devices(outcome.session) }
                    .getOrDefault(stored.devices.map { it.toDevice() })
                persistIcsee(stored.login, outcome.session, devices, now, password, stored.isoCode)
                _state.value = AccountState.SignedIn(stored.login, outcome.session, devices, now)
                true
            }
            is LoginOutcome.Rejected -> {
                persistIcsee(
                    login = stored.login,
                    session = stored.session(),
                    devices = stored.devices.map { it.toDevice() },
                    devicesFetchedAtMillis = stored.devicesFetchedAtMillis,
                    password = null,
                    isoCode = stored.isoCode,
                )
                _hasStoredPassword.value = false
                _notice.value = "Пароль больше не подходит. Войдите заново."
                false
            }
            else -> !force && stored.session().expiresAtEpochSeconds > clock() / 1000
        }
    }

    private fun persistIcsee(
        login: String,
        session: AccountSession,
        devices: List<CameraDevice>,
        devicesFetchedAtMillis: Long,
        password: String?,
        isoCode: String,
    ) {
        val stored = StoredAccount(
            login = login,
            base = session.base,
            regionId = session.regionId,
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
            expiresAt = session.expiresAtEpochSeconds,
            devices = devices.map { it.toStored() },
            devicesFetchedAtMillis = devicesFetchedAtMillis,
            password = password,
            isoCode = isoCode,
        )
        secure.write(json.encodeToString(StoredAccount.serializer(), stored))
    }

    private fun persistNode(
        connection: NodeConnectionUri,
        info: NodeInfoResponse,
        cameras: List<NodeCameraDto>,
    ) {
        val stored = StoredNodeSession(
            mode = "node",
            baseUrl = connection.baseUrl,
            token = connection.token,
            tlsPin = connection.tlsPin,
            lastInfo = info,
            cameras = cameras,
        )
        secure.write(json.encodeToString(StoredNodeSession.serializer(), stored))
    }

    private fun readStoredIcsee(): StoredAccount? {
        val raw = secure.read() ?: return null
        return runCatching { json.decodeFromString(StoredAccount.serializer(), raw) }.getOrNull()
    }

    private companion object {
        const val REFRESH_WINDOW_SECONDS = 7L * 24 * 60 * 60
        /** Refresh `rps`/`pms` service codes every 4 hours so they never expire overnight. */
        const val CODES_TTL_MS = 4L * 60 * 60 * 1_000
    }
}

@Serializable
internal data class StoredNodeSession(
    val mode: String = "",
    val baseUrl: String = "",
    val token: String = "",
    val tlsPin: String? = null,
    val lastInfo: NodeInfoResponse = NodeInfoResponse(
        version = "",
        tokenName = "",
        uptimeSeconds = 0,
        storageUsedBytes = 0,
        storageLimitBytes = 0,
        storageFreeBytes = 0,
        recordingCount = 0,
        cameraCount = 0,
    ),
    val cameras: List<NodeCameraDto> = emptyList(),
)

private fun NodeCameraDto.toCameraDevice() = CameraDevice(
    serial = serial,
    name = name,
    shared = shared,
    adminToken = "",
    serviceCodes = emptyMap(),
    ownerId = "",
    permissions = "",
    rawName = name,
)

@Serializable
internal data class StoredAccount(
    val login: String,
    val base: String,
    val regionId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val devices: List<StoredDevice>,
    val devicesFetchedAtMillis: Long = 0L,
    val password: String? = null,
    val isoCode: String = "RU",
) {
    fun session() = AccountSession(
        base = base,
        regionId = regionId,
        accessToken = accessToken,
        refreshToken = refreshToken,
        expiresAtEpochSeconds = expiresAt,
    )
}

@Serializable
internal data class StoredDevice(
    val serial: String,
    val name: String,
    val shared: Boolean,
    val adminToken: String,
    val codes: Map<String, String>,
    val ownerId: String,
    val permissions: String,
    val rawName: String,
)

private fun CameraDevice.toStored() = StoredDevice(
    serial = serial,
    name = name,
    shared = shared,
    adminToken = adminToken,
    codes = serviceCodes,
    ownerId = ownerId,
    permissions = permissions,
    rawName = rawName,
)

private fun StoredDevice.toDevice() = CameraDevice(
    serial = serial,
    name = name,
    shared = shared,
    adminToken = adminToken,
    serviceCodes = codes,
    ownerId = ownerId,
    permissions = permissions,
    rawName = rawName,
)
