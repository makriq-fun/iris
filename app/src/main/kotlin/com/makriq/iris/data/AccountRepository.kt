package com.makriq.iris.data

import com.makriq.iris.protocol.ams.AccountSession
import com.makriq.iris.protocol.ams.AmsApi
import com.makriq.iris.protocol.ams.AmsRegions
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.LoginOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
}

sealed interface SignInResult {
    data object Success : SignInResult
    data class Failure(val message: String, val hint: String? = null) : SignInResult
}

/**
 * Thread-safe account & device repository.
 *
 * Importantly, iCSee `rps`/`pms` service auth codes expire after ~12-17 hours.
 * [ensureFreshDevice] automatically re-queries `msdlistCode` whenever cached codes
 * are older than [CODES_TTL_MS] (or when forced after a relay rejection), so cameras
 * and events don't silently break the next day.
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

    suspend fun restore() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val stored = readStored()
            if (stored == null) {
                _state.value = AccountState.SignedOut
                _hasStoredPassword.value = false
                return@withLock
            }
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
                val devices = runCatching { ams.devices(outcome.session) }.getOrDefault(emptyList())
                val now = clock()
                val resolvedIso = AmsRegions.byId(outcome.session.regionId)?.defaultIso ?: "RU"
                persist(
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

    suspend fun refreshIfNeeded(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val stored = readStored() ?: return@withLock false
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
    }

    suspend fun refreshDevices(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock { refreshDevicesLocked() }
    }

    /**
     * Returns [CameraDevice] with fresh `rps`/`pms` authcodes, refreshing `msdlistCode`
     * automatically if the cached codes are older than [CODES_TTL_MS] or [force] is true.
     */
    suspend fun ensureFreshDevice(serial: String, force: Boolean = false): CameraDevice? =
        withContext(Dispatchers.IO) {
            val current = _state.value as? AccountState.SignedIn ?: return@withContext null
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

    suspend fun signOut() = withContext(Dispatchers.IO) {
        mutex.withLock {
            secure.clear()
            _hasStoredPassword.value = false
            _notice.value = null
            _state.value = AccountState.SignedOut
        }
    }

    suspend fun forgetPassword() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val stored = readStored()
            _hasStoredPassword.value = false
            if (stored == null) return@withLock
            persist(
                login = stored.login,
                session = stored.session(),
                devices = stored.devices.map { it.toDevice() },
                devicesFetchedAtMillis = stored.devicesFetchedAtMillis,
                password = null,
                isoCode = stored.isoCode,
            )
        }
    }

    fun camera(serial: String): CameraDevice? =
        (_state.value as? AccountState.SignedIn)?.devices?.firstOrNull { it.serial == serial }

    fun clearNotice() {
        _notice.value = null
    }

    private suspend fun refreshDevicesLocked(): Boolean {
        val current = _state.value as? AccountState.SignedIn ?: return false
        _state.value = current.copy(refreshing = true)
        val devices = runCatching { ams.devices(current.session) }.getOrNull()
        if (devices == null) {
            _state.value = current.copy(refreshing = false)
            if (current.session.isExpired(clock() / 1000)) {
                readStored()?.let { renewLocked(it, force = true) }
            }
            return false
        }
        val now = clock()
        val stored = readStored()
        persist(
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
                persist(stored.login, outcome.session, devices, now, password, stored.isoCode)
                _state.value = AccountState.SignedIn(stored.login, outcome.session, devices, now)
                true
            }
            is LoginOutcome.Rejected -> {
                persist(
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

    private fun persist(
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

    private fun readStored(): StoredAccount? {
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
