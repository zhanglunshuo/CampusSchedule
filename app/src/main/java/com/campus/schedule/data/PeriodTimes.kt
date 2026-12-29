package com.campus.schedule.data

import java.time.LocalTime

/**
 * 节次时间表（运行时视图）：
 * 由设置里的作息（[PeriodSchedule]）驱动，课表网格、课程表单的节次下拉、
 * 提醒触发时间、桌面小组件都从这里取时间，保证全部联动。
 *
 * 兼容说明：
 * - 为了不牵动大量调用点，原来的 `PERIOD_COUNT` 常量改成了只读可变属性（8~14），
 *   调用写法 `PeriodTimes.PERIOD_COUNT` 保持不变。
 * - 旧的 `configure(startTimes, durationMinutes)` 仍然保留，内部换算成槽位列表。
 */
object PeriodTimes {

    /** 当前节数（8~14），随作息设置变化 */
    @Volatile
    var PERIOD_COUNT: Int = PeriodSchedule.DEFAULT.size
        private set

    @Volatile
    private var slots: List<PeriodSlot> = PeriodSchedule.DEFAULT
        private set

    /** 应用新的作息（数量不在 8~14、或时间格式非法的数据会被忽略，保持原值） */
    fun configure(list: List<PeriodSlot>) {
        if (list.size !in PeriodSchedule.MIN_COUNT..PeriodSchedule.MAX_COUNT) return
        val ok = list.all { s ->
            runCatching { s.startTime }.isSuccess && runCatching { s.endTime }.isSuccess
        }
        if (!ok) return
        slots = list.toList()
        PERIOD_COUNT = list.size
    }

    /** 兼容旧接口：开始时间列表 + 统一时长 */
    fun configure(startTimes: List<String>, durationMinutes: Int) =
        configure(PeriodSchedule.fromLegacy(startTimes, durationMinutes))

    /** 当前完整作息（设置页/编辑页展示用） */
    fun current(): List<PeriodSlot> = slots

    /** 第 period 节课的上课时间（period 从 1 开始，越界自动收敛） */
    fun startTime(period: Int): LocalTime =
        slots[(period - 1).coerceIn(0, slots.size - 1)].startTime

    /** 第 period 节课的下课时间 */
    fun endTime(period: Int): LocalTime =
        slots[(period - 1).coerceIn(0, slots.size - 1)].endTime

    /** 上课时间 "08:00"（通知等场景用） */
    fun label(period: Int): String = startTime(period).toString()

    /** 单节课时间段 "08:00-08:50" */
    fun rangeLabel(period: Int): String = "${startTime(period)}-${endTime(period)}"

    /** 连续多节课的时间段 "08:00-09:40" */
    fun rangeLabel(startPeriod: Int, endPeriod: Int): String =
        "${startTime(startPeriod)}-${endTime(endPeriod)}"

    /** 恢复默认作息（11 节） */
    fun reset() {
        slots = PeriodSchedule.DEFAULT
        PERIOD_COUNT = slots.size
    }
}
