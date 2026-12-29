package com.campus.schedule.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.campus.schedule.R

/**
 * 桌面吉祥物图标切换。
 * 四个 activity-alias 都指向 MainActivity，同一时间只启用选中的那个；
 * 主 Activity 本身不带启动入口，保持启用状态，避免禁用目标组件导致别名无法拉起。
 */
object AppIcons {
    const val OWL = 0
    const val BOY = 1
    const val CLOCK = 2
    const val BUNNY = 3

    /** 与图标顺序一致的名称和前景图资源 */
    val labels = listOf("猫头鹰", "同学", "闹钟", "小兔")
    val drawableRes = listOf(
        R.drawable.ic_mascot_owl,
        R.drawable.ic_mascot_boy,
        R.drawable.ic_mascot_clock,
        R.drawable.ic_mascot_bunny
    )

    private val aliases = mapOf(
        OWL to "com.campus.schedule.icon.MainIcon",
        BOY to "com.campus.schedule.icon.BoyIcon",
        CLOCK to "com.campus.schedule.icon.ClockIcon",
        BUNNY to "com.campus.schedule.icon.BunnyIcon"
    )

    /** 把桌面入口切到 selection 对应的图标；非法值兜底为猫头鹰 */
    fun apply(context: Context, selection: Int) {
        val sel = selection.coerceIn(OWL, BUNNY)
        val pm = context.packageManager
        aliases.forEach { (id, cls) ->
            pm.setComponentEnabledSetting(
                ComponentName(context.packageName, cls),
                if (sel == id) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }
}
