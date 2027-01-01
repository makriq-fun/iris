package com.makriq.iris

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.makriq.iris.notifications.EventNotificationManager
import com.makriq.iris.ui.IrisApp
import com.makriq.iris.ui.PendingCameraLaunch

class MainActivity : ComponentActivity() {

    private val incomingNodeUri = mutableStateOf<String?>(null)
    private val incomingCameraLaunch = mutableStateOf<PendingCameraLaunch?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        val container = (application as IrisApplication).container
        setContent {
            IrisApp(
                container = container,
                versionName = BuildConfig.VERSION_NAME,
                incomingNodeUri = incomingNodeUri.value,
                onConsumeIncomingNodeUri = { incomingNodeUri.value = null },
                incomingCameraLaunch = incomingCameraLaunch.value,
                onConsumeIncomingCameraLaunch = { incomingCameraLaunch.value = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val data = intent.dataString
        if (!data.isNullOrBlank() && data.startsWith("iris://", ignoreCase = true)) {
            incomingNodeUri.value = data
        }
        val serial = intent.getStringExtra(EventNotificationManager.EXTRA_SERIAL)
        if (!serial.isNullOrBlank()) {
            val recId = intent.getStringExtra(EventNotificationManager.EXTRA_RECORDING_ID)
            val seekMs = intent.getLongExtra(EventNotificationManager.EXTRA_SEEK_MS, 0L)
            incomingCameraLaunch.value = PendingCameraLaunch(
                serial = serial,
                recordingId = recId,
                seekMs = seekMs,
                eventTime = intent.getLongExtra(EventNotificationManager.EXTRA_EVENT_TIME, 0L),
            )
        }
    }
}
