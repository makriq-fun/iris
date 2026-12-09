package com.makriq.iris.ui.screens

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.makriq.iris.data.SignInResult
import com.makriq.iris.protocol.ams.AmsRegions
import com.makriq.iris.protocol.node.NodeConnectionUri
import com.makriq.iris.ui.components.IrisEmblem
import com.makriq.iris.ui.components.QrScannerDialog
import kotlinx.coroutines.launch

private enum class AuthMode { NODE, ICSEE }

@Composable
fun LoginScreen(
    initialRegionId: String,
    notice: String?,
    pendingNodeUri: NodeConnectionUri? = null,
    onConsumePendingNodeUri: () -> Unit = {},
    onSignIn: suspend (login: String, password: String, regionId: String, remember: Boolean) -> SignInResult,
    onSignInNode: suspend (baseUrl: String, token: String, tlsPin: String?) -> SignInResult,
) {
    var authMode by rememberSaveable { mutableStateOf(AuthMode.NODE) }

    // Iris Node fields
    var nodeUrl by rememberSaveable { mutableStateOf("") }
    var nodeToken by rememberSaveable { mutableStateOf("") }
    var nodeTlsPin by rememberSaveable { mutableStateOf("") }
    var revealToken by remember { mutableStateOf(false) }
    var showTlsAdvanced by rememberSaveable { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }

    // iCSee fields
    var login by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var regionId by rememberSaveable { mutableStateOf(initialRegionId) }
    var revealPassword by remember { mutableStateOf(false) }
    var rememberPassword by rememberSaveable { mutableStateOf(true) }
    var showRegionPicker by rememberSaveable { mutableStateOf(false) }

    var loading by remember { mutableStateOf(false) }
    var errorTitle by remember { mutableStateOf<String?>(null) }
    var errorHint by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    val regionOptions = remember {
        listOf("auto" to "Авто") + AmsRegions.all.map { it.id to it.title }
    }

    fun applyConnectionUri(raw: String): Boolean {
        val parsed = NodeConnectionUri.parse(raw) ?: return false
        authMode = AuthMode.NODE
        nodeUrl = parsed.baseUrl
        nodeToken = parsed.token
        nodeTlsPin = parsed.tlsPin.orEmpty()
        errorTitle = null
        errorHint = null
        return true
    }

    val submitNode: () -> Unit = {
        if (!loading && nodeUrl.isNotBlank() && nodeToken.isNotBlank()) {
            focusManager.clearFocus()
            loading = true
            errorTitle = null
            errorHint = null
            scope.launch {
                when (val result = onSignInNode(nodeUrl, nodeToken, nodeTlsPin.ifBlank { null })) {
                    is SignInResult.Success -> Unit
                    is SignInResult.Failure -> {
                        errorTitle = result.message
                        errorHint = result.hint
                    }
                }
                loading = false
            }
        }
    }

    val submitIcsee: () -> Unit = {
        if (!loading && login.isNotBlank() && password.isNotBlank()) {
            focusManager.clearFocus()
            loading = true
            errorTitle = null
            errorHint = null
            scope.launch {
                when (val result = onSignIn(login, password, regionId, rememberPassword)) {
                    is SignInResult.Success -> Unit
                    is SignInResult.Failure -> {
                        errorTitle = result.message
                        errorHint = result.hint
                    }
                }
                loading = false
            }
        }
    }

    // Handle incoming iris://node?... deep link (from system camera QR scan or messenger tap)
    LaunchedEffect(pendingNodeUri) {
        if (pendingNodeUri != null) {
            authMode = AuthMode.NODE
            nodeUrl = pendingNodeUri.baseUrl
            nodeToken = pendingNodeUri.token
            nodeTlsPin = pendingNodeUri.tlsPin.orEmpty()
            errorTitle = null
            errorHint = null
            onConsumePendingNodeUri()
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            showQrScanner = true
        } else {
            errorTitle = "Нужен доступ к камере"
            errorHint = "Разрешите доступ к камере для сканирования QR или вставьте ссылку iris:// из буфера."
        }
    }

    val openQrScanner: () -> Unit = {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            showQrScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(14.dp))

            // Clean centered brand header
            IrisEmblem(size = 64.dp)
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Iris",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (authMode == AuthMode.NODE) {
                    "Подключение к вашему серверу Iris Node"
                } else {
                    "Прямой вход в облачный аккаунт iCSee"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            AnimatedVisibility(
                visible = notice != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                notice?.let { text ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Rounded.Info, contentDescription = null)
                            Text(text = text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))

            // Mode selector pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                FilledTonalToggleButton(
                    checked = authMode == AuthMode.NODE,
                    onCheckedChange = {
                        if (it) {
                            authMode = AuthMode.NODE
                            errorTitle = null
                            errorHint = null
                        }
                    },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Dns, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Сервер Iris", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalToggleButton(
                    checked = authMode == AuthMode.ICSEE,
                    onCheckedChange = {
                        if (it) {
                            authMode = AuthMode.ICSEE
                            errorTitle = null
                            errorHint = null
                        }
                    },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("iCSee", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Spacer(Modifier.height(16.dp))

            AnimatedContent(
                targetState = authMode,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "authModeForm",
                modifier = Modifier.fillMaxWidth(),
            ) { mode ->
                if (mode == AuthMode.NODE) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Quick connect actions: QR scan + Clipboard paste
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FilledTonalButton(
                                onClick = openQrScanner,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) {
                                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(7.dp))
                                Text("QR-код", maxLines = 1)
                            }
                            FilledTonalButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                    if (!applyConnectionUri(clip)) {
                                        errorTitle = "Ссылка iris:// не найдена в буфере"
                                        errorHint = "Скопируйте строку iris://node?... из вывода iris-node access add <имя>."
                                    }
                                },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(7.dp))
                                Text("Из буфера", maxLines = 1)
                            }
                        }

                        // Grouped manual connection card
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = nodeUrl,
                                    onValueChange = { value ->
                                        if (!applyConnectionUri(value)) {
                                            nodeUrl = value
                                            errorTitle = null
                                        }
                                    },
                                    label = { Text("Адрес сервера") },
                                    placeholder = { Text("https://203.0.113.10:8443") },
                                    leadingIcon = { Icon(Icons.Rounded.Public, contentDescription = null) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Next,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                OutlinedTextField(
                                    value = nodeToken,
                                    onValueChange = { value ->
                                        if (!applyConnectionUri(value)) {
                                            nodeToken = value
                                            errorTitle = null
                                        }
                                    },
                                    label = { Text("Токен доступа") },
                                    leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
                                    trailingIcon = {
                                        IconButton(onClick = { revealToken = !revealToken }) {
                                            Icon(
                                                imageVector = if (revealToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = if (revealToken) "Скрыть токен" else "Показать токен",
                                            )
                                        }
                                    },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    visualTransformation = if (revealToken) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = if (showTlsAdvanced) ImeAction.Next else ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = { if (!showTlsAdvanced) submitNode() },
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                // Collapsible TLS Pin row so default form stays clean
                                Surface(
                                    onClick = { showTlsAdvanced = !showTlsAdvanced },
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = if (nodeTlsPin.isNotBlank()) {
                                                Icons.Rounded.CheckCircle
                                            } else {
                                                Icons.Rounded.VerifiedUser
                                            },
                                            contentDescription = null,
                                            tint = if (nodeTlsPin.isNotBlank()) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = if (nodeTlsPin.isNotBlank()) {
                                                "Отпечаток TLS задан"
                                            } else {
                                                "Отпечаток TLS (для VPS по IP)"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Icon(
                                            imageVector = if (showTlsAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                AnimatedVisibility(visible = showTlsAdvanced) {
                                    OutlinedTextField(
                                        value = nodeTlsPin,
                                        onValueChange = {
                                            nodeTlsPin = it
                                            errorTitle = null
                                        },
                                        label = { Text("SPKI SHA-256 отпечаток") },
                                        placeholder = { Text("Необязательно для домена с HTTPS") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(16.dp),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { submitNode() }),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = login,
                                onValueChange = {
                                    login = it
                                    errorTitle = null
                                },
                                label = { Text("Почта или телефон iCSee") },
                                leadingIcon = { Icon(Icons.Rounded.MailOutline, contentDescription = null) },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Email,
                                    imeAction = ImeAction.Next,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentType = ContentType.EmailAddress },
                            )

                            OutlinedTextField(
                                value = password,
                                onValueChange = {
                                    password = it
                                    errorTitle = null
                                },
                                label = { Text("Пароль") },
                                leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(onClick = { revealPassword = !revealPassword }) {
                                        Icon(
                                            imageVector = if (revealPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = if (revealPassword) "Скрыть пароль" else "Показать пароль",
                                        )
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                visualTransformation = if (revealPassword) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { submitIcsee() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentType = ContentType.Password },
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Помнить пароль",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Автопродление сессии через Keystore",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Switch(
                                    checked = rememberPassword,
                                    onCheckedChange = { rememberPassword = it },
                                )
                            }

                            // Compact collapsible region picker (default is Auto)
                            val activeRegionLabel = regionOptions.firstOrNull { it.first == regionId }?.second ?: "Авто"
                            Surface(
                                onClick = { showRegionPicker = !showRegionPicker },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "Регион: $activeRegionLabel",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = if (showRegionPicker) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            AnimatedVisibility(visible = showRegionPicker) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(regionOptions, key = { it.first }) { (id, label) ->
                                        FilterChip(
                                            selected = regionId == id,
                                            onClick = {
                                                regionId = id
                                                showRegionPicker = false
                                                errorTitle = null
                                            },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = errorTitle != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Column {
                            Text(
                                text = errorTitle.orEmpty(),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            errorHint?.let { hint ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = hint,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            val canSubmit = if (authMode == AuthMode.ICSEE) {
                !loading && login.isNotBlank() && password.isNotBlank()
            } else {
                !loading && nodeUrl.isNotBlank() && nodeToken.isNotBlank()
            }

            Button(
                onClick = if (authMode == AuthMode.ICSEE) submitIcsee else submitNode,
                enabled = canSubmit,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                if (loading) {
                    LoadingIndicator(
                        modifier = Modifier.size(26.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (authMode == AuthMode.ICSEE) "Вход…" else "Подключение…",
                        style = MaterialTheme.typography.titleMedium,
                    )
                } else {
                    Text(
                        text = if (authMode == AuthMode.ICSEE) "Войти" else "Подключиться",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "Данные шифруются в Android Keystore и не покидают устройство",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showQrScanner) {
        QrScannerDialog(
            onScanned = { raw ->
                showQrScanner = false
                if (applyConnectionUri(raw)) {
                    submitNode()
                }
            },
            onDismiss = { showQrScanner = false },
        )
    }
}
