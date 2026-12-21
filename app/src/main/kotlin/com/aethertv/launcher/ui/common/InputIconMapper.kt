package com.aethertv.launcher.ui.common

import com.aethertv.core.model.InputIcon
import com.aethertv.launcher.R

/** Maps [InputIcon] domain constants to crisp local vector drawable resources. */
object InputIconMapper {
    fun drawableFor(icon: InputIcon): Int = when (icon) {
        InputIcon.GAMEPAD -> R.drawable.ic_gamepad
        InputIcon.DESKTOP -> R.drawable.ic_desktop
        InputIcon.DISH -> R.drawable.ic_dish
        InputIcon.HDMI -> R.drawable.ic_hdmi
        InputIcon.AV -> R.drawable.ic_av
        InputIcon.LIVE_TV -> R.drawable.ic_live_tv
        InputIcon.HOME -> R.drawable.ic_home
    }
}
