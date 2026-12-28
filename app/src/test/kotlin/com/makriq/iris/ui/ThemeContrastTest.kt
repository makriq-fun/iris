package com.makriq.iris.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.makriq.iris.ui.theme.DarkSemanticColors
import com.makriq.iris.ui.theme.IrisDarkColorScheme
import com.makriq.iris.ui.theme.IrisLightColorScheme
import com.makriq.iris.ui.theme.LightSemanticColors
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    private fun checkText(text: Color, background: Color) {
        val a = text.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("Contrast $ratio for $text on $background", ratio >= 4.5f)
    }

    @Test
    fun labelsRemainReadableInBothThemes() {
        for (scheme in listOf(IrisLightColorScheme, IrisDarkColorScheme)) {
            with(scheme) {
                checkText(onPrimary, primary)
                checkText(onPrimaryContainer, primaryContainer)
                checkText(onSecondaryContainer, secondaryContainer)
                checkText(onTertiaryContainer, tertiaryContainer)
                checkText(onErrorContainer, errorContainer)
                for (surfaceColor in listOf(surface, surfaceContainerLow, surfaceContainerHigh, surfaceContainerHighest)) {
                    checkText(onSurface, surfaceColor)
                    checkText(onSurfaceVariant, surfaceColor)
                    checkText(primary, surfaceColor)
                }
            }
        }
        for (status in listOf(LightSemanticColors, DarkSemanticColors)) {
            with(status) {
                checkText(onOnlineContainer, onlineContainer)
                checkText(onLiveContainer, liveContainer)
                checkText(onWarningContainer, warningContainer)
            }
        }
    }
}
