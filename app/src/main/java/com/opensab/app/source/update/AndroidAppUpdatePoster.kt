package com.opensab.app.source.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.opensab.app.MainActivity
import com.opensab.app.R
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.logging.Log

/**
 * Android adapter of [AppUpdateNotifier]: a low-importance channel (no sound, no vibration, no
 * heads-up) and one notice that opens the update sheet. Holds no state of its own.
 */
class AndroidAppUpdatePoster(private val context: Context) : AppUpdateNotifier.Poster {

    override fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                AppUpdateNotifier.CHANNEL_ID,
                context.getString(R.string.update_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            channel.description = context.getString(R.string.update_channel_desc)
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    override fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun post(release: AppReleaseInfo): Boolean {
        val open = Intent(context, MainActivity::class.java)
            .putExtra(AppUpdateNotifier.EXTRA_OPEN_UPDATE, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            context,
            AppUpdateNotifier.NOTIFICATION_ID,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, AppUpdateNotifier.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.update_notification_title, release.tagName))
            .setContentText(context.getString(R.string.update_notification_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pending)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(AppUpdateNotifier.NOTIFICATION_ID, notification)
            true
        } catch (denied: SecurityException) {
            // The permission can be revoked between canPost() and here.
            Log.w(denied, "Update notice refused by the system")
            false
        }
    }

    override fun cancel() {
        NotificationManagerCompat.from(context).cancel(AppUpdateNotifier.NOTIFICATION_ID)
    }
}
