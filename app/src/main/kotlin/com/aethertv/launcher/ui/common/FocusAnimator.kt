package com.aethertv.launcher.ui.common

import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Hardware-accelerated focus elevation and scale helper tuned for 60 fps on Mali-G52.
 */
object FocusAnimator {
    private val decelerate = DecelerateInterpolator(1.6f)

    fun attach(view: View, scaleFocused: Float = 1.05f, elevationFocused: Float = 12f) {
        view.setOnFocusChangeListener { v, hasFocus ->
            animateFocus(v, hasFocus, scaleFocused, elevationFocused)
        }
    }

    fun animateFocus(
        view: View,
        hasFocus: Boolean,
        scaleFocused: Float = 1.05f,
        elevationFocused: Float = 12f
    ) {
        val targetScale = if (hasFocus) scaleFocused else 1.0f
        val targetZ = if (hasFocus) elevationFocused else 0f
        view.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .translationZ(targetZ)
            .setDuration(130L)
            .setInterpolator(decelerate)
            .start()
    }
}
