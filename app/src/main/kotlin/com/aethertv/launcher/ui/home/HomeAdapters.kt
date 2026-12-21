package com.aethertv.launcher.ui.home

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.aethertv.core.model.AppEntry
import com.aethertv.core.model.InputKind
import com.aethertv.core.model.TvInputItem
import com.aethertv.launcher.R
import com.aethertv.launcher.ui.common.FocusAnimator
import com.aethertv.launcher.ui.common.InputIconMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aethertv.launcher.ui.common.RoundedClip

/** Horizontal adapter for Home screen Quick Inputs (PS5, PC, Dish TV, HDMI 3, Live TV). */
class HomeInputAdapter(
    private val onClick: (TvInputItem) -> Unit,
    private val onLongClick: (TvInputItem) -> Unit
) : RecyclerView.Adapter<HomeInputAdapter.VH>() {

    private var items: List<TvInputItem> = emptyList()

    fun submitList(newItems: List<TvInputItem>) {
        if (items == newItems) return
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_home_input, parent, false)
        return VH(v, onClick, onLongClick)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class VH(
        itemView: View,
        private val onClick: (TvInputItem) -> Unit,
        private val onLongClick: (TvInputItem) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.ivHomeInputIcon)
        private val vDot: View = itemView.findViewById(R.id.vHomeInputDot)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvHomeInputTitle)
        private val tvSub: TextView = itemView.findViewById(R.id.tvHomeInputSub)

        init {
            FocusAnimator.attach(itemView, scaleFocused = 1.05f, elevationFocused = 10f)
        }

        fun bind(item: TvInputItem) {
            ivIcon.setImageResource(InputIconMapper.drawableFor(item.icon))
            tvTitle.text = item.displayName
            tvSub.text = when {
                item.cecDeviceLabel != null && !item.cecDeviceLabel.equals(item.displayName, ignoreCase = true) ->
                    "${item.systemLabel} · ${item.cecDeviceLabel}"
                item.customLabel != null && item.customLabel != item.systemLabel -> item.systemLabel
                item.kind == InputKind.COMPOSITE -> "AV / Composite"
                item.kind == InputKind.TUNER -> "Tuner"
                else -> "HDMI"
            }
            vDot.visibility = if (item.isConnected) View.VISIBLE else View.GONE
            itemView.setOnClickListener { onClick(item) }
            itemView.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }
}

/** Horizontal adapter for Favourites dock (including optional trailing "All Apps" tile) & Recents. */
class HomeAppAdapter(
    private val includeAllAppsTile: Boolean,
    private val getCachedBanner: (String) -> Drawable?,
    private val loadBanner: (String) -> Drawable?,
    private val onAppClick: (AppEntry) -> Unit,
    private val onAppLongClick: (AppEntry) -> Unit,
    private val onAllAppsClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var apps: List<AppEntry> = emptyList()

    fun submitList(newApps: List<AppEntry>) {
        if (apps == newApps) return
        apps = newApps
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = apps.size + if (includeAllAppsTile) 1 else 0

    override fun getItemViewType(position: Int): Int =
        if (includeAllAppsTile && position == apps.size) TYPE_ALL_APPS else TYPE_APP

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_ALL_APPS) {
            AllAppsVH(inflater.inflate(R.layout.item_home_all_apps, parent, false), onAllAppsClick)
        } else {
            AppVH(
                inflater.inflate(R.layout.item_home_app, parent, false),
                getCachedBanner,
                loadBanner,
                onAppClick,
                onAppLongClick
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is AppVH) {
            holder.bind(apps[position])
        } else if (holder is AllAppsVH) {
            holder.bind()
        }
    }

    class AppVH(
        itemView: View,
        private val getCachedBanner: (String) -> Drawable?,
        private val loadBanner: (String) -> Drawable?,
        private val onClick: (AppEntry) -> Unit,
        private val onLongClick: (AppEntry) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val ivBanner: ImageView = itemView.findViewById(R.id.ivAppBanner)
        private val ivFallback: ImageView = itemView.findViewById(R.id.ivAppFallbackIcon)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvAppTitle)
        private val primaryTextColor = itemView.context.getColor(R.color.text_primary)
        private val secondaryTextColor = itemView.context.getColor(R.color.text_secondary)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var loadJob: Job? = null
        private var boundPackage: String? = null

        init {
            RoundedClip.apply(ivBanner, 12f)
            itemView.setOnFocusChangeListener { v, hasFocus ->
                FocusAnimator.animateFocus(v, hasFocus, scaleFocused = 1.06f, elevationFocused = 12f)
                tvTitle.setTextColor(if (hasFocus) primaryTextColor else secondaryTextColor)
            }
        }

        fun bind(entry: AppEntry) {
            boundPackage = entry.packageName
            tvTitle.text = entry.label
            loadJob?.cancel()

            val cached = getCachedBanner(entry.packageName)
            if (cached != null) {
                applyDrawable(cached)
            } else {
                ivBanner.setImageDrawable(null)
                ivBanner.visibility = View.INVISIBLE
                ivFallback.visibility = View.GONE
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
                ivFallback.visibility = View.GONE
                ivBanner.setImageDrawable(drawable)
            } else {
                ivBanner.visibility = View.GONE
                ivFallback.visibility = View.VISIBLE
                ivFallback.setImageDrawable(drawable)
            }
        }
    }

    class AllAppsVH(
        itemView: View,
        private val onClick: () -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        init {
            FocusAnimator.attach(itemView, scaleFocused = 1.05f, elevationFocused = 10f)
        }

        fun bind() {
            itemView.setOnClickListener { onClick() }
        }
    }

    companion object {
        private const val TYPE_APP = 0
        private const val TYPE_ALL_APPS = 1
    }
}
