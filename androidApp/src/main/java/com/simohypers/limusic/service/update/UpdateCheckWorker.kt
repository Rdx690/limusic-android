package com.simohypers.limusic.service.update

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.simohypers.limusic.MainActivity
import com.simohypers.limusic.R
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.updater.Updater
import com.simohypers.limusic.utils.ComposeResUtils
import com.simohypers.limusic.utils.ComposeResUtils.StringType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.TimeUnit

private const val TAG = "UpdateCheckWorker"
private const val CHANNEL_ID = "app_updates"
private const val NOTIFICATION_ID = 7001

/**
 * Checks for updates while the app is closed. A foreground app uses the in-app banner instead.
 * Network/parser failures are retried with WorkManager backoff instead of being mistaken for “no
 * update” and silently skipped for another six hours.
 */
class UpdateCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params),
    KoinComponent {
    private val dataStoreManager: DataStoreManager by inject()

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            if (dataStoreManager.updateNotification.first() == DataStoreManager.FALSE) return@withContext Result.success()
            val notifications = NotificationManagerCompat.from(applicationContext)
            if (!notifications.areNotificationsEnabled()) return@withContext Result.success()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ActivityCompat.checkSelfPermission(
                    applicationContext,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return@withContext Result.success()
            }
            val process = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(process)
            if (process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                return@withContext Result.success()
            }
            val update =
                try {
                    Updater.findUpdate()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Update check failed; will retry", e)
                    return@withContext Result.retry()
                } ?: return@withContext Result.success()
            if (dataStoreManager.notifiedUpdate.first() == update.version) return@withContext Result.success()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channelName = ComposeResUtils.getResString(StringType.UPDATE_NOTIFICATION_CHANNEL)
                val channel =
                    NotificationChannel(
                        CHANNEL_ID,
                        channelName,
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "VFX MUSIC and Limusic update alerts"
                    }
                applicationContext.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            }
            val open =
                PendingIntent.getActivity(
                    applicationContext,
                    NOTIFICATION_ID,
                    Intent(applicationContext, MainActivity::class.java)
                        .setData("limusic://update".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            val title = ComposeResUtils.getResString(StringType.UPDATE_NOTIFICATION_TITLE, update.version)
            val text = ComposeResUtils.getResString(StringType.UPDATE_NOTIFICATION_TEXT)
            val notification =
                NotificationCompat
                    .Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(R.drawable.mono)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                    .setColor(0xFF786BFF.toInt())
                    .setOnlyAlertOnce(true)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            try {
                notifications.notify(NOTIFICATION_ID, notification)
            } catch (_: SecurityException) {
                // Permission was revoked between the enabled check and notify.
                return@withContext Result.success()
            }
            dataStoreManager.setNotifiedUpdate(update.version)
            Result.success()
        }

    companion object {
        fun schedule(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<UpdateCheckWorker>(6L, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.MINUTES)
                    .build()
            // Activity recreation must not postpone the next check. Keep the existing periodic
            // request instead of replacing it every time MainActivity is created.
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "Update check",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
