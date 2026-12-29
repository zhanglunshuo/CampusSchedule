package com.campus.schedule.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 课程实体：Room 表 + JSON 备份共用同一个数据类。
 *
 * 基础字段（v1 起就有）：
 * - weekType: 0=全部周, 1=单周, 2=双周
 * - dayOfWeek: 1=周一 ... 7=周日
 * - startPeriod/endPeriod: 节次 1..12
 * - startWeek/endWeek: 起止周（连续区间）
 *
 * v2 新增字段（对接"课表识别提示词"的完整字段）：
 * - weekRanges: 多段周次原文归一化，如 "4-7,9-16"；非空时优先于 startWeek..endWeek
 * - credit: 学分（可空）
 * - groupName: 合班 / 分班 / 教学班（如 26级太极8班）
 * - campus: 校区（如 新校区）
 * - remark: 备注（如 详细内容见备注1）
 */
@Entity(tableName = "courses")
data class CourseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,                 // 课程名
    val teacher: String,              // 授课老师
    val location: String,             // 上课地点
    val dayOfWeek: Int,               // 星期几
    val startPeriod: Int,             // 开始节次
    val endPeriod: Int,               // 结束节次
    val startWeek: Int,               // 起始周
    val endWeek: Int,                 // 结束周
    val weekType: Int = 0,            // 单双周类型
    val colorArgb: Int = 0xFFA8D8B9.toInt(), // 颜色标签（ARGB）
    val reminderEnabled: Boolean = true,   // 是否开启提醒（默认开启）
    val reminderMinutes: Int = 15,         // 提前多少分钟提醒（0~180，0=准点提醒，可自定义）
    val weekRanges: String = "",      // 多段周次，如 "4-7,9-16"；为空时用 startWeek..endWeek
    val credit: Double? = null,       // 学分
    val groupName: String = "",       // 合班 / 分班 / 教学班
    val campus: String = "",          // 校区
    val remark: String = "",          // 备注
    /**
     * 所属课表（学期）id，对应 [TimetableSheet.id]。
     * 0 表示"还没定"，入库时由 ViewModel 填成当前课表；老数据迁移后统一为 1。
     */
    val sheetId: Int = 0
) {
    /** 该课程覆盖的周次区间列表：多段周次优先，否则回退到起止周 */
    fun weekRangeList(): List<IntRange> {
        val parsed = parseWeekRanges(weekRanges)
        if (parsed.isNotEmpty()) return parsed
        val s = startWeek.coerceAtLeast(1)
        val e = endWeek.coerceAtLeast(s)
        return listOf(s..e)
    }

    /** 判断某一周是否有这门课（支持单双周 + 多段周次） */
    fun activeInWeek(week: Int): Boolean {
        val typeOk = when (weekType) {
            1 -> week % 2 == 1   // 单周
            2 -> week % 2 == 0   // 双周
            else -> true
        }
        if (!typeOk) return false
        return weekRangeList().any { week in it }
    }

    /** 周次显示文案："第4-7,9-16周" / "第17周" / "第4-16周（单周）" */
    fun weeksLabel(): String {
        val ranges = parseWeekRanges(weekRanges)
        val base = if (ranges.isNotEmpty()) {
            "第" + ranges.joinToString(",") { r ->
                if (r.first == r.last) "${r.first}" else "${r.first}-${r.last}"
            } + "周"
        } else if (startWeek == endWeek) {
            "第${startWeek}周"
        } else {
            "第${startWeek}-${endWeek}周"
        }
        return base + when (weekType) {
            1 -> "（单周）"
            2 -> "（双周）"
            else -> ""
        }
    }

    companion object {
        /** 把 "4-7,9-16"、"[4-7,9-16]周"、"4~7、9-16" 等统一解析为周次区间列表 */
        fun parseWeekRanges(raw: String?): List<IntRange> {
            if (raw.isNullOrBlank()) return emptyList()
            val cleaned = raw.replace(Regex("[\\[\\]【】()（）周\\s]"), "")
            val out = mutableListOf<IntRange>()
            for (part in cleaned.split(',', '，', '、', ';', '；')) {
                if (part.isBlank()) continue
                val m = Regex("^(\\d{1,2})(?:[-~—–至到](\\d{1,2}))?$").matchEntire(part.trim()) ?: continue
                val a = m.groupValues[1].toIntOrNull() ?: continue
                val b = m.groupValues[2].toIntOrNull() ?: a
                if (a < 1 || b < a) continue
                out += a..b
            }
            return out.sortedBy { it.first }
        }

        /** 区间列表 → 归一化字符串 "4-7,9-16"（单周只写数字） */
        fun formatWeekRanges(ranges: List<IntRange>): String =
            ranges.joinToString(",") { if (it.first == it.last) "${it.first}" else "${it.first}-${it.last}" }
    }
}

/** JSON 备份文件结构：课程列表 + 学期信息（v2 起课程带多段周次等字段，旧备份仍可导入） */
data class BackupData(
    val version: Int = 2,
    val semesterStart: String,   // 开学周一日期 yyyy-MM-dd
    val totalWeeks: Int,
    val courses: List<CourseEntity>
)