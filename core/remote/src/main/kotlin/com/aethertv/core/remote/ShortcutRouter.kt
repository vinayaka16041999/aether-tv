package com.aethertv.core.remote

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log

/**
 * Launches system settings, Xiaomi picture/sound controls, network settings,
 * and app details cleanly with safe fallbacks.
 */
object ShortcutRouter {
    private const val TAG = "ShortcutRouter"

    fun openAllSettings(context: Context): Boolean =
        tryStart(context, Intent(Settings.ACTION_SETTINGS))

    fun openNetworkSettings(context: Context): Boolean =
        tryStart(
            context,
            Intent().setClassName(
                "com.android.tv.settings",
                "com.android.tv.settings.connectivity.NetworkActivity"
            )
        ) || tryStart(context, Intent(Settings.ACTION_WIFI_SETTINGS))

    fun openPictureSettings(context: Context): Boolean =
        tryStart(context, Intent("com.mitv.settings.PICTURE_SETTINGS"))
            || tryStart(context, Intent(Settings.ACTION_DISPLAY_SETTINGS))

    fun openSoundSettings(context: Context): Boolean =
        tryStart(context, Intent(Settings.ACTION_SOUND_SETTINGS))
            || tryStart(
                context,
                Intent().setClassName(
                    "com.android.tv.settings",
                    "com.android.tv.settings.device.sound.SoundActivity"
                )
            )

    fun openBluetoothSettings(context: Context): Boolean =
        tryStart(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            || openAllSettings(context)

    fun openAppDetails(context: Context, packageName: String): Boolean =
        tryStart(
            context,
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )

    fun openAccessibilitySettings(context: Context): Boolean =
        tryStart(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            || openAllSettings(context)

    const val EXTRA_TOGGLE_OVERLAY = "com.aethertv.launcher.extra.TOGGLE_OVERLAY"

    fun openControlOverlay(context: Context, toggleIfOpen: Boolean = false): Boolean =
        tryStart(
            context,
            Intent(Intent.ACTION_ALL_APPS)
                .setPackage(context.packageName)
                .putExtra(EXTRA_TOGGLE_OVERLAY, toggleIfOpen)
        )

    fun openHome(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val resolvedPkg = context.packageManager
            .resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo
            ?.packageName
        if (resolvedPkg == null || resolvedPkg == "android") {
            intent.setPackage(context.packageName)
        }
        return tryStart(context, intent)
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Intent failed: $intent", t)
            false
        }
    }
}
