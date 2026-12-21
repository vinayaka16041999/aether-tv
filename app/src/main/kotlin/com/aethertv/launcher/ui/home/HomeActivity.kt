package com.aethertv.launcher.ui.home

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aethertv.core.model.AppEntry
import com.aethertv.core.model.HomeSectionId
import com.aethertv.core.model.InputIcon
import com.aethertv.core.model.TvInputItem
import com.aethertv.core.model.WallpaperStyle
import com.aethertv.core.model.WeatherInfo
import com.aethertv.core.perf.PerfMonitor
import com.aethertv.core.remote.ShortcutRouter
import com.aethertv.launcher.AetherApplication
import com.aethertv.launcher.R
import com.aethertv.launcher.ui.common.FocusAnimator
import com.aethertv.launcher.ui.library.AppLibraryActivity
import com.aethertv.launcher.ui.overlay.ControlOverlayActivity
import com.aethertv.launcher.ui.settings.LauncherSettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Primary minimalist Android TV Home screen.
 * Designed for instant cold start, 60 fps D-pad focus, and immediate access to HDMI inputs & apps.
 */
class HomeActivity : AppCompatActivity() {

    private val app by lazy { application as AetherApplication }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val clockHandler = Handler(Looper.getMainLooper())

    private lateinit var homeRoot: FrameLayout
    private lateinit var ivWallpaper: ImageView
    private lateinit var vWallpaperScrim: View
    private lateinit var headerClockBlock: View
    private lateinit var headerPillsBlock: View
    private lateinit var tvClock: TextView
    private lateinit var tvDateWeather: TextView
    private lateinit var tvPillInputs: TextView
    private lateinit var tvPillWifi: TextView
    private lateinit var sectionsContainer: LinearLayout

    private var packageReceiver: BroadcastReceiver? = null
    private var timeTickReceiver: BroadcastReceiver? = null
    private var weatherJob: Job? = null
    private var renderJob: Job? = null
    private var latestWeather: WeatherInfo? = null
    private var firstFocusableContentView: View? = null
    private var initialFocusApplied = false
    private var renderedSignature: String = ""
    private var renderedWallpaperKey: String = ""
    private var inputAdapter: HomeInputAdapter? = null
    private var favsAdapter: HomeAppAdapter? = null
    private var recentsAdapter: HomeAppAdapter? = null

    private val dateFormat = SimpleDateFormat("EEEE, MMM d", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)

        homeRoot = findViewById(R.id.homeRoot)
        ivWallpaper = findViewById(R.id.ivWallpaper)
        vWallpaperScrim = findViewById(R.id.vWallpaperScrim)
        headerClockBlock = findViewById(R.id.headerClockBlock)
        headerPillsBlock = findViewById(R.id.headerPillsBlock)
        tvClock = findViewById(R.id.tvHomeClock)
        tvDateWeather = findViewById(R.id.tvHomeDateWeather)
        tvPillInputs = findViewById(R.id.tvPillInputs)
        tvPillWifi = findViewById(R.id.tvPillWifi)
        sectionsContainer = findViewById(R.id.sectionsContainer)

        homeRoot.doOnPreDraw { PerfMonitor.markFirstHomeFrame() }

        setupHeaderPills()
        packageReceiver = app.appRepo.registerPackageReceiver {
            runOnUiThread { renderHome() }
        }
        registerTimeReceiver()
    }

    override fun onResume() {
        super.onResume()
        renderHome()
        refreshWeatherIfEnabled()
    }

    override fun onDestroy() {
        packageReceiver?.let { runCatching { unregisterReceiver(it) } }
        timeTickReceiver?.let { runCatching { unregisterReceiver(it) } }
        clockHandler.removeCallbacksAndMessages(null)
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onBackPressed() {
        // Pressing Back on the Home launcher must never exit Home.
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            startActivity(Intent(this, ControlOverlayActivity::class.java))
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupHeaderPills() {
        val pillInputs = findViewById<View>(R.id.pillInputs)
        val pillWifi = findViewById<View>(R.id.pillWifi)
        val pillLibrary = findViewById<View>(R.id.pillLibrary)
        val pillSettings = findViewById<View>(R.id.pillSettings)

        listOf(pillInputs, pillWifi, pillLibrary, pillSettings).forEach {
            FocusAnimator.attach(it, scaleFocused = 1.05f, elevationFocused = 8f)
        }

        pillInputs.setOnClickListener {
            startActivity(Intent(this, ControlOverlayActivity::class.java))
        }
        pillWifi.setOnClickListener {
            ShortcutRouter.openNetworkSettings(this)
        }
        pillLibrary.setOnClickListener {
            startActivity(Intent(this, AppLibraryActivity::class.java))
        }
        pillSettings.setOnClickListener {
            startActivity(Intent(this, LauncherSettingsActivity::class.java))
        }
        pillSettings.setOnLongClickListener {
            ShortcutRouter.openAllSettings(this)
            true
        }
    }

    private fun renderHome() {
        val cfg = app.configRepo.get()
        applyWallpaper(cfg.wallpaperStyle, cfg.customWallpaperPath)

        headerClockBlock.visibility = if (cfg.showClock) View.VISIBLE else View.INVISIBLE
        headerPillsBlock.visibility = if (cfg.showStatusBarPills) View.VISIBLE else View.GONE
        updateClockAndDate()

        renderJob?.cancel()
        renderJob = uiScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val inputs = app.tvInputRepo.getInputs(
                    includeHidden = false,
                    includeAndroidHome = false,
                    assumeOnLiveTv = false
                )
                val showFavs = cfg.sections.any { it.id == HomeSectionId.FAVOURITES && it.visible }
                val showRecents = cfg.sections.any { it.id == HomeSectionId.RECENT_APPS && it.visible }
                val favs = if (showFavs) app.appRepo.getFavouriteApps() else emptyList()
                val recents = if (showRecents) app.appRepo.getRecentApps(limit = 6) else emptyList()
                for (entry in favs.take(6)) {
                    app.appRepo.loadBannerOrIcon(entry.packageName, preferBanner = true)
                }
                val wifiLabel = resolveNetworkLabel()
                Triple(inputs, favs to recents, wifiLabel)
            }

            val inputs = loaded.first
            val (favs, recents) = loaded.second
            val wifiLabel = loaded.third

            val lastInput = cfg.lastInputId?.let { id -> inputs.firstOrNull { it.id == id } }
            tvPillInputs.text = if (lastInput != null) "Inputs · ${lastInput.displayName}" else "Inputs"
            tvPillWifi.text = wifiLabel

            val newSignature = cfg.sections
                .filter { it.visible }
                .filter { section ->
                    when (section.id) {
                        HomeSectionId.QUICK_INPUTS -> inputs.isNotEmpty()
                        HomeSectionId.FAVOURITES -> true
                        HomeSectionId.RECENT_APPS -> recents.isNotEmpty()
                    }
                }
                .joinToString(",") { it.id.name }

            if (newSignature == renderedSignature && renderedSignature.isNotEmpty()) {
                inputAdapter?.submitList(inputs)
                favsAdapter?.submitList(favs)
                recentsAdapter?.submitList(recents)
                return@launch
            }

            renderedSignature = newSignature
            sectionsContainer.removeAllViews()
            firstFocusableContentView = null
            inputAdapter = null
            favsAdapter = null
            recentsAdapter = null

            for (section in cfg.sections) {
                if (!section.visible) continue
                when (section.id) {
                    HomeSectionId.QUICK_INPUTS -> addInputsSection(inputs)
                    HomeSectionId.FAVOURITES -> addFavouritesSection(favs)
                    HomeSectionId.RECENT_APPS -> addRecentsSection(recents)
                }
            }

            if (!initialFocusApplied || currentFocus == null) {
                initialFocusApplied = true
                sectionsContainer.post {
                    val target = firstFocusableContentView
                    if (target is RecyclerView) {
                        (target.getChildAt(0) ?: target).requestFocus()
                    } else {
                        target?.requestFocus() ?: findViewById<View>(R.id.pillInputs).requestFocus()
                    }
                }
            }
        }
    }

    private fun addInputsSection(inputs: List<TvInputItem>) {
        if (inputs.isEmpty()) return
        val row = createSectionRow("INPUTS")
        val rv = row.findViewById<RecyclerView>(R.id.rvSectionRow)
        val adapter = HomeInputAdapter(
            onClick = { item -> app.tvInputRepo.switchTo(item) },
            onLongClick = { item -> showInputQuickMenu(item) }
        )
        inputAdapter = adapter
        rv.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rv.adapter = adapter
        adapter.submitList(inputs)
        sectionsContainer.addView(row)
        if (firstFocusableContentView == null) {
            firstFocusableContentView = rv
        }
    }

    private fun addFavouritesSection(favs: List<AppEntry>) {
        val row = createSectionRow("FAVOURITES", useDockBand = false)
        val rv = row.findViewById<RecyclerView>(R.id.rvSectionRow)
        val adapter = HomeAppAdapter(
            includeAllAppsTile = true,
            getCachedBanner = { pkg -> app.appRepo.getCachedBannerOrIcon(pkg, preferBanner = true) },
            loadBanner = { pkg -> app.appRepo.loadBannerOrIcon(pkg, preferBanner = true) },
            onAppClick = { entry -> app.appRepo.launchApp(entry.packageName) },
            onAppLongClick = { entry -> showFavouriteContextMenu(entry) },
            onAllAppsClick = { startActivity(Intent(this, AppLibraryActivity::class.java)) }
        )
        favsAdapter = adapter
        rv.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rv.adapter = adapter
        adapter.submitList(favs)
        sectionsContainer.addView(row)
        if (firstFocusableContentView == null) {
            firstFocusableContentView = rv
        }
    }

    private fun addRecentsSection(recents: List<AppEntry>) {
        if (recents.isEmpty()) return
        val row = createSectionRow("RECENTLY USED")
        val rv = row.findViewById<RecyclerView>(R.id.rvSectionRow)
        val adapter = HomeAppAdapter(
            includeAllAppsTile = false,
            getCachedBanner = { pkg -> app.appRepo.getCachedBannerOrIcon(pkg, preferBanner = true) },
            loadBanner = { pkg -> app.appRepo.loadBannerOrIcon(pkg, preferBanner = true) },
            onAppClick = { entry -> app.appRepo.launchApp(entry.packageName) },
            onAppLongClick = { entry -> showFavouriteContextMenu(entry) },
            onAllAppsClick = {}
        )
        recentsAdapter = adapter
        rv.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rv.adapter = adapter
        adapter.submitList(recents)
        sectionsContainer.addView(row)
        if (firstFocusableContentView == null) {
            firstFocusableContentView = rv
        }
    }

    private fun createSectionRow(title: String, useDockBand: Boolean = false): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

        val label = TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.08f
            setTextColor(getColor(R.color.text_secondary))
            setShadowLayer(4f, 0f, 1f, 0xCC000000.toInt())
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
                marginStart = dp(2)
            }
        }
        container.addView(label)

        val rv = RecyclerView(this).apply {
            id = R.id.rvSectionRow
            clipChildren = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (useDockBand) {
                setBackgroundResource(R.drawable.bg_dock_band)
                setPadding(dp(14), dp(12), dp(14), dp(10))
            }
        }
        container.addView(rv)
        return container
    }

    private fun applyWallpaper(style: WallpaperStyle, customPath: String?) {
        val key = "${style.name}:${customPath.orEmpty()}"
        if (key == renderedWallpaperKey) return
        renderedWallpaperKey = key
        ivWallpaper.visibility = View.GONE
        vWallpaperScrim.visibility = View.GONE
        when (style) {
            WallpaperStyle.USER_PHOTO -> {
                ivWallpaper.setImageResource(R.drawable.bg_wallpaper_user)
                ivWallpaper.visibility = View.VISIBLE
                vWallpaperScrim.visibility = View.VISIBLE
            }
            WallpaperStyle.OBSIDIAN -> homeRoot.setBackgroundColor(getColor(R.color.bg_obsidian))
            WallpaperStyle.MIDNIGHT_GLOW -> homeRoot.setBackgroundResource(R.drawable.bg_wallpaper_midnight)
            WallpaperStyle.SLATE_AURORA -> homeRoot.setBackgroundResource(R.drawable.bg_wallpaper_slate)
            WallpaperStyle.CUSTOM_IMAGE -> {
                val file = customPath?.let { File(it) }
                if (file != null && file.exists()) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
                    if (bmp != null) {
                        ivWallpaper.setImageBitmap(bmp)
                        ivWallpaper.visibility = View.VISIBLE
                        vWallpaperScrim.visibility = View.VISIBLE
                        return
                    }
                }
                homeRoot.setBackgroundResource(R.drawable.bg_wallpaper_midnight)
            }
        }
    }

    private fun updateClockAndDate() {
        val now = Date()
        val pattern = if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a"
        tvClock.text = SimpleDateFormat(pattern, Locale.getDefault()).format(now)

        val datePart = dateFormat.format(now)
        val weather = if (app.configRepo.get().showWeather) latestWeather else null
        tvDateWeather.text = if (weather != null) {
            "$datePart  ·  ${weather.temperatureCelsius}°C ${weather.conditionLabel}"
        } else {
            datePart
        }
    }

    private fun refreshWeatherIfEnabled() {
        val cfg = app.configRepo.get()
        if (!cfg.showWeather) return
        weatherJob?.cancel()
        weatherJob = uiScope.launch {
            latestWeather = app.weatherRepo.getWeatherIfFreshOrFetch(
                city = cfg.weatherCity,
                lat = cfg.weatherLat,
                lon = cfg.weatherLon
            )
            updateClockAndDate()
        }
    }

    private fun registerTimeReceiver() {
        timeTickReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                updateClockAndDate()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        registerReceiver(timeTickReceiver, filter)
    }

    private fun resolveNetworkLabel(): String {
        return runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return "Offline"
            val caps = cm.getNetworkCapabilities(net) ?: return "Offline"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    val ssid = wm.connectionInfo?.ssid?.trim('"')
                    if (!ssid.isNullOrBlank() && ssid != "<unknown ssid>") ssid else "Wi-Fi"
                }
                else -> "Connected"
            }
        }.getOrDefault("Network")
    }

    private fun showInputQuickMenu(item: TvInputItem) {
        val options = arrayOf("Switch to ${item.displayName}", "Rename Input", "Change Icon")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(item.displayName)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> app.tvInputRepo.switchTo(item)
                    1 -> promptRenameInput(item)
                    2 -> promptChangeIcon(item)
                }
            }
            .show()
    }

    private fun promptRenameInput(item: TvInputItem) {
        val input = EditText(this).apply { setText(item.displayName) }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Rename ${item.systemLabel}")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                app.configRepo.setInputLabel(item.id, input.text.toString())
                renderHome()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptChangeIcon(item: TvInputItem) {
        val icons = InputIcon.values()
        val labels = icons.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select Icon for ${item.displayName}")
            .setItems(labels) { _, which ->
                app.configRepo.updateInputPreference(item.id, icon = icons[which])
                renderHome()
            }
            .show()
    }

    private fun showFavouriteContextMenu(entry: AppEntry) {
        val isFav = entry.isFavourite
        val options = if (isFav) {
            arrayOf("Open", "Move Left", "Move Right", "Remove from Favourites", "Hide App", "App Info")
        } else {
            arrayOf("Open", "Add to Favourites", "Hide App", "App Info")
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(entry.label)
            .setItems(options) { _, which ->
                if (isFav) {
                    when (which) {
                        0 -> app.appRepo.launchApp(entry.packageName)
                        1 -> { app.configRepo.moveFavourite(entry.packageName, -1); renderHome() }
                        2 -> { app.configRepo.moveFavourite(entry.packageName, +1); renderHome() }
                        3 -> { app.configRepo.toggleFavourite(entry.packageName); renderHome() }
                        4 -> { app.configRepo.setAppHidden(entry.packageName, true); renderHome() }
                        5 -> ShortcutRouter.openAppDetails(this, entry.packageName)
                    }
                } else {
                    when (which) {
                        0 -> app.appRepo.launchApp(entry.packageName)
                        1 -> { app.configRepo.toggleFavourite(entry.packageName); renderHome() }
                        2 -> { app.configRepo.setAppHidden(entry.packageName, true); renderHome() }
                        3 -> ShortcutRouter.openAppDetails(this, entry.packageName)
                    }
                }
            }
            .show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
