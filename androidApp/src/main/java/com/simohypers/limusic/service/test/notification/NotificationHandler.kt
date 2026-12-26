package com.simohypers.limusic.service.test.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.simohypers.limusic.MainActivity
import com.simohypers.limusic.R
import com.simohypers.limusic.utils.ComposeResUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object NotificationHandler {
    private const val CHANNEL_ID = "transactions_reminder_channel"

    suspend fun createReminderNotification(
        context: Context,
        noti: NotificationModel,
    ) {
        val appContext = context.applicationContext
        val manager = NotificationManagerCompat.from(appContext)
        if (!appContext.hasNotificationPermission() || !manager.areNotificationsEnabled()) return
        // No back-stack when launched. UPDATE_CURRENT keeps the deep link fresh if Android reuses
        // the pending intent for another artist.
        val action =
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                data = "limusic://notification".toUri()
            }
        val pendingIntent =
            PendingIntent.getActivity(
                appContext,
                noti.channelId.hashCode(),
                action,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        // Use the application's singleton loader. Creating an ImageLoader per worker and blocking
        // with runBlocking made every release check allocate another loader and could stall the
        // worker on devices with a busy main thread.
        val bitmap =
            withContext(Dispatchers.IO) {
                val thumbnailUrl =
                    noti.single.firstOrNull()?.thumbnails?.lastOrNull()?.url
                        ?: noti.album.firstOrNull()?.thumbnails?.lastOrNull()?.url
                val fallback =
                    AppCompatResources
                        .getDrawable(appContext, R.drawable.holder)
                        ?.toBitmap(128, 128)
                if (thumbnailUrl == null) {
                    fallback
                } else {
                    try {
                        val loader = SingletonImageLoader.get(appContext)
                        val request =
                            ImageRequest
                                .Builder(appContext)
                                .data(thumbnailUrl)
                                .allowHardware(false) // Hardware bitmaps cannot be posted by all launchers.
                                .build()
                        when (val result = loader.execute(request)) {
                            is SuccessResult -> result.image.toBitmap()
                            else -> fallback
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        fallback
                    }
                }
            }

        val singleLabel =
            if (noti.single.isNotEmpty()) ComposeResUtils.getResString(ComposeResUtils.StringType.NEW_SINGLES) else null
        val albumLabel =
            if (noti.album.isNotEmpty()) ComposeResUtils.getResString(ComposeResUtils.StringType.NEW_ALBUMS) else null
        val sections =
            buildList {
                singleLabel?.let { label -> add("$label: ${noti.single.joinToString { it.title }}") }
                albumLabel?.let { label -> add("$label: ${noti.album.joinToString { it.title }}") }
            }
        val builder =
            NotificationCompat
                .Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.mono)
                .setContentTitle(noti.name)
                .setContentText(sections.joinToString(" • "))
                .setStyle(NotificationCompat.BigTextStyle().bigText(sections.joinToString("\n")))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setColor(0xFF786BFF.toInt())
                .setOnlyAlertOnce(true)
                .setLargeIcon(bitmap)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        // Permission can be revoked while the artwork is loading; check once more before posting.
        if (!appContext.hasNotificationPermission() || !manager.areNotificationsEnabled()) return
        try {
            // The channel id is stable; the release lists are not. Using noti.hashCode() here could
            // overwrite an album alert with a single alert (or vice versa) for the same artist.
            manager.notify(noti.channelId.hashCode(), builder.build())
        } catch (_: SecurityException) {
            // Permission can be revoked between the check and notify on Android 13+.
        }
    }

    /** Required on Android O+; minSdk is 26, but keep the guard for lifted/compat builds. */
    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "Update Followed Artists",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "New singles and albums from artists you follow"
            }
        notificationManager.createNotificationChannel(channel)
    }

    private const val BLOG_CHANNEL_ID = "blog_updates_channel"

    /** Separate channel so users can silence blog updates without affecting artist releases. */
    fun createBlogNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel =
            NotificationChannel(
                BLOG_CHANNEL_ID,
                "Blog updates",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Notifies when a new blog post is published"
            }
        notificationManager.createNotificationChannel(channel)
    }

    /** Posts a local notification for a new blog post, opening its URL when tapped. */
    fun createBlogNotification(
        context: Context,
        title: String,
        text: String?,
        url: String,
    ) {
        val appContext = context.applicationContext
        val manager = NotificationManagerCompat.from(appContext)
        if (!appContext.hasNotificationPermission() || !manager.areNotificationsEnabled()) return
        val action =
            Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        val pendingIntent =
            PendingIntent.getActivity(
                appContext,
                url.hashCode(),
                action,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(appContext, BLOG_CHANNEL_ID)
                .setSmallIcon(R.drawable.mono)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        try {
            manager.notify(url.hashCode(), builder.build())
        } catch (_: SecurityException) {
            // See the artist notification permission race above.
        }
    }

    /**
     * POST_NOTIFICATIONS only exists on Android 13+. Checking it unconditionally made
     * `checkSelfPermission` return denied on Android 8–12, silently suppressing every notification.
     */
    private fun Context.hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
}
