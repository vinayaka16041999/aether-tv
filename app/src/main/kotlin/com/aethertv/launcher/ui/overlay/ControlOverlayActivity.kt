package com.aethertv.launcher.ui.overlay

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aethertv.core.model.InputKind
import com.aethertv.core.model.TvInputItem
import com.aethertv.core.remote.ShortcutRouter
import com.aethertv.launcher.AetherApplication
import com.aethertv.launcher.R
import com.aethertv.launcher.ui.common.FocusAnimator
import com.aethertv.launcher.ui.common.InputIconMapper
import com.aethertv.launcher.ui.library.AppLibraryActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Translucent Control & Input Switcher Overlay invoked natively on Long-Press Home
 * (`android.intent.action.ALL_APPS`) even while playing PS5, PC, or Dish TV over HDMI.
 */
class ControlOverlayActivity : AppCompatActivity() {

    private val app by lazy { application as AetherApplication }
    private lateinit var rvInputs: RecyclerView
    private lateinit var btnQuickReturn: View
    private lateinit var tvQuickReturnLabel: TextView
    private lateinit var tvActiveSubtitle: TextView
    private lateinit var tvClock: TextView

    private val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
    private var previousTarget: TvInputItem? = null
    private lateinit var adapter: OverlayInputAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_control_overlay)

        rvInputs = findViewById(R.id.rvOverlayInputs)
        btnQuickReturn = findViewById(R.id.btnQuickReturn)
        tvQuickReturnLabel = findViewById(R.id.tvQuickReturnLabel)
        tvActiveSubtitle = findViewById(R.id.tvActiveSubtitle)
        tvClock = findViewById(R.id.tvOverlayClock)

        findViewById<View>(R.id.overlayBackdrop).setOnClickListener { finish() }
        findViewById<View>(R.id.overlayPanel).setOnClickListener { /* consume backdrop tap */ }

        adapter = OverlayInputAdapter { item ->
            app.tvInputRepo.switchTo(item)
            finish()
        }
        rvInputs.layoutManager = LinearLayoutManager(this)
        rvInputs.adapter = adapter

        setupQuickControls()
    }

    private var isOverlayForeground = false

    override fun onStart() {
        super.onStart()
        isOverlayForeground = true
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    override fun onStop() {
        isOverlayForeground = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(ShortcutRouter.EXTRA_TOGGLE_OVERLAY, false) == true && isOverlayForeground) {
            finish()
            return
        }
        refreshState()
    }

    private fun refreshState() {
        tvClock.text = timeFormat.format(Date())

        val inputs = app.tvInputRepo.getInputs(
            includeHidden = false,
            includeAndroidHome = true,
            assumeOnLiveTv = true
        )
        adapter.submitList(inputs)

        val active = inputs.firstOrNull { it.isActive }
        tvActiveSubtitle.text = if (active != null) {
            "Active: ${active.displayName}"
        } else {
            "Select Input or Control"
        }

        previousTarget = app.tvInputRepo.getPreviousReturnTarget(inputs)
        val prev = previousTarget
        if (prev != null) {
            btnQuickReturn.visibility = View.VISIBLE
            tvQuickReturnLabel.text = "Return to ${prev.displayName}"
            FocusAnimator.attach(btnQuickReturn, scaleFocused = 1.03f)
            btnQuickReturn.setOnClickListener {
                app.tvInputRepo.switchTo(prev)
                finish()
            }
        } else {
            btnQuickReturn.visibility = View.GONE
        }

        val activeIndex = inputs.indexOfFirst { it.isActive }.coerceAtLeast(0)
        rvInputs.post {
            val vh = rvInputs.findViewHolderForAdapterPosition(activeIndex)
            if (vh != null) {
                vh.itemView.requestFocus()
            } else {
                rvInputs.scrollToPosition(activeIndex)
                rvInputs.post { rvInputs.findViewHolderForAdapterPosition(activeIndex)?.itemView?.requestFocus() }
            }
        }
    }

    private fun setupQuickControls() {
        val controls = listOf(
            R.id.btnQuickPicture to { ShortcutRouter.openPictureSettings(this) },
            R.id.btnQuickSound to { ShortcutRouter.openSoundSettings(this) },
            R.id.btnQuickWifi to { ShortcutRouter.openNetworkSettings(this) },
            R.id.btnQuickSettings to { ShortcutRouter.openAllSettings(this) },
            R.id.btnQuickLibrary to {
                startActivity(Intent(this, AppLibraryActivity::class.java))
                true
            },
            R.id.btnQuickHome to { ShortcutRouter.openHome(this) }
        )
        for ((id, action) in controls) {
            val v = findViewById<View>(id)
            FocusAnimator.attach(v, scaleFocused = 1.04f)
            v.setOnClickListener {
                action()
                finish()
            }
        }
    }

    private class OverlayInputAdapter(
        private val onClick: (TvInputItem) -> Unit
    ) : RecyclerView.Adapter<OverlayInputAdapter.VH>() {

        private var items: List<TvInputItem> = emptyList()

        fun submitList(newItems: List<TvInputItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_overlay_input, parent, false)
            return VH(view, onClick)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        class VH(
            itemView: View,
            private val onClick: (TvInputItem) -> Unit
        ) : RecyclerView.ViewHolder(itemView) {
            private val ivIcon: ImageView = itemView.findViewById(R.id.ivInputIcon)
            private val tvName: TextView = itemView.findViewById(R.id.tvInputName)
            private val tvSubtitle: TextView = itemView.findViewById(R.id.tvInputSubtitle)
            private val vDot: View = itemView.findViewById(R.id.vActiveDot)
            private val tvBadge: TextView = itemView.findViewById(R.id.tvInputBadge)

            init {
                FocusAnimator.attach(itemView, scaleFocused = 1.015f, elevationFocused = 6f)
            }

            fun bind(item: TvInputItem) {
                ivIcon.setImageResource(InputIconMapper.drawableFor(item.icon))
                tvName.text = item.displayName
                tvSubtitle.text = buildSubtitle(item)
                itemView.isSelected = item.isActive
                vDot.visibility = if (item.isActive) View.VISIBLE else View.GONE
                tvBadge.visibility = if (item.isActive) View.VISIBLE else View.GONE
                itemView.setOnClickListener { onClick(item) }
            }

            private fun buildSubtitle(item: TvInputItem): String {
                if (item.kind == InputKind.ANDROID_HOME) return "Launcher & Apps"
                val base = if (item.customLabel != null && item.customLabel != item.systemLabel) {
                    item.systemLabel
                } else {
                    when (item.kind) {
                        InputKind.COMPOSITE -> "AV / Composite"
                        InputKind.TUNER -> "Broadcast Tuner"
                        else -> "HDMI"
                    }
                }
                val cec = item.cecDeviceLabel?.takeIf { !it.equals(item.displayName, ignoreCase = true) }
                return when {
                    cec != null -> "$base · $cec"
                    item.isConnected -> "$base · Ready"
                    else -> "$base · Standby"
                }
            }
        }
    }
}
