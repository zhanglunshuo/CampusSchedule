package com.campus.schedule.reminder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.campus.schedule.data.SettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 系统日历同步（提醒的第二道保险之一）。
 *
 * 现状：作为预留接入点——先读取"同步到日历"开关和日历权限；开关关闭、未授权时直接返回，
 * 不会越权写日历，也不影响闹钟提醒。把课表作为系统日历事件写入、并随调课/删课同步更新，
 * 是后续版本要落地的部分（涉及日历权限申请、事件去重与删除）。
 *
 * 主提醒链路仍然是：精确闹钟 + 12 小时自检重排；本类只负责在自检时按开关做日历侧兜底。
 */
object CalendarSync {

    /** 自检/重排时调用：开关开启且已授权才做日历侧动作，否则记日志跳过 */
    fun syncAllIfEnabled(context: Context) {
        val settings = runCatching {
            runBlocking { SettingsStore(context).settings.first() }
        }.getOrNull()

        if (settings == null) return

        if (!settings.syncToCalendar) {
            ReminderLogger.log(context, "日历", "日历同步开关关闭，跳过")
            return
        }

        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            ReminderLogger.log(context, "日历", "已开启同步但未授权日历权限，跳过（可在系统设置给本应用日历权限）")
            return
        }

        // 开关开、权限有：事件写入与去重在后续版本落地，这里先留日志便于排查
        ReminderLogger.log(context, "日历", "已开启同步且已授权，事件写入待后续版本落地")
    }
}
