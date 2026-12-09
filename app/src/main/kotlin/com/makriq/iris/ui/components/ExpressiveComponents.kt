package com.makriq.iris.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.makriq.iris.data.CameraReachability
import com.makriq.iris.ui.theme.LocalIrisSemantics

/**
 * Signature Material 3 Expressive segmented card shape:
 * outer edges are deeply rounded (24.dp), inner seams are crisp (6.dp).
 */
fun segmentedItemShape(index: Int, count: Int): Shape {
    val outer = 24.dp
    val inner = 6.dp
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

/** Expressive Iris lens emblem framed inside an M3 Expressive SoftBurst polygon. */
@Composable
fun IrisEmblem(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val container = MaterialTheme.colorScheme.primaryContainer
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialShapes.SoftBurst.toShape())
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.56f)) {
            val r = this.size.minDimension / 2f
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            drawCircle(
                color = primary,
                radius = r * 0.92f,
                center = c,
                style = Stroke(width = r * 0.22f),
            )
            drawCircle(
                color = tertiary,
                radius = r * 0.52f,
                center = c,
                style = Stroke(width = r * 0.16f),
            )
            drawCircle(
                color = primary,
                radius = r * 0.24f,
                center = c,
            )
        }
    }
}

/** Real camera online/offline pill with strong WCAG contrast in both light and dark themes. */
@Composable
fun CameraStatusBadge(
    status: CameraReachability,
    modifier: Modifier = Modifier,
) {
    val semantics = LocalIrisSemantics.current
    val targetBg = when (status) {
        CameraReachability.ONLINE -> semantics.onlineContainer
        CameraReachability.OFFLINE -> MaterialTheme.colorScheme.errorContainer
        CameraReachability.CHECKING, CameraReachability.UNKNOWN -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val targetFg = when (status) {
        CameraReachability.ONLINE -> semantics.onOnlineContainer
        CameraReachability.OFFLINE -> MaterialTheme.colorScheme.onErrorContainer
        CameraReachability.CHECKING, CameraReachability.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dotColor = when (status) {
        CameraReachability.ONLINE -> semantics.online
        CameraReachability.OFFLINE -> MaterialTheme.colorScheme.error
        CameraReachability.CHECKING, CameraReachability.UNKNOWN -> MaterialTheme.colorScheme.outline
    }
    val label = when (status) {
        CameraReachability.ONLINE -> "В сети"
        CameraReachability.OFFLINE -> "Не в сети"
        CameraReachability.CHECKING -> "Проверка…"
        CameraReachability.UNKNOWN -> "Статус неизвестен"
    }

    val bg by animateColorAsState(
        targetValue = targetBg,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "statusBg",
    )
    val fg by animateColorAsState(
        targetValue = targetFg,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "statusFg",
    )

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = bg,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

/** Pulsing LIVE indicator — only animates when actually mounted on screen. */
@Composable
fun LiveBadge(modifier: Modifier = Modifier) {
    val semantics = LocalIrisSemantics.current
    val transition = rememberInfiniteTransition(label = "livePulse")
    val dotAlpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dotAlpha",
    )
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = semantics.liveContainer,
        contentColor = semantics.onLiveContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(semantics.live.copy(alpha = dotAlpha)),
            )
            Text(
                text = "LIVE",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

/** Expressive empty / error placeholder with a Cookie7Sided tonal icon frame. */
@Composable
fun ExpressiveStateView(
    icon: ImageVector,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val iconContainer = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val iconTint = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(MaterialShapes.Cookie7Sided.toShape())
                .background(iconContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(22.dp))
            Button(
                onClick = onAction,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 6.dp, bottom = 10.dp),
    )
}
