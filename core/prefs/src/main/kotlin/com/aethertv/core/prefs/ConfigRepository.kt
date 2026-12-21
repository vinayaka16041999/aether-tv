package com.aethertv.core.prefs

import android.content.Context
import android.content.SharedPreferences
import com.aethertv.core.model.HomeSectionConfig
import com.aethertv.core.model.HomeSectionId
import com.aethertv.core.model.InputIcon
import com.aethertv.core.model.InputPreference
import com.aethertv.core.model.LauncherConfig
import com.aethertv.core.model.ShortcutActionType
import com.aethertv.core.model.ShortcutRule
import com.aethertv.core.model.WallpaperStyle
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Atomic, zero-reflection JSON preferences store for [LauncherConfig].
 * Keeps memory and startup overhead negligible on 1.8 GB RAM TV hardware.
 */
class ConfigRepository(context: Context) {

    fun interface Listener {
        fun onConfigChanged(config: LauncherConfig)
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    private var cachedConfig: LauncherConfig = loadInternal()

    fun get(): LauncherConfig = cachedConfig

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    @Synchronized
    fun update(transform: (LauncherConfig) -> LauncherConfig): LauncherConfig {
        val updated = transform(cachedConfig)
        cachedConfig = updated
        saveInternal(updated)
        listeners.forEach { it.onConfigChanged(updated) }
        return updated
    }

    fun recordActiveInput(inputId: String) {
        if (inputId == ANDROID_HOME_INPUT_ID) return
        update { cfg ->
            if (cfg.lastInputId == inputId) {
                cfg
            } else {
                val prev = cfg.lastInputId ?: cfg.previousInputId
                cfg.copy(lastInputId = inputId, previousInputId = prev)
            }
        }
    }

    fun updateInputPreference(
        inputId: String,
        customLabel: String? = null,
        icon: InputIcon? = null,
        hidden: Boolean? = null,
        order: Int? = null
    ) {
        update { cfg ->
            val current = cfg.inputPreferences[inputId] ?: InputPreference(inputId)
            val next = current.copy(
                customLabel = customLabel ?: current.customLabel,
                icon = icon ?: current.icon,
                hidden = hidden ?: current.hidden,
                order = order ?: current.order
            )
            cfg.copy(inputPreferences = cfg.inputPreferences + (inputId to next))
        }
    }

    fun setInputLabel(inputId: String, label: String?) {
        update { cfg ->
            val current = cfg.inputPreferences[inputId] ?: InputPreference(inputId)
            val next = current.copy(customLabel = label?.trim()?.takeIf { it.isNotEmpty() })
            cfg.copy(inputPreferences = cfg.inputPreferences + (inputId to next))
        }
    }

    fun moveInputOrder(orderedIds: List<String>) {
        update { cfg ->
            val map = cfg.inputPreferences.toMutableMap()
            orderedIds.forEachIndexed { idx, id ->
                val cur = map[id] ?: InputPreference(id)
                map[id] = cur.copy(order = idx)
            }
            cfg.copy(inputPreferences = map)
        }
    }

    fun toggleFavourite(packageName: String) {
        update { cfg ->
            val next = if (packageName in cfg.favouritePackages) {
                cfg.favouritePackages - packageName
            } else {
                cfg.favouritePackages + packageName
            }
            cfg.copy(favouritePackages = next)
        }
    }

    fun moveFavourite(packageName: String, delta: Int) {
        update { cfg ->
            val list = cfg.favouritePackages.toMutableList()
            val idx = list.indexOf(packageName)
            if (idx == -1) return@update cfg
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return@update cfg
            list.removeAt(idx)
            list.add(target, packageName)
            cfg.copy(favouritePackages = list)
        }
    }

    fun setAppHidden(packageName: String, hidden: Boolean) {
        update { cfg ->
            val nextHidden = if (hidden) cfg.hiddenPackages + packageName else cfg.hiddenPackages - packageName
            val nextFavs = if (hidden) cfg.favouritePackages - packageName else cfg.favouritePackages
            cfg.copy(hiddenPackages = nextHidden, favouritePackages = nextFavs)
        }
    }

    fun recordAppLaunch(packageName: String) {
        if (packageName == "com.aethertv.launcher") return
        update { cfg ->
            val next = (listOf(packageName) + cfg.recentLaunchedPackages.filterNot { it == packageName })
                .take(MAX_RECENT_APPS)
            cfg.copy(recentLaunchedPackages = next)
        }
    }

    fun toggleSection(id: HomeSectionId) {
        update { cfg ->
            val next = cfg.sections.map {
                if (it.id == id) it.copy(visible = !it.visible) else it
            }
            cfg.copy(sections = next)
        }
    }

    fun moveSection(id: HomeSectionId, delta: Int) {
        update { cfg ->
            val list = cfg.sections.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx == -1) return@update cfg
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return@update cfg
            val item = list.removeAt(idx)
            list.add(target, item)
            cfg.copy(sections = list)
        }
    }

    fun resetToDefaults() {
        val fresh = defaultConfigForMoor2()
        cachedConfig = fresh
        saveInternal(fresh)
        listeners.forEach { it.onConfigChanged(fresh) }
    }

    private fun loadInternal(): LauncherConfig {
        val raw = prefs.getString(KEY_CONFIG_JSON, null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultConfigForMoor2()
            saveInternal(defaults)
            prefs.edit().putBoolean(KEY_USER_WALLPAPER_MIGRATED, true).apply()
            return defaults
        }
        var parsed = runCatching { decode(JSONObject(raw)) }.getOrElse { defaultConfigForMoor2() }
        var dirty = false
        if (!prefs.getBoolean(KEY_USER_WALLPAPER_MIGRATED, false)) {
            parsed = parsed.copy(wallpaperStyle = WallpaperStyle.USER_PHOTO)
            prefs.edit().putBoolean(KEY_USER_WALLPAPER_MIGRATED, true).apply()
            dirty = true
        }
        if (!prefs.getBoolean(KEY_PATCHWALL_SHORTCUT_MIGRATED, false)) {
            parsed = parsed.copy(
                accessibilityKeyFilterEnabled = true,
                remoteShortcuts = mapOf(
                    192 to ShortcutRule(192, "PatchWall", null, ShortcutActionType.OPEN_OVERLAY)
                )
            )
            prefs.edit().putBoolean(KEY_PATCHWALL_SHORTCUT_MIGRATED, true).apply()
            dirty = true
        }
        if (dirty) {
            saveInternal(parsed)
        }
        return parsed
    }

    private fun saveInternal(config: LauncherConfig) {
        prefs.edit().putString(KEY_CONFIG_JSON, encode(config).toString()).apply()
    }

    private fun encode(cfg: LauncherConfig): JSONObject = JSONObject().apply {
        put("showClock", cfg.showClock)
        put("showWeather", cfg.showWeather)
        put("weatherCity", cfg.weatherCity)
        put("weatherLat", cfg.weatherLat)
        put("weatherLon", cfg.weatherLon)
        put("showStatusBarPills", cfg.showStatusBarPills)
        put("wallpaperStyle", cfg.wallpaperStyle.key)
        put("customWallpaperPath", cfg.customWallpaperPath ?: "")
        put("lastInputId", cfg.lastInputId ?: "")
        put("previousInputId", cfg.previousInputId ?: "")
        put("accessibilityKeyFilterEnabled", cfg.accessibilityKeyFilterEnabled)
        put("volumePausesFilter", cfg.volumePausesFilter)

        put("sections", JSONArray().apply {
            cfg.sections.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id.key)
                    put("visible", s.visible)
                })
            }
        })
        put("favouritePackages", JSONArray(cfg.favouritePackages))
        put("hiddenPackages", JSONArray(cfg.hiddenPackages.toList()))
        put("customAppOrder", JSONArray(cfg.customAppOrder))
        put("recentLaunchedPackages", JSONArray(cfg.recentLaunchedPackages))

        put("inputPreferences", JSONArray().apply {
            cfg.inputPreferences.values.forEach { p ->
                put(JSONObject().apply {
                    put("inputId", p.inputId)
                    p.customLabel?.let { put("customLabel", it) }
                    p.icon?.let { put("icon", it.key) }
                    p.order?.let { put("order", it) }
                    put("hidden", p.hidden)
                })
            }
        })

        put("remoteShortcuts", JSONArray().apply {
            cfg.remoteShortcuts.values.forEach { r ->
                put(JSONObject().apply {
                    put("keyCode", r.keyCode)
                    put("label", r.label)
                    r.targetPackage?.let { put("targetPackage", it) }
                    put("actionType", r.actionType.name)
                })
            }
        })
    }

    private fun decode(obj: JSONObject): LauncherConfig {
        val base = defaultConfigForMoor2()
        val sectionsArr = obj.optJSONArray("sections")
        val sections = if (sectionsArr != null && sectionsArr.length() > 0) {
            buildList {
                for (i in 0 until sectionsArr.length()) {
                    val item = sectionsArr.optJSONObject(i) ?: continue
                    val id = HomeSectionId.fromKey(item.optString("id")) ?: continue
                    add(HomeSectionConfig(id, item.optBoolean("visible", true)))
                }
                HomeSectionId.values().forEach { id ->
                    if (none { it.id == id }) add(HomeSectionConfig(id, true))
                }
            }
        } else base.sections

        val inputPrefsMap = mutableMapOf<String, InputPreference>()
        val ipArr = obj.optJSONArray("inputPreferences")
        if (ipArr != null) {
            for (i in 0 until ipArr.length()) {
                val item = ipArr.optJSONObject(i) ?: continue
                val id = item.optString("inputId").takeIf { it.isNotBlank() } ?: continue
                inputPrefsMap[id] = InputPreference(
                    inputId = id,
                    customLabel = item.optString("customLabel").takeIf { it.isNotBlank() },
                    icon = item.optString("icon").takeIf { it.isNotBlank() }?.let { InputIcon.fromKey(it) },
                    order = if (item.has("order")) item.optInt("order") else null,
                    hidden = item.optBoolean("hidden", false)
                )
            }
        }

        val shortcutsMap = mutableMapOf<Int, ShortcutRule>()
        val scArr = obj.optJSONArray("remoteShortcuts")
        if (scArr != null) {
            for (i in 0 until scArr.length()) {
                val item = scArr.optJSONObject(i) ?: continue
                val kc = item.optInt("keyCode", 0)
                if (kc <= 0) continue
                val action = runCatching {
                    ShortcutActionType.valueOf(item.optString("actionType"))
                }.getOrDefault(ShortcutActionType.LAUNCH_APP)
                shortcutsMap[kc] = ShortcutRule(
                    keyCode = kc,
                    label = item.optString("label"),
                    targetPackage = item.optString("targetPackage").takeIf { it.isNotBlank() },
                    actionType = action
                )
            }
        }

        return LauncherConfig(
            showClock = obj.optBoolean("showClock", base.showClock),
            showWeather = obj.optBoolean("showWeather", base.showWeather),
            weatherCity = obj.optString("weatherCity", base.weatherCity),
            weatherLat = obj.optDouble("weatherLat", base.weatherLat),
            weatherLon = obj.optDouble("weatherLon", base.weatherLon),
            showStatusBarPills = obj.optBoolean("showStatusBarPills", base.showStatusBarPills),
            wallpaperStyle = WallpaperStyle.fromKey(obj.optString("wallpaperStyle")),
            customWallpaperPath = obj.optString("customWallpaperPath").takeIf { it.isNotBlank() },
            sections = sections,
            favouritePackages = obj.optJSONArray("favouritePackages")?.toStringList() ?: base.favouritePackages,
            hiddenPackages = obj.optJSONArray("hiddenPackages")?.toStringList()?.toSet() ?: base.hiddenPackages,
            customAppOrder = obj.optJSONArray("customAppOrder")?.toStringList() ?: emptyList(),
            inputPreferences = if (inputPrefsMap.isEmpty()) base.inputPreferences else inputPrefsMap,
            lastInputId = obj.optString("lastInputId").takeIf { it.isNotBlank() },
            previousInputId = obj.optString("previousInputId").takeIf { it.isNotBlank() },
            recentLaunchedPackages = obj.optJSONArray("recentLaunchedPackages")?.toStringList() ?: emptyList(),
            accessibilityKeyFilterEnabled = obj.optBoolean("accessibilityKeyFilterEnabled", false),
            volumePausesFilter = obj.optBoolean("volumePausesFilter", true),
            remoteShortcuts = if (shortcutsMap.isEmpty()) base.remoteShortcuts else shortcutsMap
        )
    }

    private fun JSONArray.toStringList(): List<String> = buildList(length()) {
        for (i in 0 until length()) {
            optString(i).takeIf { it.isNotBlank() }?.let(::add)
        }
    }

    companion object {
        private const val PREFS_NAME = "aether_tv_prefs"
        private const val KEY_CONFIG_JSON = "launcher_config_v1"
        private const val KEY_USER_WALLPAPER_MIGRATED = "user_wallpaper_migrated_v1"
        private const val KEY_PATCHWALL_SHORTCUT_MIGRATED = "patchwall_shortcut_migrated_v2"
        private const val MAX_RECENT_APPS = 12
        const val ANDROID_HOME_INPUT_ID = "aether://android_home"
        const val LIVE_TV_INPUT_ID = "aether://live_tv"

        @Volatile
        private var instance: ConfigRepository? = null

        fun shared(context: Context): ConfigRepository =
            instance ?: synchronized(this) {
                instance ?: ConfigRepository(context.applicationContext).also { instance = it }
            }

        /**
         * Pre-populated hardware input defaults tailored for MiTV-MOOR2:
         * HDMI 1 -> PS5, HDMI 2 -> PC, AV -> Dish TV, HDMI 3 -> HDMI 3, Live TV.
         * All names, icons, visibility, and order remain fully editable in Settings.
         */
        fun defaultConfigForMoor2(): LauncherConfig {
            val defaults = mapOf(
                "com.mediatek.tvinput/.hdmi.HDMIInputService/HW4" to InputPreference(
                    inputId = "com.mediatek.tvinput/.hdmi.HDMIInputService/HW4",
                    customLabel = "PS5",
                    icon = InputIcon.GAMEPAD,
                    order = 0
                ),
                "com.mediatek.tvinput/.hdmi.HDMIInputService/HW5" to InputPreference(
                    inputId = "com.mediatek.tvinput/.hdmi.HDMIInputService/HW5",
                    customLabel = "PC",
                    icon = InputIcon.DESKTOP,
                    order = 1
                ),
                "com.mediatek.tvinput/.composite.CompositeInputService/HW1" to InputPreference(
                    inputId = "com.mediatek.tvinput/.composite.CompositeInputService/HW1",
                    customLabel = "Dish TV",
                    icon = InputIcon.DISH,
                    order = 2
                ),
                "com.mediatek.tvinput/.hdmi.HDMIInputService/HW6" to InputPreference(
                    inputId = "com.mediatek.tvinput/.hdmi.HDMIInputService/HW6",
                    customLabel = "HDMI 3",
                    icon = InputIcon.HDMI,
                    order = 3
                ),
                LIVE_TV_INPUT_ID to InputPreference(
                    inputId = LIVE_TV_INPUT_ID,
                    customLabel = "Live TV",
                    icon = InputIcon.LIVE_TV,
                    order = 4,
                    hidden = false
                )
            )
            val defaultShortcuts = mapOf(
                192 to ShortcutRule(192, "PatchWall", null, ShortcutActionType.OPEN_OVERLAY)
            )
            return LauncherConfig(
                inputPreferences = defaults,
                remoteShortcuts = defaultShortcuts
            )
        }
    }
}
