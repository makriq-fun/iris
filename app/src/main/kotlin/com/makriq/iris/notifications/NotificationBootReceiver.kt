package com.makriq.iris.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.makriq.iris.IrisApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NotificationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? IrisApplication ?: return
        val container = app.container
        if (!container.settings.notificationsEnabled.value) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                container.account.restore()
                EventNotificationManager.syncBackgroundMonitoring(context, container)
            } finally {
                pending.finish()
            }
        }
    }
}
