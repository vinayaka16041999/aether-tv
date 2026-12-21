package com.aethertv.launcher.ui.settings

import android.app.AlertDialog
import android.content.ComponentName
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aethertv.core.model.HomeSectionId
import com.aethertv.core.model.InputIcon
import com.aethertv.core.model.ShortcutActionType
import com.aethertv.core.model.ShortcutRule
import com.aethertv.core.model.TvInputItem
import com.aethertv.core.model.WallpaperStyle
import com.aethertv.core.perf.PerfMonitor
import com.aethertv.core.remote.RemoteKeyAccessibilityService
import com.aethertv.core.remote.ShortcutRouter
import com.aethertv.launcher.AetherApplication
import com.aethertv.launcher.R
import com.aethertv.launcher.ui.common.FocusAnimator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Two-pane TV Settings screen for Inputs & HDMI customization, Home layout ordering,
 * Remote shortcut configuration, Weather integration, and Performance / Rollback diagnostics.
 */
class LauncherSettingsActivity : AppCompatActivity() {

    private enum class Category(val title: String, val subtitle: String) {
        INPUTS("Inputs & HDMI", "Rename, assign icons, reorder or hide sources"),
        HOME("Home Screen", "Toggle sections, reorder layout, choose wallpaper"),
        REMOTE("Remote & Shortcuts", "Configure remote keys and optional key helper"),
        WEATHER("Weather", "Optional cached weather header display"),
        SYSTEM("Performance & Rollback", "Memory stats, diagnostics, and safe restore")
    }

    private data class SettingRow(
        val title: String,
        val subtitle: String,
        val value: String,
        val onClick: () -> Unit
    )

    private val app by lazy { application as AetherApplication }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var rvCategories: RecyclerView
    private lateinit var rvItems: RecyclerView
    private lateinit var tvCatTitle: TextView
    private lateinit var tvCatSub: TextView

    private var selectedCategory = Category.INPUTS
    private lateinit var catAdapter: CategoryAdapter
    private lateinit var rowAdapter: RowAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        rvCategories = findViewById(R.id.rvSettingsCategories)
        rvItems = findViewById(R.id.rvSettingsItems)
        tvCatTitle = findViewById(R.id.tvCategoryTitle)
        tvCatSub = findViewById(R.id.tvCategorySubtitle)

        catAdapter = CategoryAdapter(
            categories = Category.values().toList(),
            onSelect = { cat -> selectCategory(cat) },
            onMoveRight = {
                rvItems.getChildAt(0)?.requestFocus() ?: rvItems.requestFocus()
            }
        )
        rvCategories.layoutManager = LinearLayoutManager(this)
        rvCategories.adapter = catAdapter

        rowAdapter = RowAdapter()
        rvItems.layoutManager = LinearLayoutManager(this)
        rvItems.adapter = rowAdapter

        selectCategory(Category.INPUTS, force = true)
        rvCategories.post { rvCategories.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        renderCategoryItems()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun selectCategory(cat: Category, force: Boolean = false) {
        if (!force && selectedCategory == cat && rvItems.adapter?.itemCount ?: 0 > 0) return
        selectedCategory = cat
        catAdapter.setSelected(cat)
        tvCatTitle.text = cat.title
        tvCatSub.text = cat.subtitle
        renderCategoryItems()
    }

    private fun renderCategoryItems() {
        val rows = when (selectedCategory) {
            Category.INPUTS -> buildInputRows()
            Category.HOME -> buildHomeRows()
            Category.REMOTE -> buildRemoteRows()
            Category.WEATHER -> buildWeatherRows()
            Category.SYSTEM -> buildSystemRows()
        }
        rowAdapter.submitList(rows)
    }

    private fun buildInputRows(): List<SettingRow> {
        val inputs = app.tvInputRepo.getInputs(
            includeHidden = true,
            includeAndroidHome = false,
            assumeOnLiveTv = false
        )
        val rows = inputs.mapIndexed { index, item ->
            val stateText = buildString {
                if (item.isHidden) append("Hidden · ")
                append(item.icon.label)
            }
            SettingRow(
                title = item.displayName,
                subtitle = "${item.systemLabel}${item.cecDeviceLabel?.let { " · CEC: $it" } ?: ""}",
                value = stateText
            ) {
                showInputEditDialog(item, inputs, index)
            }
        }.toMutableList()

        rows += SettingRow(
            title = "Open System TV Input Picker",
            subtitle = "Launch Xiaomi's built-in SelectInputActivity",
            value = "Open"
        ) {
            app.tvInputRepo.openSystemInputPicker()
        }
        return rows
    }

    private fun buildHomeRows(): List<SettingRow> {
        val cfg = app.configRepo.get()
        val rows = mutableListOf(
            SettingRow(
                title = "Clock & Date",
                subtitle = "Show large clock and date at top-left",
                value = if (cfg.showClock) "Visible" else "Hidden"
            ) {
                app.configRepo.update { it.copy(showClock = !it.showClock) }
                renderCategoryItems()
            },
            SettingRow(
                title = "Top Status Pills",
                subtitle = "Inputs, Wi-Fi, Library and Settings pills",
                value = if (cfg.showStatusBarPills) "Visible" else "Hidden"
            ) {
                app.configRepo.update { it.copy(showStatusBarPills = !it.showStatusBarPills) }
                renderCategoryItems()
            },
            SettingRow(
                title = "Wallpaper / Background",
                subtitle = "Dark canvas theme or custom local image path",
                value = cfg.wallpaperStyle.label
            ) {
                showWallpaperDialog()
            }
        )

        cfg.sections.forEachIndexed { index, sec ->
            rows += SettingRow(
                title = "Section: ${sec.id.title}",
                subtitle = "Position #${index + 1} on Home · Click to toggle or reorder",
                value = if (sec.visible) "Shown" else "Hidden"
            ) {
                showSectionMenu(sec.id)
            }
        }
        return rows
    }

    private fun buildRemoteRows(): List<SettingRow> {
        val cfg = app.configRepo.get()
        val a11yBound = isAccessibilityServiceEnabled()
        val pwAction = cfg.remoteShortcuts[192]?.actionType
        val ytPkg = cfg.remoteShortcuts[190]?.targetPackage
        val settingsAction = cfg.remoteShortcuts[176]?.actionType
        val inputAction = cfg.remoteShortcuts[178]?.actionType

        return listOf(
            SettingRow(
                title = "PatchWall Button (Key 192)",
                subtitle = if (a11yBound) {
                    "Single-press opens Aether Input & Control Overlay anywhere"
                } else {
                    "Requires Key Helper enabled below"
                },
                value = if (pwAction == ShortcutActionType.OPEN_OVERLAY) "Aether Overlay" else "Default"
            ) {
                app.configRepo.update {
                    val map = it.remoteShortcuts.toMutableMap()
                    if (pwAction == ShortcutActionType.OPEN_OVERLAY) {
                        map.remove(192)
                    } else {
                        map[192] = ShortcutRule(192, "PatchWall", null, ShortcutActionType.OPEN_OVERLAY)
                    }
                    it.copy(remoteShortcuts = map)
                }
                renderCategoryItems()
            },
            SettingRow(
                title = "Long-Press Home Overlay",
                subtitle = "Natively handled via PhoneWindowManager (ALL_APPS)",
                value = "Active"
            ) {
                ShortcutRouter.openControlOverlay(this)
            },
            SettingRow(
                title = "Optional Key Helper Service",
                subtitle = if (a11yBound) {
                    "Bound in Android Accessibility · Intercepts YouTube/Settings keys"
                } else {
                    "Off by default to keep native Volume hold-repeat speed"
                },
                value = if (cfg.accessibilityKeyFilterEnabled && a11yBound) "Enabled" else "Off"
            ) {
                val next = !cfg.accessibilityKeyFilterEnabled
                app.configRepo.update { it.copy(accessibilityKeyFilterEnabled = next) }
                if (next && !a11yBound) {
                    ShortcutRouter.openAccessibilitySettings(this)
                    Toast.makeText(this, "Enable 'Aether TV Remote Shortcuts' in Accessibility", Toast.LENGTH_LONG).show()
                }
                renderCategoryItems()
            },
            SettingRow(
                title = "Volume Hold-Repeat Protection",
                subtitle = "Temporarily pauses key filter for 4s when Volume is pressed",
                value = if (cfg.volumePausesFilter) "On (4s)" else "Off"
            ) {
                app.configRepo.update { it.copy(volumePausesFilter = !it.volumePausesFilter) }
                renderCategoryItems()
            },
            SettingRow(
                title = "YouTube Button (Key 190)",
                subtitle = "Requires Key Helper enabled when stock launcher is off",
                value = if (ytPkg != null) "YouTube" else "Unmapped"
            ) {
                app.configRepo.update {
                    val map = it.remoteShortcuts.toMutableMap()
                    if (190 in map) {
                        map.remove(190)
                    } else {
                        map[190] = ShortcutRule(190, "YouTube", "com.google.android.youtube.tv", ShortcutActionType.LAUNCH_APP)
                    }
                    it.copy(remoteShortcuts = map)
                }
                renderCategoryItems()
            },
            SettingRow(
                title = "Settings Button (Key 176)",
                subtitle = "Requires Key Helper enabled when stock launcher is off",
                value = if (settingsAction == ShortcutActionType.OPEN_OVERLAY) "Control Overlay" else "System Settings"
            ) {
                app.configRepo.update {
                    val map = it.remoteShortcuts.toMutableMap()
                    val nextAction = if (settingsAction == ShortcutActionType.OPEN_SETTINGS) {
                        ShortcutActionType.OPEN_OVERLAY
                    } else {
                        ShortcutActionType.OPEN_SETTINGS
                    }
                    map[176] = ShortcutRule(176, "Settings", null, nextAction)
                    it.copy(remoteShortcuts = map)
                }
                renderCategoryItems()
            },
            SettingRow(
                title = "Input Button (Key 178)",
                subtitle = "When Key Helper is off, Xiaomi's stock Input picker opens",
                value = if (inputAction == ShortcutActionType.OPEN_OVERLAY) "Aether Overlay" else "Stock Picker"
            ) {
                app.configRepo.update {
                    val map = it.remoteShortcuts.toMutableMap()
                    if (inputAction == ShortcutActionType.OPEN_OVERLAY) {
                        map.remove(178)
                    } else {
                        map[178] = ShortcutRule(178, "Inputs Overlay", null, ShortcutActionType.OPEN_OVERLAY)
                    }
                    it.copy(remoteShortcuts = map)
                }
                renderCategoryItems()
            }
        )
    }

    private fun buildWeatherRows(): List<SettingRow> {
        val cfg = app.configRepo.get()
        val cached = app.weatherRepo.getCached()
        return listOf(
            SettingRow(
                title = "Show Weather on Home",
                subtitle = "Cached 6h Open-Meteo lookup (zero background polling)",
                value = if (cfg.showWeather) "Enabled" else "Disabled"
            ) {
                app.configRepo.update { it.copy(showWeather = !it.showWeather) }
                renderCategoryItems()
            },
            SettingRow(
                title = "Location & Coordinates",
                subtitle = "Used for Open-Meteo forecast",
                value = "${cfg.weatherCity} (${"%.2f".format(cfg.weatherLat)}, ${"%.2f".format(cfg.weatherLon)})"
            ) {
                showWeatherLocationDialog()
            },
            SettingRow(
                title = "Refresh Weather Now",
                subtitle = cached?.let { "Last: ${it.temperatureCelsius}°C ${it.conditionLabel}" } ?: "Not fetched yet",
                value = "Fetch"
            ) {
                uiScope.launch {
                    val w = app.weatherRepo.getWeatherIfFreshOrFetch(cfg.weatherCity, cfg.weatherLat, cfg.weatherLon, force = true)
                    val msg = w?.let { "${it.locationName}: ${it.temperatureCelsius}°C ${it.conditionLabel}" } ?: "Fetch failed"
                    Toast.makeText(this@LauncherSettingsActivity, msg, Toast.LENGTH_SHORT).show()
                    renderCategoryItems()
                }
            }
        )
    }

    private fun buildSystemRows(): List<SettingRow> {
        val snap = PerfMonitor.captureMemorySnapshot()
        return listOf(
            SettingRow(
                title = "Process Memory (PSS)",
                subtitle = "Dalvik ${"%.1f".format(snap.dalvikPssMb)} MB · Native ${"%.1f".format(snap.nativePssMb)} MB",
                value = "${"%.1f".format(snap.totalPssMb)} MB"
            ) {
                renderCategoryItems()
            },
            SettingRow(
                title = "Cold Start Time",
                subtitle = "App init to first rendered Home frame",
                value = if (snap.startupMs >= 0) "${snap.startupMs} ms" else "Overlay entry"
            ) {},
            SettingRow(
                title = "Open Android System Settings",
                subtitle = "Device preferences, display, network, apps",
                value = "Open"
            ) {
                ShortcutRouter.openAllSettings(this)
            },
            SettingRow(
                title = "Rollback / Stock Launcher Info",
                subtitle = "Safe fallback options preserved on device",
                value = "View"
            ) {
                AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Safe Rollback")
                    .setMessage(
                        "Your previous launchers remain intact on the TV.\n\n" +
                            "Restore previous launcher via ADB:\n" +
                            "adb shell cmd package set-home-activity com.leanbitlab.ltvL/.MainActivity\n\n" +
                            "Or restore stock Google TV launcher:\n" +
                            "adb shell pm enable --user 0 com.google.android.apps.tv.launcherx\n" +
                            "adb shell cmd package set-home-activity com.google.android.apps.tv.launcherx/.home.HomeActivity"
                    )
                    .setPositiveButton("OK", null)
                    .show()
            },
            SettingRow(
                title = "Reset Aether TV Defaults",
                subtitle = "Restore PS5 / PC / Dish TV input presets and layout",
                value = "Reset"
            ) {
                AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Reset Launcher Preferences?")
                    .setPositiveButton("Reset") { _, _ ->
                        app.configRepo.resetToDefaults()
                        renderCategoryItems()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
    }

    private fun showInputEditDialog(item: TvInputItem, all: List<TvInputItem>, index: Int) {
        val hideTitle = if (item.isHidden) "Show Input" else "Hide Input"
        val options = arrayOf("Rename", "Change Icon", "Move Earlier", "Move Later", hideTitle)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("${item.displayName} (${item.systemLabel})")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val et = EditText(this).apply { setText(item.displayName) }
                        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("Rename ${item.systemLabel}")
                            .setView(et)
                            .setPositiveButton("Save") { _, _ ->
                                app.configRepo.setInputLabel(item.id, et.text.toString())
                                renderCategoryItems()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    1 -> {
                        val icons = InputIcon.values()
                        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("Choose Icon")
                            .setItems(icons.map { it.label }.toTypedArray()) { _, i ->
                                app.configRepo.updateInputPreference(item.id, icon = icons[i])
                                renderCategoryItems()
                            }
                            .show()
                    }
                    2 -> moveInput(all, index, -1)
                    3 -> moveInput(all, index, +1)
                    4 -> {
                        app.configRepo.updateInputPreference(item.id, hidden = !item.isHidden)
                        renderCategoryItems()
                    }
                }
            }
            .show()
    }

    private fun moveInput(all: List<TvInputItem>, index: Int, delta: Int) {
        val target = (index + delta).coerceIn(0, all.lastIndex)
        if (target == index) return
        val ids = all.map { it.id }.toMutableList()
        val moved = ids.removeAt(index)
        ids.add(target, moved)
        app.configRepo.moveInputOrder(ids)
        renderCategoryItems()
    }

    private fun showSectionMenu(id: HomeSectionId) {
        val options = arrayOf("Toggle Visibility", "Move Up", "Move Down")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(id.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> app.configRepo.toggleSection(id)
                    1 -> app.configRepo.moveSection(id, -1)
                    2 -> app.configRepo.moveSection(id, +1)
                }
                renderCategoryItems()
            }
            .show()
    }

    private fun showWallpaperDialog() {
        val styles = WallpaperStyle.values()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Background Style")
            .setItems(styles.map { it.label }.toTypedArray()) { _, which ->
                val chosen = styles[which]
                if (chosen == WallpaperStyle.CUSTOM_IMAGE) {
                    val et = EditText(this).apply {
                        hint = "/sdcard/Pictures/wallpaper.jpg"
                        setText(app.configRepo.get().customWallpaperPath ?: "/sdcard/Pictures/wallpaper.jpg")
                    }
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Custom Image File Path")
                        .setView(et)
                        .setPositiveButton("Apply") { _, _ ->
                            app.configRepo.update {
                                it.copy(
                                    wallpaperStyle = WallpaperStyle.CUSTOM_IMAGE,
                                    customWallpaperPath = et.text.toString().trim()
                                )
                            }
                            renderCategoryItems()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    app.configRepo.update { it.copy(wallpaperStyle = chosen) }
                    renderCategoryItems()
                }
            }
            .show()
    }

    private fun showWeatherLocationDialog() {
        val cfg = app.configRepo.get()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 8)
        }
        val etCity = EditText(this).apply { hint = "City"; setText(cfg.weatherCity) }
        val etLat = EditText(this).apply { hint = "Latitude"; setText(cfg.weatherLat.toString()) }
        val etLon = EditText(this).apply { hint = "Longitude"; setText(cfg.weatherLon.toString()) }
        box.addView(etCity)
        box.addView(etLat)
        box.addView(etLon)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Weather Location")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val lat = etLat.text.toString().toDoubleOrNull() ?: cfg.weatherLat
                val lon = etLon.text.toString().toDoubleOrNull() ?: cfg.weatherLon
                val city = etCity.text.toString().trim().ifEmpty { cfg.weatherCity }
                app.configRepo.update {
                    it.copy(weatherCity = city, weatherLat = lat, weatherLon = lon)
                }
                renderCategoryItems()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, RemoteKeyAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private class CategoryAdapter(
        private val categories: List<Category>,
        private val onSelect: (Category) -> Unit,
        private val onMoveRight: () -> Unit
    ) : RecyclerView.Adapter<CategoryAdapter.VH>() {

        private var selected: Category = Category.INPUTS
        private val boundViews = mutableMapOf<Category, TextView>()

        fun setSelected(cat: Category) {
            selected = cat
            for ((itemCat, tv) in boundViews) {
                val active = itemCat == cat
                tv.isSelected = active
                tv.setTextColor(tv.context.getColor(if (active) R.color.accent_cool else R.color.text_primary))
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    (46 * resources.displayMetrics.density).toInt()
                ).apply {
                    bottomMargin = (8 * resources.displayMetrics.density).toInt()
                }
                setPadding(
                    (16 * resources.displayMetrics.density).toInt(),
                    0,
                    (16 * resources.displayMetrics.density).toInt(),
                    0
                )
                gravity = android.view.Gravity.CENTER_VERTICAL
                textSize = 14f
                isFocusable = true
                setBackgroundResource(R.drawable.bg_glass_card)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }
            return VH(tv, onSelect, onMoveRight)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val cat = categories[position]
            boundViews[cat] = holder.tv
            holder.bind(cat, cat == selected)
        }

        override fun getItemCount(): Int = categories.size

        class VH(
            val tv: TextView,
            private val onSelect: (Category) -> Unit,
            private val onMoveRight: () -> Unit
        ) : RecyclerView.ViewHolder(tv) {
            init {
                FocusAnimator.attach(tv, scaleFocused = 1.03f, elevationFocused = 6f)
            }

            fun bind(cat: Category, isSelected: Boolean) {
                tv.text = cat.title
                tv.isSelected = isSelected
                tv.setTextColor(
                    tv.context.getColor(if (isSelected) R.color.accent_cool else R.color.text_primary)
                )
                tv.setOnFocusChangeListener { v, hasFocus ->
                    FocusAnimator.animateFocus(v, hasFocus, scaleFocused = 1.03f, elevationFocused = 6f)
                    if (hasFocus) onSelect(cat)
                }
                tv.setOnKeyListener { _, keyCode, event ->
                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT &&
                        event.action == android.view.KeyEvent.ACTION_DOWN
                    ) {
                        onMoveRight()
                        true
                    } else {
                        false
                    }
                }
                tv.setOnClickListener { onSelect(cat) }
            }
        }
    }

    private class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {
        private var rows: List<SettingRow> = emptyList()

        fun submitList(newRows: List<SettingRow>) {
            val sameStructure = rows.size == newRows.size &&
                rows.indices.all { rows[it].title == newRows[it].title }
            rows = newRows
            if (sameStructure) {
                notifyItemRangeChanged(0, rows.size, Unit)
            } else {
                notifyDataSetChanged()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_settings_row, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(rows[position])
        }

        override fun getItemCount(): Int = rows.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val tvTitle: TextView = itemView.findViewById(R.id.tvRowTitle)
            private val tvSub: TextView = itemView.findViewById(R.id.tvRowSubtitle)
            private val tvVal: TextView = itemView.findViewById(R.id.tvRowValue)

            init {
                FocusAnimator.attach(itemView, scaleFocused = 1.015f, elevationFocused = 6f)
            }

            fun bind(row: SettingRow) {
                tvTitle.text = row.title
                tvSub.text = row.subtitle
                tvVal.text = row.value
                itemView.setOnClickListener { row.onClick() }
            }
        }
    }
}
