package com.aethertv.core.model

/** Classification of a TV input or destination source. */
enum class InputKind {
    HDMI,
    COMPOSITE,
    TUNER,
    ANDROID_HOME,
    OTHER
}

/** User-selectable vector icon type for an input source. */
enum class InputIcon(val key: String, val label: String) {
    GAMEPAD("gamepad", "Console / PS5"),
    DESKTOP("desktop", "PC / Desktop"),
    DISH("dish", "Dish / Set-Top Box"),
    HDMI("hdmi", "HDMI Port"),
    AV("av", "AV / Composite"),
    LIVE_TV("live_tv", "Live TV"),
    HOME("home", "Android TV Home");

    companion object {
        fun fromKey(key: String?): InputIcon =
            values().firstOrNull { it.key == key } ?: HDMI
    }
}

/** Represents a single switchable TV input (HDMI, AV, Live TV, or Android TV Home). */
data class TvInputItem(
    val id: String,
    val kind: InputKind,
    val systemLabel: String,
    val customLabel: String?,
    val icon: InputIcon,
    val hdmiPort: Int? = null,
    val cecDeviceLabel: String? = null,
    val isConnected: Boolean = true,
    val isActive: Boolean = false,
    val isHidden: Boolean = false,
    val order: Int = 100
) {
    val displayName: String
        get() = customLabel?.takeIf { it.isNotBlank() } ?: systemLabel
}

/** Represents an installed launchable TV or mobile application. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val isLeanback: Boolean,
    val isFavourite: Boolean = false,
    val isHidden: Boolean = false,
    val customOrder: Int = Int.MAX_VALUE,
    val lastUsedMs: Long = 0L
)

/** Reorderable/toggleable sections on the Home screen. */
enum class HomeSectionId(val key: String, val title: String) {
    QUICK_INPUTS("quick_inputs", "Inputs"),
    FAVOURITES("favourites", "Favourites"),
    RECENT_APPS("recent_apps", "Recently Used");

    companion object {
        fun fromKey(key: String?): HomeSectionId? =
            values().firstOrNull { it.key == key }
    }
}

/** Per-section Home visibility and ordering configuration. */
data class HomeSectionConfig(
    val id: HomeSectionId,
    val visible: Boolean = true
)

/** Background style preset for the Home screen. */
enum class WallpaperStyle(val key: String, val label: String) {
    USER_PHOTO("user_photo", "Cats Wallpaper (Downloads)"),
    OBSIDIAN("obsidian", "Pure Obsidian"),
    MIDNIGHT_GLOW("midnight_glow", "Midnight Ambient"),
    SLATE_AURORA("slate_aurora", "Deep Slate"),
    CUSTOM_IMAGE("custom_image", "Custom Image");

    companion object {
        fun fromKey(key: String?): WallpaperStyle =
            values().firstOrNull { it.key == key } ?: USER_PHOTO
    }
}

/** Cached weather snapshot (fetched only when enabled). */
data class WeatherInfo(
    val temperatureCelsius: Int,
    val conditionLabel: String,
    val locationName: String,
    val fetchedAtMs: Long
)

/** Per-input persisted user customization. */
data class InputPreference(
    val inputId: String,
    val customLabel: String? = null,
    val icon: InputIcon? = null,
    val order: Int? = null,
    val hidden: Boolean = false
)

/** Remote shortcut binding rule for optional Accessibility key handler. */
data class ShortcutRule(
    val keyCode: Int,
    val label: String,
    val targetPackage: String?,
    val actionType: ShortcutActionType
)

enum class ShortcutActionType {
    LAUNCH_APP,
    OPEN_OVERLAY,
    OPEN_INPUTS,
    OPEN_SETTINGS,
    OPEN_PICTURE_SETTINGS
}

/** Complete persisted launcher configuration. */
data class LauncherConfig(
    val showClock: Boolean = true,
    val showWeather: Boolean = false,
    val weatherCity: String = "Bengaluru",
    val weatherLat: Double = 12.9716,
    val weatherLon: Double = 77.5946,
    val showStatusBarPills: Boolean = true,
    val wallpaperStyle: WallpaperStyle = WallpaperStyle.USER_PHOTO,
    val customWallpaperPath: String? = null,
    val sections: List<HomeSectionConfig> = listOf(
        HomeSectionConfig(HomeSectionId.QUICK_INPUTS, true),
        HomeSectionConfig(HomeSectionId.FAVOURITES, true),
        HomeSectionConfig(HomeSectionId.RECENT_APPS, true)
    ),
    val favouritePackages: List<String> = listOf(
        "com.google.android.youtube.tv",
        "com.netflix.ninja",
        "com.amazon.amazonvideo.livingroom",
        "in.startv.hotstar",
        "com.apple.atve.androidtv.appletv",
        "com.crunchyroll.crunchyroid",
        "com.sonyliv",
        "com.jio.media.jiotvplus"
    ),
    val hiddenPackages: Set<String> = setOf(
        "com.mitv.livetv",
        "com.aethertv.launcher"
    ),
    val customAppOrder: List<String> = emptyList(),
    val inputPreferences: Map<String, InputPreference> = emptyMap(),
    val lastInputId: String? = null,
    val previousInputId: String? = null,
    val recentLaunchedPackages: List<String> = emptyList(),
    val accessibilityKeyFilterEnabled: Boolean = true,
    val volumePausesFilter: Boolean = true,
    val remoteShortcuts: Map<Int, ShortcutRule> = emptyMap()
)
