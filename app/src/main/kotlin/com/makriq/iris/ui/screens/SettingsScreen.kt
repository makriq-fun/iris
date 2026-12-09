package com.makriq.iris.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Sd
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.ReleaseInfo
import com.makriq.iris.data.ThemeMode
import com.makriq.iris.data.UpdateState
import com.makriq.iris.protocol.ams.AccountSession
import com.makriq.iris.protocol.rps.StreamQuality
import com.makriq.iris.ui.components.SectionHeader
import com.makriq.iris.ui.components.segmentedItemShape
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun SettingsScreen(
    login: String,
    session: AccountSession?,
    nodeState: AccountState.NodeSignedIn?,
    hasStoredPassword: Boolean,
    theme: ThemeMode,
    dynamicColor: Boolean,
    quality: StreamQuality,
    version: String,
    updateState: UpdateState,
    hasGitHubToken: Boolean,
    onTheme: (ThemeMode) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    onQuality: (StreamQuality) -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onInstallUpdate: (ReleaseInfo, File) -> Unit,
    onSaveGitHubToken: (String?) -> Unit,
    onForgetPassword: () -> Unit,
    onSignOut: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmForgetPassword by remember { mutableStateOf(false) }
    var showTokenDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("Настройки") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = bottomBarPadding.calculateBottomPadding() + 24.dp,
                ),
        ) {
            if (nodeState != null) {
                SectionHeader("Сервер Iris")
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Surface(
                        shape = segmentedItemShape(0, 2),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(46.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Dns, contentDescription = null)
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = nodeState.connection.baseUrl
                                        .removePrefix("https://")
                                        .removePrefix("http://"),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        if (nodeState.info.tokenName.isNotBlank()) {
                                            append("Подключено как ${nodeState.info.tokenName}")
                                        } else {
                                            append("Iris Node")
                                        }
                                        if (nodeState.info.version.isNotBlank()) {
                                            append(" · v${nodeState.info.version}")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Surface(
                        shape = segmentedItemShape(1, 2),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Storage,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Хранилище записей",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    val usedGb = nodeState.info.storageUsedBytes / (1024.0 * 1024.0 * 1024.0)
                                    val limitGb = nodeState.info.storageLimitBytes / (1024.0 * 1024.0 * 1024.0)
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "%.2f / %.0f ГБ · %d записей",
                                            usedGb,
                                            limitGb.coerceAtLeast(1.0),
                                            nodeState.info.recordingCount,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (nodeState.info.storageLimitBytes > 0L) {
                                Spacer(Modifier.height(10.dp))
                                val ratio = (
                                    nodeState.info.storageUsedBytes.toFloat() /
                                        nodeState.info.storageLimitBytes.toFloat()
                                    ).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            } else if (session != null) {
                SectionHeader("Аккаунт")
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Surface(
                        shape = segmentedItemShape(0, 2),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(46.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = login.take(1).uppercase(),
                                        style = MaterialTheme.typography.titleLarge,
                                    )
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = login,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${regionTitle(session.regionId)} · ${expiryText(session)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Surface(
                        shape = segmentedItemShape(1, 2),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = if (hasStoredPassword) "Пароль сохранён" else "Пароль не сохранён",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (hasStoredPassword) {
                                        "Сессия продлевается автоматически"
                                    } else {
                                        "После истечения токена потребуется вход"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (hasStoredPassword) {
                                TextButton(onClick = { confirmForgetPassword = true }) {
                                    Text("Забыть", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            SectionHeader("Оформление")
            val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val appearanceCount = if (supportsDynamic) 2 else 1

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Surface(
                    shape = segmentedItemShape(0, appearanceCount),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = "Тема приложения",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(12.dp))
                        val themeItems = listOf(
                            Triple(ThemeMode.SYSTEM, "Авто", Icons.Rounded.BrightnessAuto),
                            Triple(ThemeMode.LIGHT, "Светлая", Icons.Rounded.LightMode),
                            Triple(ThemeMode.DARK, "Тёмная", Icons.Rounded.DarkMode),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            themeItems.forEachIndexed { idx, (mode, label, icon) ->
                                val shapes = when (idx) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    themeItems.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                }
                                FilledTonalToggleButton(
                                    checked = theme == mode,
                                    onCheckedChange = { if (it) onTheme(mode) },
                                    shapes = shapes,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                ) {
                                    Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                if (supportsDynamic) {
                    Surface(
                        shape = segmentedItemShape(1, appearanceCount),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        onClick = { onDynamicColor(!dynamicColor) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.Palette,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Динамические цвета",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Палитра из обоев Material You",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = dynamicColor, onCheckedChange = onDynamicColor)
                        }
                    }
                }
            }

            if (nodeState == null) {
                Spacer(Modifier.height(24.dp))
                SectionHeader("Видеопоток по умолчанию")
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        FilledTonalToggleButton(
                            checked = quality == StreamQuality.HD,
                            onCheckedChange = { if (it) onQuality(StreamQuality.HD) },
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Hd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Основной", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalToggleButton(
                            checked = quality == StreamQuality.SD,
                            onCheckedChange = { if (it) onQuality(StreamQuality.SD) },
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Sd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Экономный", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            SectionHeader("Обновления и о приложении")
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Surface(
                    shape = segmentedItemShape(0, 2),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = when (updateState) {
                                    is UpdateState.UpToDate -> Icons.Rounded.CheckCircle
                                    is UpdateState.ReadyToInstall,
                                    is UpdateState.NeedsInstallPermission,
                                    -> Icons.Rounded.InstallMobile
                                    else -> Icons.Rounded.SystemUpdate
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Iris v$version",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = when (updateState) {
                                        UpdateState.Idle -> "Обновления из GitHub Releases"
                                        UpdateState.Checking -> "Проверка обновлений…"
                                        is UpdateState.UpToDate -> "Установлена последняя версия"
                                        is UpdateState.Available -> "Доступна версия ${updateState.release.tag}"
                                        is UpdateState.Downloading -> {
                                            val pct = (updateState.progress * 100).toInt()
                                            "Скачивание ${updateState.release.tag} · $pct%"
                                        }
                                        is UpdateState.ReadyToInstall -> "Готово к установке (${updateState.release.tag})"
                                        is UpdateState.NeedsInstallPermission -> "Разрешите установку из Iris и вернитесь"
                                        is UpdateState.Error -> updateState.message
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (updateState is UpdateState.Error) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            if (updateState is UpdateState.Checking) {
                                LoadingIndicator(modifier = Modifier.size(30.dp))
                            }
                        }

                        if (updateState is UpdateState.Downloading) {
                            Spacer(Modifier.height(14.dp))
                            LinearWavyProgressIndicator(
                                progress = { updateState.progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Spacer(Modifier.height(14.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            when (updateState) {
                                is UpdateState.Available -> {
                                    Button(
                                        onClick = { onDownloadUpdate(updateState.release) },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Скачать ${updateState.release.tag}")
                                    }
                                }
                                is UpdateState.ReadyToInstall -> {
                                    Button(
                                        onClick = { onInstallUpdate(updateState.release, updateState.apkFile) },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Установить")
                                    }
                                }
                                is UpdateState.NeedsInstallPermission -> {
                                    Button(
                                        onClick = { onInstallUpdate(updateState.release, updateState.apkFile) },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text("Открыть настройки")
                                    }
                                }
                                is UpdateState.Downloading -> Unit
                                else -> {
                                    FilledTonalButton(
                                        onClick = onCheckUpdates,
                                        enabled = updateState !is UpdateState.Checking,
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text("Проверить", maxLines = 1)
                                    }
                                }
                            }
                            if ((updateState is UpdateState.Error && updateState.authRequired) || hasGitHubToken) {
                                TextButton(onClick = { showTokenDialog = true }) {
                                    Icon(Icons.Rounded.VpnKey, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Токен", maxLines = 1)
                                }
                            }
                        }
                    }
                }

                Surface(
                    shape = segmentedItemShape(1, 2),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "О приложении",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Лёгкий клиент для камер iCSee с аппаратным декодированием HEVC. Работает напрямую через релей устройства без сторонних серверов, рекламы и подписок.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Surface(
                onClick = { confirmSignOut = true },
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null)
                    Text(
                        text = if (nodeState != null) "Отключиться от сервера" else "Выйти из аккаунта",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        }
    }

    if (confirmForgetPassword) {
        AlertDialog(
            onDismissRequest = { confirmForgetPassword = false },
            title = { Text("Забыть пароль?") },
            text = {
                Text("Текущая сессия продолжит работать до истечения токена, после чего потребуется войти заново.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmForgetPassword = false
                        onForgetPassword()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmForgetPassword = false }) {
                    Text("Отмена")
                }
            },
        )
    }

    if (showTokenDialog) {
        var tokenInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = { Text("GitHub-токен") },
            text = {
                Column {
                    Text(
                        "Нужен только если репозиторий makriq-fun/iris остаётся приватным. Хранится в Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Personal Access Token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showTokenDialog = false
                        onSaveGitHubToken(tokenInput)
                    },
                    enabled = tokenInput.isNotBlank(),
                ) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                Row {
                    if (hasGitHubToken) {
                        TextButton(
                            onClick = {
                                showTokenDialog = false
                                onSaveGitHubToken(null)
                            },
                        ) {
                            Text("Удалить", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = { showTokenDialog = false }) {
                        Text("Отмена")
                    }
                }
            },
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(if (nodeState != null) "Отключиться от сервера?" else "Выйти из аккаунта?") },
            text = {
                Text("Токены доступа и кэшированный список камер будут удалены с этого устройства.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmSignOut = false
                        onSignOut()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Выйти")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) {
                    Text("Отмена")
                }
            },
        )
    }
}

private fun regionTitle(id: String): String = when (id.lowercase()) {
    "ru" -> "Россия и СНГ"
    "eu" -> "Европа"
    "as" -> "Азия"
    "na" -> "Сев. Америка"
    "sa" -> "Юж. Америка"
    else -> "Регион"
}

private fun expiryText(session: AccountSession): String {
    if (session.expiresAtEpochSeconds <= 0L) return "активен"
    val expiry = Instant.ofEpochSecond(session.expiresAtEpochSeconds)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
    val fmt = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))
    return "до ${fmt.format(expiry)}"
}
