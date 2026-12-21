package com.aethertv.core.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.aethertv.core.model.ShortcutActionType
import com.aethertv.core.prefs.ConfigRepository

/**
 * Optional accessibility key helper for restoring remote buttons (e.g. YouTube 190, Settings 176)
 * when stock Google TV launcherx is disabled.
 *
 * Disabled by default so native Volume Up/Down hold-repeat runs unimpeded. When enabled, uses a
 * 4-second volume-pause mitigation: pressing Volume temporarily clears key filtering so held
 * volume ramps cleanly, then re-enables filtering after 4 seconds of inactivity.
 *
 * Note: Long-press Home (ALL_APPS) works natively via PhoneWindowManager and does NOT require this service.
 */
class RemoteKeyAccessibilityService : AccessibilityService() {

    private lateinit var configRepo: ConfigRepository
    private val handler = Handler(Looper.getMainLooper())
    private var filterPausedForVolume = false

    private val resumeFilterRunnable = Runnable {
        filterPausedForVolume = false
        applyFilterFlag()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        configRepo = ConfigRepository.shared(this)
        applyFilterFlag()
        Log.i(TAG, "RemoteKeyAccessibilityService connected; filter=${configRepo.get().accessibilityKeyFilterEnabled}, rules=${configRepo.get().remoteShortcuts.keys}")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not used; key interception only.
    }

    override fun onInterrupt() {
        handler.removeCallbacks(resumeFilterRunnable)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val cfg = configRepo.get()
        if (!cfg.accessibilityKeyFilterEnabled || filterPausedForVolume) {
            return false
        }

        val keyCode = event.keyCode
        // Volume keys: pause key filtering briefly so held volume repeats smoothly.
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (cfg.volumePausesFilter && event.action == KeyEvent.ACTION_DOWN) {
                pauseFilterForVolume()
            }
            return false
        }

        // Never intercept navigation, Home, Back, Power, or OK.
        if (isProtectedNavigationKey(keyCode)) return false

        val rule = cfg.remoteShortcuts[keyCode] ?: return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            executeShortcut(rule.actionType, rule.targetPackage)
        }
        return true
    }

    private fun executeShortcut(actionType: ShortcutActionType, targetPackage: String?) {
        when (actionType) {
            ShortcutActionType.OPEN_SETTINGS -> ShortcutRouter.openAllSettings(this)
            ShortcutActionType.OPEN_OVERLAY,
            ShortcutActionType.OPEN_INPUTS -> ShortcutRouter.openControlOverlay(this, toggleIfOpen = true)
            ShortcutActionType.OPEN_PICTURE_SETTINGS -> ShortcutRouter.openPictureSettings(this)
            ShortcutActionType.LAUNCH_APP -> {
                val pkg = targetPackage ?: return
                val launch = packageManager.getLeanbackLaunchIntentForPackage(pkg)
                    ?: packageManager.getLaunchIntentForPackage(pkg)
                    ?: return
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startActivity(launch) }
            }
        }
    }

    private fun pauseFilterForVolume() {
        filterPausedForVolume = true
        applyFilterFlag()
        handler.removeCallbacks(resumeFilterRunnable)
        handler.postDelayed(resumeFilterRunnable, VOLUME_PAUSE_MS)
    }

    private fun applyFilterFlag() {
        val info = serviceInfo ?: AccessibilityServiceInfo()
        val shouldFilter = configRepo.get().accessibilityKeyFilterEnabled && !filterPausedForVolume
        info.flags = if (shouldFilter) {
            info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        } else {
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        }
        runCatching { serviceInfo = info }
        Log.i(TAG, "applyFilterFlag shouldFilter=$shouldFilter flags=${info.flags}")
    }

    private fun isProtectedNavigationKey(code: Int): Boolean = code in setOf(
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_VOLUME_MUTE
    )

    companion object {
        private const val TAG = "RemoteKeyA11yService"
        private const val VOLUME_PAUSE_MS = 4000L
    }
}
