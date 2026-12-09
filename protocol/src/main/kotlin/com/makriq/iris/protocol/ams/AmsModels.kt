package com.makriq.iris.protocol.ams

data class AmsIdentity(
    val uuid: String = "xmeye",
    val appKey: String = "6475da8c43534b8a8c2813e362dda1cb",
    val secret: String = "067f8673c2e94d38905dd426ca3a3bfc",
    val moveCard: Int = 2,
) {
    val userAgent: String =
        "V2361A_Android_34_3581736240597700_iCSee_7.9.7_G_79730_v1.8.4e"
}

data class Region(val base: String, val title: String, val id: String, val defaultIso: String)

object AmsRegions {
    const val RU = "https://rs.jftechws.ru"
    const val EU = "https://eu-ams.jftechws.com"
    const val AS = "https://as-ams.jftechws.com"
    const val NA = "https://na-ams.jftechws.com"
    const val SA = "https://sa-ams.jftechws.com"

    val all: List<Region> = listOf(
        Region(RU, "Россия и СНГ", "ru", "RU"),
        Region(EU, "Европа", "eu", "DE"),
        Region(AS, "Азия", "as", "SG"),
        Region(NA, "Сев. Америка", "na", "US"),
        Region(SA, "Юж. Америка", "sa", "BR"),
    )

    fun byId(id: String): Region? = all.firstOrNull { it.id.equals(id, ignoreCase = true) }
}

enum class ServiceCode(val key: String) {
    RPS("rps"),
    PMS("pms"),
    P2P("p2p"),
    DSS("dss"),
    CSS("css"),
    TPS("tps"),
}

data class CameraDevice(
    val serial: String,
    val name: String,
    val shared: Boolean,
    val adminToken: String,
    val serviceCodes: Map<String, String>,
    val ownerId: String,
    val permissions: String,
    val rawName: String,
) {
    fun code(service: ServiceCode): String? = serviceCodes[service.key]?.takeIf { it.isNotBlank() }
    val hasAdminToken: Boolean get() = adminToken.isNotBlank()
}

data class AccountSession(
    val base: String,
    val regionId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSeconds: Long,
) {
    fun isExpired(nowEpochSeconds: Long = System.currentTimeMillis() / 1000): Boolean =
        expiresAtEpochSeconds > 0 && nowEpochSeconds >= expiresAtEpochSeconds - 3600
}

sealed interface LoginOutcome {
    data class Success(val session: AccountSession) : LoginOutcome
    data class UnknownAccount(val attempts: List<Pair<String, String>>) : LoginOutcome
    data class Rejected(val code: String, val message: String) : LoginOutcome
    data class Failed(val reason: String, val cause: Throwable? = null) : LoginOutcome
}
