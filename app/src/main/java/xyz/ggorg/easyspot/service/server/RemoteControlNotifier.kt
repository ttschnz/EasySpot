package xyz.ggorg.easyspot.service.server

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import xyz.ggorg.easyspot.R

/** Tells the user that another device turned the hotspot on or off. */
class RemoteControlNotifier(
    private val context: Context,
) {
    companion object {
        const val EVENT_CHANNEL_ID = "HotspotEventChannel"
    }

    init {
        ContextCompat
            .getSystemService(context, NotificationManager::class.java)
            ?.createNotificationChannel(
                NotificationChannel(
                    EVENT_CHANNEL_ID,
                    context.getString(R.string.gattserver_notification_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
    }

    fun notify(
        deviceName: String?,
        enabled: Boolean,
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val text =
            if (enabled) {
                R.string.gattserver_notification_enabled
            } else {
                R.string.gattserver_notification_disabled
            }
        NotificationManagerCompat.from(context).notify(
            System.currentTimeMillis().toInt(),
            NotificationCompat
                .Builder(context, EVENT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(context.getString(text, deviceName))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build(),
        )
    }
}
