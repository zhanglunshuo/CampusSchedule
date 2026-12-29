package com.campus.schedule.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 单周调整（调课 / 停课）：
 * 同一门课同一周可有多条调课记录（不同目标星期）；停课记录 dayOfWeek=0。
 *
 * - type = TYPE_CANCEL(0)：该周停课，提醒跳过（dayOfWeek=0）
 * - type = TYPE_MOVE(1)：该周调到 dayOfWeek 的第 startPeriod~endPeriod 节，
 *   location 非空时覆盖原教室
 *
 * 撤销某一周的调整 = 删除该周对应记录。
 */
@Entity(
    tableName = "course_overrides",
    indices = [Index(value = ["courseId", "week", "dayOfWeek"], unique = true)]
)
data class CourseOverride(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseId: Long,
    val week: Int,
    val type: Int,
    val dayOfWeek: Int = 0,
    val startPeriod: Int = 0,
    val endPeriod: Int = 0,
    val location: String = ""
) {
    companion object {
        const val TYPE_CANCEL = 0
        const val TYPE_MOVE = 1
    }
}
