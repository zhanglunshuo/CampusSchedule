package com.campus.schedule.data

/**
 * 某一周里"某天某几节要显示的一门课"：
 * 原样显示时值与课程一致；被停课/调课的那一周按调整后的值展开。
 *
 * 抽到 data 包，是因为课表页渲染和"导出课表图片"都要用同一套计算，
 * 避免两处逻辑不一致（导出的图片和屏幕上看到的必须一模一样）。
 */
data class PlacedCourse(
    val course: CourseEntity,
    val day: Int,
    val startPeriod: Int,
    val endPeriod: Int,
    val location: String,
    val cancelled: Boolean,
    val moved: Boolean
)

object WeekPlanner {

    /**
     * 把课程列表 + 单周调整，展开成"第 week 周实际要显示的条目"。
     * - 调课：用调整后的星期/节次/教室，标记 moved（显示"调"角标）；
     *   有调课记录的周即使不在课程原周范围内也显示（跨周调课的目标周）
     * - 停课：保留条目但标记 cancelled（课表显示灰卡"已停课"，提醒跳过）
     * - 该周本来就没这门课且无调课记录：不出现
     */
    fun build(
        courses: List<CourseEntity>,
        overrides: List<CourseOverride>,
        week: Int
    ): List<PlacedCourse> {
        val weekOverrides = overrides.filter { it.week == week }
        return courses.flatMap { c ->
            val os = weekOverrides.filter { it.courseId == c.id }
            val cancel = os.firstOrNull { it.type == CourseOverride.TYPE_CANCEL }
            val moves = os.filter { it.type == CourseOverride.TYPE_MOVE }
            when {
                moves.isNotEmpty() -> moves.map { o ->
                    val day = o.dayOfWeek.takeIf { it in 1..7 } ?: c.dayOfWeek
                    val sp = o.startPeriod.takeIf { it >= 1 } ?: c.startPeriod
                    val ep = o.endPeriod.takeIf { it >= sp } ?: c.endPeriod
                    PlacedCourse(
                        c, day, sp, ep,
                        location = o.location.ifBlank { c.location },
                        cancelled = false, moved = true
                    )
                }

                cancel != null && c.activeInWeek(week) -> listOf(
                    PlacedCourse(
                        c, c.dayOfWeek, c.startPeriod, c.endPeriod, c.location,
                        cancelled = true, moved = false
                    )
                )

                c.activeInWeek(week) -> listOf(
                    PlacedCourse(
                        c, c.dayOfWeek, c.startPeriod, c.endPeriod, c.location,
                        cancelled = false, moved = false
                    )
                )

                else -> emptyList()
            }
        }
    }
}
