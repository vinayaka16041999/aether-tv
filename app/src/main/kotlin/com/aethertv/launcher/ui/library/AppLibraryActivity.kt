package com.aethertv.launcher.ui.library

import android.app.AlertDialog
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aethertv.core.model.AppEntry
import com.aethertv.core.remote.ShortcutRouter
import com.aethertv.launcher.AetherApplication
import com.aethertv.launcher.R
import com.aethertv.launcher.ui.common.FocusAnimator
import com.aethertv.launcher.ui.common.RoundedClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated Application Library with dynamic discovery, search, Favourites/Hidden tabs,
 * custom ordering, and full D-pad navigation.
 */
class AppLibraryActivity : AppCompatActivity() {

    private enum class FilterMode { ALL, FAVOURITES, HIDDEN }

    private val app by lazy { application as AetherApplication }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var etSearch: EditText
    private lateinit var tvAppCount: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var rvGrid: RecyclerView
    private lateinit var btnAll: TextView
    private lateinit var btnFavs: TextView
    private lateinit var btnHidden: TextView

    private var currentFilter = FilterMode.ALL
    private lateinit var adapter: LibraryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_library)

        etSearch = findViewById(R.id.etSearch)
        tvAppCount = findViewById(R.id.tvAppCount)
        tvEmpty = findViewById(R.id.tvEmptyLibrary)
        rvGrid = findViewById(R.id.rvLibraryGrid)
        btnAll = findViewById(R.id.btnFilterAll)
        btnFavs = findViewById(R.id.btnFilterFavs)
        btnHidden = findViewById(R.id.btnFilterHidden)

        adapter = LibraryAdapter(
            getCachedBanner = { pkg -> app.appRepo.getCachedBannerOrIcon(pkg, preferBanner = true) },
            loadBanner = { pkg -> app.appRepo.loadBannerOrIcon(pkg, preferBanner = true) },
            onClick = { entry ->
                app.appRepo.launchApp(entry.packageName)
            },
            onLongClick = { entry -> showAppContextMenu(entry) }
        )
        rvGrid.layoutManager = GridLayoutManager(this, 5)
        rvGrid.adapter = adapter

        listOf(btnAll, btnFavs, btnHidden).forEach { FocusAnimator.attach(it, scaleFocused = 1.05f) }
        btnAll.setOnClickListener { setFilter(FilterMode.ALL) }
        btnFavs.setOnClickListener { setFilter(FilterMode.FAVOURITES) }
        btnHidden.setOnClickListener { setFilter(FilterMode.HIDDEN) }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        uiScope.launch {
            withContext(Dispatchers.IO) { app.appRepo.getInstalledApps(forceRefresh = true) }
            setFilter(currentFilter)
            rvGrid.post { (rvGrid.getChildAt(0) ?: rvGrid).requestFocus() }
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun setFilter(mode: FilterMode) {
        currentFilter = mode
        btnAll.setTextColor(getColor(if (mode == FilterMode.ALL) R.color.accent_cool else R.color.text_primary))
        btnFavs.setTextColor(getColor(if (mode == FilterMode.FAVOURITES) R.color.accent_cool else R.color.text_primary))
        btnHidden.setTextColor(getColor(if (mode == FilterMode.HIDDEN) R.color.accent_cool else R.color.text_primary))
        refreshList()
    }

    private fun refreshList() {
        val q = etSearch.text?.toString().orEmpty()
        val items = when (currentFilter) {
            FilterMode.ALL -> app.appRepo.searchApps(q, includeHidden = false)
            FilterMode.FAVOURITES -> app.appRepo.searchApps(q, includeHidden = false).filter { it.isFavourite }
            FilterMode.HIDDEN -> app.appRepo.searchApps(q, includeHidden = true).filter { it.isHidden }
        }
        adapter.submitList(items)
        tvAppCount.text = "${items.size} apps"
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        rvGrid.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showAppContextMenu(entry: AppEntry) {
        val favLabel = if (entry.isFavourite) "Remove from Favourites" else "Add to Favourites"
        val hideLabel = if (entry.isHidden) "Unhide App" else "Hide from Library"
        val options = mutableListOf("Open", favLabel)
        if (entry.isFavourite) {
            options += "Move Earlier in Favourites"
            options += "Move Later in Favourites"
        }
        options += hideLabel
        options += "App Info"

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(entry.label)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Open" -> app.appRepo.launchApp(entry.packageName)
                    favLabel -> {
                        app.configRepo.toggleFavourite(entry.packageName)
                        refreshList()
                    }
                    "Move Earlier in Favourites" -> {
                        app.configRepo.moveFavourite(entry.packageName, -1)
                        refreshList()
                    }
                    "Move Later in Favourites" -> {
                        app.configRepo.moveFavourite(entry.packageName, +1)
                        refreshList()
                    }
                    hideLabel -> {
                        app.configRepo.setAppHidden(entry.packageName, !entry.isHidden)
                        refreshList()
                    }
                    "App Info" -> ShortcutRouter.openAppDetails(this, entry.packageName)
                }
            }
            .show()
    }

    private class LibraryAdapter(
        private val getCachedBanner: (String) -> Drawable?,
        private val loadBanner: (String) -> Drawable?,
        private val onClick: (AppEntry) -> Unit,
        private val onLongClick: (AppEntry) -> Unit
    ) : RecyclerView.Adapter<LibraryAdapter.VH>() {

        private var items: List<AppEntry> = emptyList()

        fun submitList(newItems: List<AppEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_library_app, parent, false)
            return VH(v, getCachedBanner, loadBanner, onClick, onLongClick)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        class VH(
            itemView: View,
            private val getCachedBanner: (String) -> Drawable?,
            private val loadBanner: (String) -> Drawable?,
            private val onClick: (AppEntry) -> Unit,
            private val onLongClick: (AppEntry) -> Unit
        ) : RecyclerView.ViewHolder(itemView) {
            private val ivBanner: ImageView = itemView.findViewById(R.id.ivLibBanner)
            private val ivIcon: ImageView = itemView.findViewById(R.id.ivLibIcon)
            private val tvBadge: TextView = itemView.findViewById(R.id.tvLibBadge)
            private val tvLabel: TextView = itemView.findViewById(R.id.tvLibLabel)
            private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            private var loadJob: Job? = null
            private var boundPackage: String? = null

            init {
                RoundedClip.apply(ivBanner, 12f)
                FocusAnimator.attach(itemView, scaleFocused = 1.05f, elevationFocused = 10f)
            }

            fun bind(entry: AppEntry) {
                boundPackage = entry.packageName
                tvLabel.text = entry.label
                tvBadge.visibility = when {
                    entry.isHidden -> {
                        tvBadge.text = "HIDDEN"
                        View.VISIBLE
                    }
                    entry.isFavourite -> {
                        tvBadge.text = "FAV"
                        View.VISIBLE
                    }
                    else -> View.GONE
                }
                loadJob?.cancel()
                val cached = getCachedBanner(entry.packageName)
                if (cached != null) {
                    applyDrawable(cached)
                } else {
                    ivBanner.setImageDrawable(null)
                    ivBanner.visibility = View.INVISIBLE
                    ivIcon.visibility = View.GONE
                    val pkg = entry.packageName
                    loadJob = scope.launch {
                        val fetched = withContext(Dispatchers.IO) { loadBanner(pkg) }
                        if (boundPackage == pkg) {
                            applyDrawable(fetched)
                        }
                    }
                }
                itemView.setOnClickListener { onClick(entry) }
                itemView.setOnLongClickListener {
                    onLongClick(entry)
                    true
                }
            }

            private fun applyDrawable(drawable: Drawable?) {
                val isWideBanner = drawable != null &&
                    drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0 &&
                    drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight.toFloat() > 1.25f

                if (isWideBanner) {
                    ivBanner.visibility = View.VISIBLE
                    ivIcon.visibility = View.GONE
                    ivBanner.setImageDrawable(drawable)
                } else {
                    ivBanner.visibility = View.GONE
                    ivIcon.visibility = View.VISIBLE
                    ivIcon.setImageDrawable(drawable)
                }
            }
        }
    }
}
