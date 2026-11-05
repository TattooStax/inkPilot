package org.fossify.messages.inkpilot.phone

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.fossify.messages.inkpilot.ui.StudioUi

/** Default-dialer incoming UI needs visible notifications; full-screen improves the lock-screen call UI. */
internal object PhoneCallAlerts {
    const val CHANNEL = "manual_calls"
    private const val POST_REQUEST = 722

    enum class Block(val guidance: String, val action: String, val stopsRole: Boolean) {
        POST("Allow notifications before choosing inkPilot as Phone app.", "Allow phone notifications", true),
        APP("Enable inkPilot notifications to see incoming calls.", "Open notification settings", true),
        CHANNEL("Set the Phone calls notification channel to high importance.", "Open call alert settings", true),
        FULL_SCREEN("Full-screen call alerts are off. Enable them for the full lock-screen call screen.",
            "Open full-screen alert settings", false),
    }

    fun createChannel(manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Phone calls", NotificationManager.IMPORTANCE_HIGH))
    }

    /** Kept pure so denied notification and full-screen states can be tested without changing roles. */
    fun evaluate(post: Boolean, app: Boolean, channelImportance: Int, fullScreen: Boolean): Block? = when {
        !post -> Block.POST
        !app -> Block.APP
        channelImportance < NotificationManager.IMPORTANCE_HIGH -> Block.CHANNEL
        !fullScreen -> Block.FULL_SCREEN
        else -> null
    }

    fun blocker(context: Context): Block? {
        val manager = context.getSystemService(NotificationManager::class.java)
        val post = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (post && manager.areNotificationsEnabled()) createChannel(manager)
        return evaluate(post, manager.areNotificationsEnabled(),
            manager.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE,
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || manager.canUseFullScreenIntent())
    }

    /** Missing full-screen permission is advisory: Android can still show a heads-up call alert. */
    fun ensure(activity: Activity): Boolean {
        val block = blocker(activity) ?: return true
        if (!block.stopsRole) return true
        address(activity, block)
        return false
    }

    fun address(activity: Activity) {
        val block = blocker(activity) ?: return
        address(activity, block)
    }

    private fun address(activity: Activity, block: Block) {
        when (block) {
            Block.POST -> ActivityCompat.requestPermissions(activity,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS), POST_REQUEST)
            Block.APP -> openSettings(activity, block, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
            Block.CHANNEL -> openSettings(activity, block, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL))
            Block.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                openSettings(activity, block, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.fromParts("package", activity.packageName, null)))
            }
        }
    }

    private fun openSettings(activity: Activity, block: Block, intent: Intent) {
        runCatching { activity.startActivity(intent) }.onFailure {
            runCatching { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.packageName, null))) }
                .onFailure { StudioUi.error(activity, block.guidance) }
        }
    }
}
