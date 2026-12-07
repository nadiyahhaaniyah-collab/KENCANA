package com.kencana.app

import androidx.annotation.ColorRes
import androidx.annotation.StringRes

/** Satu kategori warna Color Hunt. */
data class HuntColor(
    val key: String,
    @StringRes val name: Int,
    @ColorRes val color: Int,
    val darkText: Boolean
)

/** Tepat sembilan kategori warna. Tidak ada fitur menambah warna baru. */
object HuntColors {

    val all: List<HuntColor> = listOf(
        HuntColor("black", R.string.color_black, R.color.hunt_black, false),
        HuntColor("white", R.string.color_white, R.color.hunt_white, true),
        HuntColor("red", R.string.color_red, R.color.hunt_red, false),
        HuntColor("green", R.string.color_green, R.color.hunt_green, false),
        HuntColor("yellow", R.string.color_yellow, R.color.hunt_yellow, true),
        HuntColor("blue", R.string.color_blue, R.color.hunt_blue, false),
        HuntColor("pink", R.string.color_pink, R.color.hunt_pink, true),
        HuntColor("purple", R.string.color_purple, R.color.hunt_purple, false),
        HuntColor("orange", R.string.color_orange, R.color.hunt_orange, true)
    )

    fun find(key: String?): HuntColor? = all.firstOrNull { it.key == key }
}