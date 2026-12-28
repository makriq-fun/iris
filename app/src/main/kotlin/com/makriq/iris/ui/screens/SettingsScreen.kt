package com.makriq.iris.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EnergySavingsLeaf
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NotificationsActive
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.ReleaseInfo
import com.makriq.iris.data.ThemeMode
import com.makriq.iris.data.UpdateState
import com.makriq.iris.notifications.EventNotificationManager
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.AccountSession
import com.makriq.iris.protocol.rps.StreamQuality
import com.makriq.iris.ui.components.SectionHeader
import com.makriq.iris.ui.components.segmentedItemShape
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    login: String,
    session: AccountSession?,
    nodeState: AccountState.NodeSignedIn?,
    hasStoredPassword: Boolean,
    theme: ThemeMode,
    dynamicColor: Boolean,
    quality: StreamQuality,
    notificationsEnabled: Boolean,
    notificationsInstant: Boolean,
    notificationKinds: Set<EventKind>,
    version: String,
    updateState: UpdateState,
    hasGitHubToken: Boolean,
    onTheme: (ThemeMode) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    onQuality: (StreamQuality) -> Unit,
    onNotificationsEnabled: (Boolean) -> Unit,
    onNotificationsInstant: (Boolean) -> Unit,
    onToggleNotificationKind: (EventKind) -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onInstallUpdate: (ReleaseInfo, File) -> Unit,
    onSaveGitHubToken: (String?) -> Unit,
    onForgetPassword: () -> Unit,
    onSignOut: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmForgetPassword by remember { mutableStateOf(false) }
    var showTokenDialog by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onNotificationsEnabled(true)
        }
    }

    val toggleNotifications: (Boolean) -> Unit = { enable ->
        if (!enable) {
            onNotificationsEnabled(false)
        } else if (EventNotificationManager.hasNotificationPermission(context)) {
            onNotificationsEnabled(true)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onNotificationsEnabled(true)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("Настройки", style = MaterialTheme.typography.headlineSmallEmphasized) },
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
            // 1. Connection / Account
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
                                modifier = Modifier.size(44.dp),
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
                                        append(nodeState.info.tokenName.ifBlank { "Iris Node" })
                                        if (nodeState.info.version.isNotBlank()) {
                                            append(" · v${nodeState.info.version}")
                                        }
                                        if (nodeState.info.timezone.isNotBlank()) {
                                            append(" · ${nodeState.info.timezone}")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
                                    val pinnedPart = if (nodeState.info.pinnedRecordingCount > 0) {
                                        " · ${nodeState.info.pinnedRecordingCount} закр."
                                    } else {
                                        ""
                                    }
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "%.2f / %.0f ГБ · %d записей%s",
                                            usedGb,
                                            limitGb.coerceAtLeast(1.0),
                                            nodeState.info.recordingCount,
                                            pinnedPart,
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
                SectionHeader("Аккаунт iCSee")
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
                                modifier = Modifier.size(44.dp),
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

            // 2. Playback quality (works in BOTH Node and Direct modes!)
            Spacer(Modifier.height(22.dp))
            SectionHeader("Прямой эфир")
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = "Качество по умолчанию",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (nodeState != null) {
                            "Запрашивается у сервера при открытии камеры (можно менять на лету)"
                        } else {
                            "Используется при запуске трансляции с камеры"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                            Text("HD · Чёткий", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalToggleButton(
                            checked = quality == StreamQuality.SD,
                            onCheckedChange = { if (it) onQuality(StreamQuality.SD) },
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Sd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("SD · Эконом", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // 3. Notifications (native Android alerts)
            Spacer(Modifier.height(22.dp))
            SectionHeader("Уведомления")
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = if (notificationsEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Оповещения о событиях",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (notificationsEnabled) {
                                    if (nodeState != null && notificationsInstant) {
                                        "Мгновенно от сервера Iris Node"
                                    } else {
                                        "Фоновая проверка каждые 15 минут"
                                    }
                                } else {
                                    "Присылать фото при движении и обнаружении людей"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = notificationsEnabled,
                            onCheckedChange = toggleNotifications,
                        )
                    }

                    AnimatedVisibility(
                        visible = notificationsEnabled,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        Column(Modifier.padding(top = 14.dp)) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            if (nodeState != null) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "Режим доставки",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                                ) {
                                    FilledTonalToggleButton(
                                        checked = notificationsInstant,
                                        onCheckedChange = { if (it) onNotificationsInstant(true) },
                                        shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Мгновенно", maxLines = 1)
                                    }
                                    FilledTonalToggleButton(
                                        checked = !notificationsInstant,
                                        onCheckedChange = { if (it) onNotificationsInstant(false) },
                                        shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.EnergySavingsLeaf, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Раз в 15 мин", maxLines = 1)
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "О каких событиях сообщать",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            val selectableKinds = remember {
                                listOf(
                                    EventKind.HUMAN to "Люди",
                                    EventKind.MOTION to "Движение",
                                    EventKind.VEHICLE to "Авто",
                                    EventKind.DOORBELL to "Звонок",
                                    EventKind.PET to "Животные",
                                    EventKind.FACE to "Лица",
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                selectableKinds.forEach { (kind, label) ->
                                    FilterChip(
                                        selected = kind in notificationKinds,
                                        onClick = { onToggleNotificationKind(kind) },
                                        label = { Text(label) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Appearance
            Spacer(Modifier.height(22.dp))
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
                                    text = if (dynamicColor) "Цвета из обоев Android" else "Бирюзовая палитра Iris",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = dynamicColor, onCheckedChange = onDynamicColor)
                        }
                    }
                }
            }

            // 5. Updates (single compact card)
            Spacer(Modifier.height(22.dp))
            SectionHeader("Обновления")
            Surface(
                shape = RoundedCornerShape(24.dp),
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
                                    UpdateState.Idle -> "GitHub Releases · makriq-fun/iris"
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
                            LoadingIndicator(modifier = Modifier.size(28.dp))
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

            // 6. Sign out / Disconnect
            Spacer(Modifier.height(22.dp))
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
