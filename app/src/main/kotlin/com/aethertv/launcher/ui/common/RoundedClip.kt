package com.aethertv.launcher.ui.common

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider

/** Clips views cleanly to rounded corners without allocating offscreen software layers. */
object RoundedClip {
    fun apply(view: View, radiusDp: Float) {
        val radiusPx = radiusDp * view.resources.displayMetrics.density
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
        view.clipToOutline = true
    }
}
