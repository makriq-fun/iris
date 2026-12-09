package com.makriq.iris.core

import com.makriq.iris.data.NodeHttpException
import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.IrisProtocolException.Stage
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

data class AppError(
    val title: String,
    val detail: String,
    val retryable: Boolean = true,
    val technical: String? = null,
)

fun Throwable.toAppError(): AppError {
    val technical = message ?: javaClass.simpleName
    return when (this) {
        is IrisProtocolException -> fromProtocol(stage, reason, technical)
        is NodeHttpException -> when (statusCode) {
            401, 403 -> AppError(
                title = "Доступ отклонён",
                detail = "Токен доступа недействителен или был отозван на сервере Iris Node.",
                retryable = false,
                technical = technical,
            )
            404 -> AppError(
                title = "Не найдено на сервере",
                detail = "Запрошенная запись или камера недоступна на сервере Iris Node.",
                retryable = false,
                technical = technical,
            )
            else -> AppError(
                title = "Ошибка сервера Iris Node",
                detail = "Сервер вернул код $statusCode. Попробуйте повторить позже.",
                technical = technical,
            )
        }
        is SSLHandshakeException -> AppError(
            title = "Ошибка TLS-сертификата",
            detail = "Отпечаток сертификата сервера не совпадает или сертификат не доверенный.",
            retryable = false,
            technical = technical,
        )
        is UnknownHostException -> AppError(
            title = "Нет сети",
            detail = "Проверьте подключение к интернету и попробуйте снова.",
            technical = technical,
        )
        is SocketTimeoutException -> AppError(
            title = "Камера не отвечает",
            detail = "Истекло время ожидания ответа. Возможно, камера спит или перегружен релей.",
            technical = technical,
        )
        is IOException -> AppError(
            title = "Сбой соединения",
            detail = "Связь прервалась. Попробуйте подключиться ещё раз.",
            technical = technical,
        )
        else -> AppError(
            title = "Что-то пошло не так",
            detail = "Попробуйте повторить действие.",
            technical = technical,
        )
    }
}

private fun fromProtocol(stage: Stage, reason: String, technical: String): AppError {
    val code = reason.substringAfterLast(':', reason).trim()
    return when (stage) {
        Stage.LOGIN -> when (code) {
            "4000", "4001" -> AppError(
                title = "Неверный логин или пароль",
                detail = "Проверьте почту и пароль iCSee. После трёх ошибок вход временно блокируется.",
                retryable = false,
                technical = technical,
            )
            "4025" -> AppError(
                title = "Аккаунт не найден в регионе",
                detail = "Выберите «Авто» или другой регион аккаунта.",
                retryable = false,
                technical = technical,
            )
            else -> AppError(
                title = "Не удалось войти",
                detail = "Сервер аккаунта не принял запрос. Попробуйте ещё раз.",
                technical = technical,
            )
        }
        Stage.DEVICE_LIST -> AppError(
            title = "Список камер недоступен",
            detail = "Не удалось обновить список устройств с сервера.",
            technical = technical,
        )
        Stage.STATUS -> if (reason.startsWith("device_offline")) {
            AppError(
                title = "Камера не в сети",
                detail = "Устройство выключено или потеряло Wi-Fi. Проверьте питание и сигнал.",
                technical = technical,
            )
        } else {
            AppError(
                title = "Сервис статуса недоступен",
                detail = "Не удалось узнать маршрут до камеры. Попробуйте чуть позже.",
                technical = technical,
            )
        }
        Stage.RELAY -> AppError(
            title = "Релей недоступен",
            detail = "Сервер маршрутизации не выдал канал связи. Повторите попытку.",
            technical = technical,
        )
        Stage.HANDSHAKE -> AppError(
            title = "Камера отклонила соединение",
            detail = "Попробуйте подключиться снова — возможно, устарел код доступа.",
            technical = technical,
        )
        Stage.DEVICE_LOGIN -> if (code == "205" || code == "206") {
            AppError(
                title = "Камера временно заблокирована",
                detail = "Слишком много попыток подключения подряд. Подождите пару минут.",
                retryable = false,
                technical = technical,
            )
        } else {
            AppError(
                title = "Ошибка авторизации камеры",
                detail = "Устройство не приняло токен аккаунта. Попробуйте обновить список камер.",
                technical = technical,
            )
        }
        Stage.MEDIA -> AppError(
            title = "Видеопоток не запустился",
            detail = "Камера не открыла видеоканал. Попробуйте подключиться ещё раз.",
            technical = technical,
        )
        Stage.PLAYBACK -> AppError(
            title = "Запись недоступна",
            detail = "Камера не отдала выбранный фрагмент архива.",
            technical = technical,
        )
        Stage.RECORDINGS -> AppError(
            title = "Архив недоступен",
            detail = "Не удалось прочитать список записей с карты памяти.",
            technical = technical,
        )
        Stage.PTZ -> AppError(
            title = "Поворот не выполнен",
            detail = "Камера не приняла команду PTZ.",
            technical = technical,
        )
        Stage.ALARM -> AppError(
            title = "События недоступны",
            detail = "Не удалось загрузить ленту событий. Проверьте связь и обновите.",
            technical = technical,
        )
        Stage.CLAIM -> AppError(
            title = "Камера не готова",
            detail = "Устройство не подтвердило параметры сессии.",
            technical = technical,
        )
        Stage.TIMEOUT -> AppError(
            title = "Камера не ответила",
            detail = "Истекло время ожидания. Повторите попытку.",
            technical = technical,
        )
        Stage.TRANSPORT, Stage.SIGNATURE -> AppError(
            title = "Сбой сети",
            detail = "Не удалось установить соединение.",
            technical = technical,
        )
    }
}
