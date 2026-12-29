package com.campus.schedule.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.campus.schedule.data.AppDatabase
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.data.SettingsStore
import com.campus.schedule.data.WeekPlanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 上课闹钟触发入口：
 * 闹钟注册在系统进程里，即使 App 被杀后台/划掉最近任务，到点系统也会发这条广播
 * 把 App 拉起来。这里读最新课程与调停课信息发通知，然后滚动排下一次课。
 *
 * 用 goAsync() + IO 协程做数据库读取，避免在主线程做 Room 查询。
 */
class CourseAlarmReceiver : BroadcastReceiver() {

    companion object { const val KEY_COURSE_ID = "course_id" }

    override fun onReceive(context: Context, intent: Intent) {
        val courseId = intent.getLongExtra(KEY_COURSE_ID, -1)
        if (courseId <= 0) return
        ReminderLogger.log(context, "触发", "闹钟到点，courseId=$courseId")

        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = AppDatabase.get(context)
                val course = db.courseDao().getById(courseId) ?: run {
                    ReminderLogger.log(context, "跳过", "courseId=$courseId 课程已删除")
                    return@launch
                }
                if (!course.reminderEnabled) {
                    ReminderLogger.log(context, "跳过", "${course.name} 提醒已关闭")
                    return@launch
                }

                val settings = SettingsStore(context).settings.first()
                // 进程可能是被闹钟冷启动拉起的，作息表必须先加载，否则节次时间用的是默认值
                PeriodTimes.configure(settings.periodSlots)

                // 当前教学周：开学周一所在周为第 1 周
                val today = LocalDate.now()
                val week = (ChronoUnit.WEEKS.between(settings.semesterStart, today).toInt() + 1)
                val todayDay = today.dayOfWeek.value

                // 用 WeekPlanner 还原今天真实生效的课次：会自动处理
                // 本周停课（跳过）、单周调课（按目标星期/节次/教室）、跨周调课、以及闹钟过期/改课后迟到的广播。
                val os = runCatching { db.courseOverrideDao().getForCourseWeek(courseId, week) }.getOrDefault(emptyList())
                val todayItems = if (week in 1..settings.totalWeeks) {
                    WeekPlanner.build(listOf(course), os, week)
                        .filter { !it.cancelled && it.day == todayDay }
                } else emptyList()

                if (todayItems.isEmpty()) {
                    val reason = when {
                        os.any { it.type == com.campus.schedule.data.CourseOverride.TYPE_CANCEL } -> "第${week}周停课"
                        week !in 1..settings.totalWeeks -> "已不在本学期（第${week}周）"
                        else -> "今天没有这门课（可能已改课或闹钟过期）"
                    }
                    ReminderLogger.log(context, "跳过", "${course.name} $reason，本次不提醒")
                    ReminderScheduler(context).scheduleNext(course, settings)
                    return@launch
                }

                // 同一个闹钟只对应最近的一节；若今天有多条（理论上极少）取最早的一条
                val item = todayItems.minByOrNull { it.startPeriod }!!
                NotificationHelper.showCourseReminder(
                    context, course, settings.reminderSoundId, settings.reminderSoundLabel,
                    overrideLocation = item.location.takeIf { it.isNotBlank() },
                    overrideStartPeriod = item.startPeriod.takeIf { it >= 1 },
                    lockScreen = settings.lockScreenNotification
                )
                ReminderLogger.log(
                    context, "通知", "${course.name} 已发提醒" + if (item.moved) "（按调课安排）" else ""
                )

                // 排下一次课
                ReminderScheduler(context).scheduleNext(course, settings)
            } finally {
                result.finish()
            }
        }
    }
}