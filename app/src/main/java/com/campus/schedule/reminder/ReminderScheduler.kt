package com.campus.schedule.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.campus.schedule.MainActivity
import com.campus.schedule.data.AppDatabase
import com.campus.schedule.data.AppSettings
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.data.CourseOverride
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.data.SettingsStore
import kotlinx.coroutines.flow.first
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 提醒调度器（系统级闹钟版）：
 * 为每门课计算"下一次上课时间 - 提前分钟数"，用 AlarmManager 排一个精确闹钟；
 * 闹钟触发后由 [CourseAlarmReceiver] 发通知并自动排下一次课（滚动式调度，
 * 天然支持单双周/周范围/单周调停课）。每门课用 courseId 作为唯一 requestCode。
 *
 * 为什么从 WorkManager 换成 AlarmManager：
 * - WorkManager 的任务跟着 App 进程走，国产 ROM 杀后台/清最近任务后任务被取消或无限推迟；
 * - AlarmManager 的闹钟注册在系统进程里，App 进程被杀、最近任务被划掉都照样按时触发，
 *   触发时系统用广播把 App 拉起来发通知；
 * - setAlarmClock 是系统"闹钟"级别：触发前 App 自动豁免 Doze/省电限制，准点触发，
 *   代价是状态栏会显示一个闹钟图标（和系统时钟 App 一样，代表"有提醒在待命"）。
 *
 * 权限：Android 13+ 用 USE_EXACT_ALARM（安装即授予，闹钟类应用专用）；
 * Android 12 用 SCHEDULE_EXACT_ALARM（默认授予，用户可收回，设置页有引导入口）。
 * 精确闹钟不可用时退回 setAndAllowWhileIdle（非精确但 Doze 下也能触发），保证提醒不丢。
 *
 * 注意：只有系统设置里的「强行停止」会取消闹钟（任何 App 都扛不住），
 * 重新打开 App 时 [rescheduleAll] 会自动补排；开机/应用更新后由 [BootReceiver] 补排。
 */
class ReminderScheduler(private val context: Context) {

    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val overrideDao = AppDatabase.get(context).courseOverrideDao()

    companion object {
        /** 周期自检广播：杀掉后台后定时回来重排提醒、同步日历 */
        const val ACTION_SELF_CHECK = "com.campus.schedule.ACTION_SELF_CHECK"
        private const val SELF_CHECK_REQUEST = 9999
    }

    /** 每门课唯一的闹钟广播 PendingIntent（requestCode = courseId） */
    private fun alarmIntent(courseId: Long): PendingIntent {
        val intent = Intent(context, CourseAlarmReceiver::class.java)
            .putExtra(CourseAlarmReceiver.KEY_COURSE_ID, courseId)
        return PendingIntent.getBroadcast(
            context, courseId.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 课程新增/修改/调停课变更后调用：先取消旧闹钟，再按最新配置重排 */
    suspend fun sync(course: CourseEntity, settings: AppSettings) {
        cancel(course.id)
        if (course.reminderEnabled) {
            ReminderLogger.log(context, "调度", "${course.name}（id=${course.id}）开启提醒，准备排下次")
            scheduleNext(course, settings)
        } else {
            ReminderLogger.log(context, "调度", "${course.name}（id=${course.id}）提醒已关闭")
        }
    }

    fun cancel(courseId: Long) {
        alarmManager?.cancel(alarmIntent(courseId))
        ReminderLogger.log(context, "取消", "courseId=$courseId 闹钟已取消")
    }

    /** 精确闹钟是否可用（Android 12 用户可能收回权限；13+ 安装即有） */
    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager?.canScheduleExactAlarms() == true

    /** 排下一次提醒；本学期已无剩余课次则不再排 */
    suspend fun scheduleNext(course: CourseEntity, settings: AppSettings) {
        val overrides = runCatching { overrideDao.getForCourse(course.id) }
            .getOrDefault(emptyList())
        val triggerAt = nextTriggerTime(course, settings, overrides) ?: return
        val delay = Duration.between(LocalDateTime.now(), triggerAt).toMillis()
        if (delay <= 0) return

        val am = alarmManager ?: return
        val triggerMillis = triggerAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val pi = alarmIntent(course.id)

        if (canScheduleExact()) {
            // 点状态栏闹钟图标时打开的页面
            val showIntent = PendingIntent.getActivity(
                context, course.id.toInt(), Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMillis, showIntent), pi)
        } else {
            // 精确闹钟权限被收回时的兜底：非精确，但 Doze 下也能触发，提醒不丢
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
        }
        ReminderLogger.log(context, "闹钟", "${course.name}（id=${course.id}）下次提醒 $triggerAt")
    }

    /**
     * 重排当前课表的全部提醒（启动自愈 / 开机补排 / 设置变化后统一入口）。
     * 直接读数据库而不是 UI 的 StateFlow，保证冷启动、广播拉起时也能拿到完整数据。
     */
    suspend fun rescheduleAll() {
        val settings = SettingsStore(context).settings.first()
        // 进程可能是被闹钟/开机广播冷启动拉起的，作息表必须先加载，否则节次时间是默认值
        PeriodTimes.configure(settings.periodSlots)
        val all = AppDatabase.get(context).courseDao().getAllOnce()
        val active = all.filter { it.sheetId == settings.activeSheetId }
        active.forEach { sync(it, settings) }
        ReminderLogger.log(context, "重排", "全量重排完成，本学期 ${active.size} 门课")
        ensureSelfCheck()
    }

    /**
     * 周期自检兜底：排一个每 12 小时触发一次的非精确重复闹钟。
     * 即便 App 被后台杀掉、精确闹钟被系统回收，自检闹钟也会把进程拉回来，
     * 重排一遍提醒并把课表同步进系统日历，作为前两道保险的最后一道兜底。
     */
    fun ensureSelfCheck() {
        val am = alarmManager ?: return
        val intent = Intent(context, SelfCheckReceiver::class.java).setAction(ACTION_SELF_CHECK)
        val pi = PendingIntent.getBroadcast(
            context, SELF_CHECK_REQUEST, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setInexactRepeating(
            AlarmManager.RTC_WAKEUP,
            SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_HALF_DAY,
            AlarmManager.INTERVAL_HALF_DAY,
            pi
        )
    }

    /**
     * 计算下一次提醒触发时刻：
     * 开学周一 + (周数-1)*7 + (生效星期-1) 天，取生效节次的上课时间，减去提前分钟数。
     * 生效星期/节次优先使用该周的单周调整（停课则整周跳过）；
     * 一周可有多条调课（多个目标星期），每个目标星期都算一个候选，取最近的未来时刻。
     * 有调课记录的周即使不在课程原周范围内也参与计算（跨周调课的目标周）。
     */
    private fun nextTriggerTime(
        course: CourseEntity,
        settings: AppSettings,
        overrides: List<CourseOverride>
    ): LocalDateTime? {
        val now = LocalDateTime.now()
        var best: LocalDateTime? = null
        for (week in 1..settings.totalWeeks) {
            val os = overrides.filter { it.week == week }
            // 本周停课：不排提醒
            if (os.any { it.type == CourseOverride.TYPE_CANCEL }) continue

            val moves = os.filter { it.type == CourseOverride.TYPE_MOVE }
            val slots = if (moves.isEmpty()) {
                if (!course.activeInWeek(week)) continue
                listOf(Triple(course.dayOfWeek, course.startPeriod, course.endPeriod))
            } else {
                moves.map { m ->
                    Triple(
                        m.dayOfWeek.takeIf { it in 1..7 } ?: course.dayOfWeek,
                        m.startPeriod.takeIf { it >= 1 } ?: course.startPeriod,
                        m.endPeriod.takeIf { it >= m.startPeriod } ?: course.endPeriod
                    )
                }
            }

            slots.forEach { (day, sp, _) ->
                val classTime = settings.semesterStart
                    .plusDays(((week - 1) * 7 + (day - 1)).toLong())
                    .atTime(PeriodTimes.startTime(sp))
                val trigger = classTime.minusMinutes(course.reminderMinutes.toLong())
                if (trigger.isAfter(now) && (best == null || trigger.isBefore(best))) {
                    best = trigger
                }
            }
        }
        return best
    }
}