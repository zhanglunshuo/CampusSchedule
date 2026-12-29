package com.campus.schedule

import android.app.Application
import com.campus.schedule.data.SettingsStore
import com.campus.schedule.reminder.ReminderLogger
import com.campus.schedule.reminder.ReminderSound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 应用入口。
 *
 * 通知渠道不在这里创建：渠道的声音创建后不可修改，必须按用户选择的提醒音
 * 生成不同 id 的渠道再创建（见 NotificationHelper.ensureChannel）。
 */
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        migrateLegacySound()
    }

    /**
     * 一次性清理：旧版本存过「没拼行 ID 的基础媒体 URI」，这种 URI 打不开文件，
     * 会让提醒渠道变成静默。检测到坏 URI 就退回系统默认提示音，避免用户在
     * 设置里看到旧歌名、实际却播不出来。
     */
    private fun migrateLegacySound() {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val store = SettingsStore(this@App)
                val s = store.settings.first()
                val id = s.reminderSoundId
                if (id == ReminderSound.SYSTEM_ID) return@runCatching
                val uri = ReminderSound.uriOf(id)
                if (uri == null || !ReminderSound.canRead(this@App, uri)) {
                    store.setReminderSound(ReminderSound.system.id, ReminderSound.system.label)
                    ReminderLogger.log(this@App, "迁移", "旧提醒音 URI 失效，已退回系统默认提示音")
                }
            }
        }
    }
}
