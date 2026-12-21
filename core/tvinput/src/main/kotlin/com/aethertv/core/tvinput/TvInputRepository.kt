package com.aethertv.core.tvinput

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.util.Log
import com.aethertv.core.model.InputIcon
import com.aethertv.core.model.InputKind
import com.aethertv.core.model.TvInputItem
import com.aethertv.core.prefs.ConfigRepository

/**
 * Discovers TV hardware inputs (HDMI, Composite/AV, Tuner), deduplicates HDMI-CEC child
 * inputs onto their canonical hardware ports, tracks active & previous sources, and executes
 * one-click input switching through Xiaomi LiveTV's Android TV Input Framework pipeline.
 */
class TvInputRepository(
    private val context: Context,
    private val configRepo: ConfigRepository
) {
    private val tvInputManager: TvInputManager? =
        context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager

    /**
     * Returns all physical TV inputs ordered by user preference.
     * @param includeHidden Whether hidden inputs should be returned (for Settings).
     * @param includeAndroidHome Whether a virtual "Android TV" destination is appended (for Overlay).
     * @param assumeOnLiveTv True when called from the overlay over LiveTV; false on HomeActivity.
     */
    fun getInputs(
        includeHidden: Boolean = false,
        includeAndroidHome: Boolean = false,
        assumeOnLiveTv: Boolean = true
    ): List<TvInputItem> {
        val cfg = configRepo.get()
        val liveStatus = LiveTvStatusClient.query(context)
        val rawInputs = runCatching { tvInputManager?.tvInputList.orEmpty() }.getOrDefault(emptyList())

        // Map CEC child labels (e.g. HDMI100004 -> parent HW4) so ports never duplicate.
        val cecChildrenByParent = mutableMapOf<String, String>()
        val hardwareInputs = mutableListOf<TvInputInfo>()
        for (info in rawInputs) {
            if (!isHardwarePassthroughOrTuner(info)) continue
            val parentId = info.parentId
            if (parentId != null) {
                val label = info.loadLabel(context)?.toString()?.trim()
                if (!label.isNullOrEmpty()) {
                    cecChildrenByParent[parentId] = label
                }
            } else {
                hardwareInputs += info
            }
        }

        // Resolve canonical active input ID if LiveTV is currently playing.
        val activeRawId = if (assumeOnLiveTv && liveStatus?.isPlaying == true) {
            resolveCanonicalId(liveStatus.inputId, rawInputs)
        } else {
            null
        }
        if (activeRawId != null) {
            configRepo.recordActiveInput(activeRawId)
        }

        val items = mutableListOf<TvInputItem>()
        var hasTunerAdded = false

        for (info in hardwareInputs) {
            val id = info.id
            val kind = classifyKind(info)
            // MediaTek registers two Tuner services (HW0, HW8); expose one clean Live TV entry.
            if (kind == InputKind.TUNER) {
                if (!hasTunerAdded) {
                    hasTunerAdded = true
                    items += buildLiveTvItem(
                        isActive = activeRawId == id || (assumeOnLiveTv && liveStatus?.isPlaying == true && liveStatus.isTv),
                        cfg = cfg
                    )
                }
                continue
            }

            val pref = cfg.inputPreferences[id]
            val sysLabel = info.loadCustomLabel(context)?.toString()?.takeIf { it.isNotBlank() }
                ?: info.loadLabel(context)?.toString()?.takeIf { it.isNotBlank() }
                ?: defaultSystemLabel(id, kind)

            val portNum = inferHdmiPort(id, sysLabel)
            val state = runCatching { tvInputManager?.getInputState(id) }.getOrNull()
            val isConnected = state == TvInputManager.INPUT_STATE_CONNECTED || kind == InputKind.COMPOSITE

            val defaultIcon = when (kind) {
                InputKind.COMPOSITE -> InputIcon.DISH
                InputKind.HDMI -> when (portNum) {
                    1 -> InputIcon.GAMEPAD
                    2 -> InputIcon.DESKTOP
                    else -> InputIcon.HDMI
                }
                else -> InputIcon.HDMI
            }

            val defaultOrder = when {
                portNum == 1 -> 0
                portNum == 2 -> 1
                kind == InputKind.COMPOSITE -> 2
                portNum == 3 -> 3
                else -> 50
            }

            val item = TvInputItem(
                id = id,
                kind = kind,
                systemLabel = sysLabel,
                customLabel = pref?.customLabel,
                icon = pref?.icon ?: defaultIcon,
                hdmiPort = portNum,
                cecDeviceLabel = cecChildrenByParent[id],
                isConnected = isConnected,
                isActive = activeRawId == id,
                isHidden = pref?.hidden ?: false,
                order = pref?.order ?: defaultOrder
            )
            if (includeHidden || !item.isHidden) {
                items += item
            }
        }

        if (!hasTunerAdded) {
            val liveTvItem = buildLiveTvItem(
                isActive = assumeOnLiveTv && liveStatus?.isPlaying == true && liveStatus.isTv,
                cfg = cfg
            )
            if (includeHidden || !liveTvItem.isHidden) {
                items += liveTvItem
            }
        }

        val sorted = items.sortedWith(compareBy<TvInputItem> { it.order }.thenBy { it.displayName }).toMutableList()
        if (includeAndroidHome) {
            sorted += TvInputItem(
                id = ConfigRepository.ANDROID_HOME_INPUT_ID,
                kind = InputKind.ANDROID_HOME,
                systemLabel = "Android TV",
                customLabel = "Android TV",
                icon = InputIcon.HOME,
                isConnected = true,
                isActive = liveStatus?.isPlaying != true || !assumeOnLiveTv,
                order = 999
            )
        }
        return sorted
    }

    /** Returns the previous input item for 1-click quick return, if available. */
    fun getPreviousReturnTarget(inputs: List<TvInputItem>): TvInputItem? {
        val cfg = configRepo.get()
        val activeId = inputs.firstOrNull { it.isActive }?.id
        val candidateId = when {
            cfg.previousInputId != null && cfg.previousInputId != activeId -> cfg.previousInputId
            cfg.lastInputId != null && cfg.lastInputId != activeId -> cfg.lastInputId
            else -> null
        }
        return candidateId?.let { id -> inputs.firstOrNull { it.id == id } }
    }

    /** Switches the television directly to [item]. */
    fun switchTo(item: TvInputItem): Boolean {
        return try {
            when (item.kind) {
                InputKind.ANDROID_HOME -> {
                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    }
                    val resolvedPkg = context.packageManager
                        .resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                        ?.activityInfo
                        ?.packageName
                    if (resolvedPkg == null || resolvedPkg == "android") {
                        homeIntent.setPackage(context.packageName)
                    }
                    context.startActivity(homeIntent)
                    true
                }
                InputKind.TUNER -> {
                    configRepo.recordActiveInput(item.id)
                    val launchIntent = context.packageManager.getLaunchIntentForPackage(LIVETV_PACKAGE)
                        ?: Intent(LIVETV_ACTION_LAUNCH).setPackage(LIVETV_PACKAGE)
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                    true
                }
                else -> {
                    configRepo.recordActiveInput(item.id)
                    val channelUri = TvContract.buildChannelUriForPassthroughInput(item.id)
                    val intent = Intent(Intent.ACTION_VIEW, channelUri).apply {
                        setPackage(LIVETV_PACKAGE)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (intent.resolveActivity(context.packageManager) != null) {
                        context.startActivity(intent)
                    } else {
                        intent.setPackage(null)
                        context.startActivity(intent)
                    }
                    true
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to switch to input ${item.id}", t)
            false
        }
    }

    /** Opens Xiaomi's native SelectInputActivity as a fallback/comparison diagnostic. */
    fun openSystemInputPicker(): Boolean {
        return runCatching {
            val intent = Intent("com.android.tv.action.VIEW_INPUTS").apply {
                setPackage(LIVETV_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun buildLiveTvItem(isActive: Boolean, cfg: com.aethertv.core.model.LauncherConfig): TvInputItem {
        val pref = cfg.inputPreferences[ConfigRepository.LIVE_TV_INPUT_ID]
        return TvInputItem(
            id = ConfigRepository.LIVE_TV_INPUT_ID,
            kind = InputKind.TUNER,
            systemLabel = "Live TV",
            customLabel = pref?.customLabel,
            icon = pref?.icon ?: InputIcon.LIVE_TV,
            isConnected = true,
            isActive = isActive,
            isHidden = pref?.hidden ?: false,
            order = pref?.order ?: 4
        )
    }

    private fun isHardwarePassthroughOrTuner(info: TvInputInfo): Boolean {
        val id = info.id
        return id.startsWith("com.mediatek.tvinput/") || info.isPassthroughInput
    }

    private fun classifyKind(info: TvInputInfo): InputKind = when (info.type) {
        TvInputInfo.TYPE_HDMI -> InputKind.HDMI
        TvInputInfo.TYPE_COMPOSITE -> InputKind.COMPOSITE
        TvInputInfo.TYPE_TUNER -> InputKind.TUNER
        else -> when {
            info.id.contains("HDMI", ignoreCase = true) -> InputKind.HDMI
            info.id.contains("Composite", ignoreCase = true) -> InputKind.COMPOSITE
            info.id.contains("Tuner", ignoreCase = true) -> InputKind.TUNER
            else -> InputKind.OTHER
        }
    }

    private fun resolveCanonicalId(rawId: String?, all: List<TvInputInfo>): String? {
        if (rawId.isNullOrBlank()) return null
        val match = all.firstOrNull { it.id == rawId }
        return match?.parentId ?: rawId
    }

    private fun inferHdmiPort(id: String, label: String): Int? = when {
        id.endsWith("/HW4") || label.contains("HDMI 1", ignoreCase = true) -> 1
        id.endsWith("/HW5") || label.contains("HDMI 2", ignoreCase = true) -> 2
        id.endsWith("/HW6") || label.contains("HDMI 3", ignoreCase = true) -> 3
        else -> null
    }

    private fun defaultSystemLabel(id: String, kind: InputKind): String = when {
        id.endsWith("/HW4") -> "HDMI 1"
        id.endsWith("/HW5") -> "HDMI 2"
        id.endsWith("/HW6") -> "HDMI 3"
        kind == InputKind.COMPOSITE -> "AV"
        kind == InputKind.TUNER -> "Live TV"
        else -> id.substringAfterLast('/')
    }

    companion object {
        private const val TAG = "TvInputRepository"
        const val LIVETV_PACKAGE = "com.mitv.livetv"
        private const val LIVETV_ACTION_LAUNCH = "com.mitv.livetv.LAUNCH"
    }
}
