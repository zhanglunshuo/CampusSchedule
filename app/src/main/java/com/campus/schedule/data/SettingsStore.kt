package com.campus.schedule.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.campus.schedule.reminder.ReminderSound
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate

private val Context.dataStore by preferencesDataStore(name = "settings")

/**
 * 应用设置（DataStore 持久化）：
 * - sheets / activeSheetId：多套课表（每套一个学期），semesterStart / totalWeeks 是"当前课表"的值
 * - defaultReminderMinutes：默认提前提醒分钟数
 * - darkMode：0=跟随系统 1=浅色 2=深色
 * - periodSlots：作息表（8~14 节，每节独立起止时间，JSON 持久化）
 * - reminderSoundId / reminderSoundLabel：上课提醒音（系统默认 / 系统铃声 / 用户导入）
 *
 * 兼容说明：老版本只存 semester_start / total_weeks。升级后这两项会自动变成
 * "我的课表"（id=1）的开学日期与周数，写入时也会同步回写老键，老数据不丢。
 */
data class AppSettings(
    val semesterStart: LocalDate = LocalDate.of(2026, 8, 31),
    val totalWeeks: Int = 18,
    val defaultReminderMinutes: Int = 15, // 自定义分钟数（1~180），不再限死档位
    val darkMode: Int = 0,
    val periodSlots: List<PeriodSlot> = PeriodSchedule.DEFAULT,
    val reminderSoundId: String = ReminderSound.SYSTEM_ID,
    val reminderSoundLabel: String = ReminderSound.system.label,
    /** 锁屏通知：true=锁屏上直接显示课程名/教室/时间；false=锁屏上隐藏具体内容 */
    val lockScreenNotification: Boolean = true,
    /** 全部课表；空列表时按"我的课表"兜底 */
    val sheets: List<TimetableSheet> = emptyList(),
    /** 当前使用的课表 id */
    val activeSheetId: Int = TimetableSheet.DEFAULT_ID,
    /** 桌面图标：0=猫头鹰 1=同学 2=闹钟 3=小兔 */
    val appIcon: Int = 0,
    /** 是否把课程同步到系统日历（需要日历权限；关闭后清掉本 App 写入的日历事件） */
    val syncToCalendar: Boolean = false
) {
    /** 节数快捷读取 */
    val periodCount: Int get() = periodSlots.size

    /** 当前课表（找不到时返回空，UI 用名字兜底） */
    val activeSheet: TimetableSheet?
        get() = sheets.firstOrNull { it.id == activeSheetId }

    /** 当前课表名 */
    val activeSheetName: String
        get() = activeSheet?.name ?: "我的课表"

    /** 兼容旧代码：每节课开始时间字符串列表 */
    val periodStartTimes: List<String> get() = periodSlots.map { it.start }

    /** 兼容旧代码：第一节课的时长（分钟），用作"统一时长"兜底展示 */
    val periodDurationMinutes: Int
        get() = periodSlots.firstOrNull()
            ?.let { java.time.Duration.between(it.startTime, it.endTime).toMinutes().toInt() }
            ?: 45
}

class SettingsStore(private val context: Context) {
    private object Keys {
        val SEMESTER_START = stringPreferencesKey("semester_start")
        val TOTAL_WEEKS = intPreferencesKey("total_weeks")
        val REMINDER_MINUTES = intPreferencesKey("reminder_minutes")
        val DARK_MODE = intPreferencesKey("dark_mode")
        val SOUND_ID = stringPreferencesKey("reminder_sound_id")
        val SOUND_LABEL = stringPreferencesKey("reminder_sound_label")
        val LOCK_SCREEN_NOTIFY = booleanPreferencesKey("lock_screen_notify")

        /** 新版作息：JSON 字符串 */
        val PERIOD_SLOTS = stringPreferencesKey("period_slots_json")

        /** 多课表：JSON 数组 + 当前课表 id */
        val SHEETS = stringPreferencesKey("sheets_json")
        val ACTIVE_SHEET = intPreferencesKey("active_sheet_id")
        val APP_ICON = intPreferencesKey("app_icon")
        val SYNC_CALENDAR = booleanPreferencesKey("sync_calendar")

        // 旧版作息键（只读兼容，升级后不再写入）
        val PERIOD_STARTS_LEGACY = stringPreferencesKey("period_starts")
        val PERIOD_DURATION_LEGACY = intPreferencesKey("period_duration")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        // 作息读取顺序：新 JSON → 旧"开始时间+统一时长" → 默认 12 节
        val slots = PeriodSchedule.fromJson(p[Keys.PERIOD_SLOTS])
            ?: PeriodSchedule.fromLegacy(
                p[Keys.PERIOD_STARTS_LEGACY]?.split(",")?.filter { it.isNotBlank() } ?: emptyList(),
                p[Keys.PERIOD_DURATION_LEGACY] ?: 45
            )

        // 课表读取顺序：新 JSON → 用老的"开学日期+周数"合成"我的课表"
        val sheets = readSheets(p)
        val activeId = p[Keys.ACTIVE_SHEET]?.takeIf { id -> sheets.any { it.id == id } }
            ?: sheets.first().id
        val active = sheets.first { it.id == activeId }

        AppSettings(
            semesterStart = active.semesterStart,
            totalWeeks = active.totalWeeks,
            defaultReminderMinutes = (p[Keys.REMINDER_MINUTES] ?: 15).coerceIn(0, 180),
            darkMode = p[Keys.DARK_MODE] ?: 0,
            periodSlots = slots,
            reminderSoundId = p[Keys.SOUND_ID] ?: ReminderSound.SYSTEM_ID,
            reminderSoundLabel = p[Keys.SOUND_LABEL] ?: ReminderSound.system.label,
            lockScreenNotification = p[Keys.LOCK_SCREEN_NOTIFY] ?: true,
            sheets = sheets,
            activeSheetId = activeId,
            appIcon = (p[Keys.APP_ICON] ?: 0).coerceIn(0, 3),
            syncToCalendar = p[Keys.SYNC_CALENDAR] ?: false
        )
    }

    /** 读课表列表；没有新数据时用老键合成一张，没有老键就放出厂的两个学期 */
    private fun readSheets(p: Preferences): List<TimetableSheet> {
        TimetableSheet.listFromJson(p[Keys.SHEETS])?.let { return it }
        val legacyStart = p[Keys.SEMESTER_START]
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (legacyStart != null) {
            val legacyWeeks = p[Keys.TOTAL_WEEKS] ?: 18
            return listOf(TimetableSheet.defaultSheet(legacyStart, legacyWeeks))
        }
        return TimetableSheet.defaultSheets()
    }

    /**
     * 统一的课表写入入口：改完顺手回写老键（sheet 1 的日期/周数），
     * 这样即使用户把 App 降级回旧版本，开学日期也不会丢。
     */
    private suspend fun editSheets(transform: (List<TimetableSheet>, Int) -> List<TimetableSheet>) {
        context.dataStore.edit { p ->
            val sheets = readSheets(p)
            val activeId = p[Keys.ACTIVE_SHEET]?.takeIf { id -> sheets.any { it.id == id } } ?: sheets.first().id
            val updated = transform(sheets, activeId).ifEmpty { sheets }
            p[Keys.SHEETS] = TimetableSheet.listToJson(updated)
            if (p[Keys.ACTIVE_SHEET] == null || updated.none { it.id == p[Keys.ACTIVE_SHEET] }) {
                p[Keys.ACTIVE_SHEET] = updated.first().id
            }
            updated.firstOrNull { it.id == TimetableSheet.DEFAULT_ID }?.let { s ->
                p[Keys.SEMESTER_START] = s.semesterStart.toString()
                p[Keys.TOTAL_WEEKS] = s.totalWeeks
            }
        }
    }

    /** 改当前课表的开学日期 */
    suspend fun setSemesterStart(date: LocalDate) =
        editSheets { sheets, activeId ->
            sheets.map { if (it.id == activeId) it.copy(semesterStart = date) else it }
        }

    /** 改当前课表的总周数 */
    suspend fun setTotalWeeks(weeks: Int) =
        editSheets { sheets, activeId ->
            sheets.map { if (it.id == activeId) it.copy(totalWeeks = weeks.coerceIn(1, 30)) else it }
        }

    suspend fun setDefaultReminderMinutes(minutes: Int) =
        context.dataStore.edit { it[Keys.REMINDER_MINUTES] = minutes.coerceIn(0, 180) }

    suspend fun setDarkMode(mode: Int) =
        context.dataStore.edit { it[Keys.DARK_MODE] = mode }

    /** 保存整张作息表（数量自动收敛到 8~14） */
    suspend fun setPeriodSlots(list: List<PeriodSlot>) {
        val clean = list.take(PeriodSchedule.MAX_COUNT)
        if (clean.size < PeriodSchedule.MIN_COUNT) return
        context.dataStore.edit { it[Keys.PERIOD_SLOTS] = PeriodSchedule.toJson(clean) }
    }

    suspend fun setReminderSound(id: String, label: String) =
        context.dataStore.edit {
            it[Keys.SOUND_ID] = id
            it[Keys.SOUND_LABEL] = label
        }

    /** 锁屏通知开关：只影响之后发出的通知，已发出的不变 */
    suspend fun setLockScreenNotification(enabled: Boolean) =
        context.dataStore.edit { it[Keys.LOCK_SCREEN_NOTIFY] = enabled }

    /** 桌面图标选择：0=猫头鹰 1=同学 2=闹钟 3=小兔 */
    suspend fun setAppIcon(id: Int) =
        context.dataStore.edit { it[Keys.APP_ICON] = id.coerceIn(0, 3) }

    /** 是否同步课表到系统日历 */
    suspend fun setSyncToCalendar(enabled: Boolean) =
        context.dataStore.edit { it[Keys.SYNC_CALENDAR] = enabled }

    // ---------- 多课表 ----------

    /** 切换当前课表 */
    suspend fun setActiveSheet(id: Int) = context.dataStore.edit { p ->
        val sheets = readSheets(p)
        if (sheets.any { it.id == id }) p[Keys.ACTIVE_SHEET] = id
    }

    /**
     * 新建课表并立即切换过去。
     * @param name 课表名（一般由学期类型 + 学年自动生成）
     * @param start 开学日期（第一学期默认 8/31，第二学期默认次年 3/1）
     * @param weeks 总周数
     * @return 新课表 id；已达上限返回 0
     */
    suspend fun createSheet(name: String, start: LocalDate, weeks: Int): Int {
        var newId = 0
        context.dataStore.edit { p ->
            val sheets = readSheets(p)
            if (sheets.size >= TimetableSheet.MAX_SHEETS) return@edit
            val id = TimetableSheet.nextId(sheets)
            val sheet = TimetableSheet(
                id = id,
                name = name.trim().ifBlank { "课表$id" },
                semesterStart = start,
                totalWeeks = weeks.coerceIn(1, 30)
            )
            val updated = (sheets + sheet).sortedBy { it.id }
            p[Keys.SHEETS] = TimetableSheet.listToJson(updated)
            p[Keys.ACTIVE_SHEET] = id
            p[Keys.TOTAL_WEEKS] = sheet.totalWeeks
            newId = id
        }
        return newId
    }

    /** 重命名某张课表 */
    suspend fun renameSheet(id: Int, name: String) = editSheets { sheets, _ ->
        val clean = name.trim()
        if (clean.isEmpty()) sheets
        else sheets.map { if (it.id == id) it.copy(name = clean) else it }
    }

    /** 删除某张课表（至少保留一张；删除当前课表时自动切到剩下的第一张） */
    suspend fun deleteSheet(id: Int) = context.dataStore.edit { p ->
        val sheets = readSheets(p)
        if (sheets.size <= 1) return@edit
        val updated = sheets.filterNot { it.id == id }
        if (updated.isEmpty()) return@edit
        p[Keys.SHEETS] = TimetableSheet.listToJson(updated)
        if (p[Keys.ACTIVE_SHEET] == id || p[Keys.ACTIVE_SHEET] == null) {
            p[Keys.ACTIVE_SHEET] = updated.first().id
        }
        updated.firstOrNull { it.id == TimetableSheet.DEFAULT_ID }?.let { s ->
            p[Keys.SEMESTER_START] = s.semesterStart.toString()
            p[Keys.TOTAL_WEEKS] = s.totalWeeks
        }
    }
}
