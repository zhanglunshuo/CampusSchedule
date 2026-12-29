package com.campus.schedule.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 一套独立的课表（一个学期一张）：
 * 每张课表有自己的开学日期与总周数，课程按 [CourseEntity.sheetId] 归属。
 *
 * 为什么要这样拆：一个学年通常有"上学期/下学期"，甚至还有"辅修课表"。
 * 之前只有一套学期设置，切学期就得清空重录；现在每张课表独立，随时切。
 *
 * 持久化：DataStore 里存一个 JSON 数组字符串（不占 Room 表，避免动已有库结构）。
 */
data class TimetableSheet(
    val id: Int,
    val name: String,
    val semesterStart: LocalDate,
    val totalWeeks: Int
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("start", semesterStart.toString())
        .put("weeks", totalWeeks)

    /** 学期类型：第一学期（秋季，8/31 开学）/ 第二学期（春季，次年 3/1 开学） */
    enum class TermType(val label: String) {
        FIRST("第一学期"),
        SECOND("第二学期");

        companion object {
            val labels get() = entries.map { it.label }
            fun fromLabel(label: String) = entries.firstOrNull { it.label == label } ?: FIRST
        }
    }

    companion object {
        /** 默认课表 id：老版本升级上来的课程全部归到这张里 */
        const val DEFAULT_ID = 1
        const val MAX_SHEETS = 8

        /**
         * 按学期类型取默认开学日期：
         * 第一学期 = 当年 8/31（秋季）；第二学期 = 次年 3/1（春季）。
         * @param academicYear 学年起始年，如 2026 表示 2026-2027 学年
         */
        fun defaultStart(term: TermType, academicYear: Int): LocalDate = when (term) {
            TermType.FIRST -> LocalDate.of(academicYear, 8, 31)
            TermType.SECOND -> LocalDate.of(academicYear + 1, 3, 1)
        }

        /** 课表默认名：2026-2027第一学期 / 2026-2027第二学期 */
        fun defaultName(term: TermType, academicYear: Int): String =
            "$academicYear-${academicYear + 1}${term.label}"

        /** 根据今天日期推断默认的（学年起始年, 学期类型） */
        fun defaultsFromDate(today: LocalDate): Pair<Int, TermType> = when (today.monthValue) {
            // 3~7 月在上一学年的春季学期；8~12 月在本学年秋季学期；1、2 月仍在上一学年秋季学期
            in 3..7 -> Pair(today.year - 1, TermType.SECOND)
            in 8..12 -> Pair(today.year, TermType.FIRST)
            else -> Pair(today.year - 1, TermType.FIRST)
        }

        fun defaultSheet(
            start: LocalDate = LocalDate.of(2026, 8, 31),
            weeks: Int = 18
        ): TimetableSheet = TimetableSheet(DEFAULT_ID, "2026-2027第一学期", start, weeks.coerceIn(1, 30))

        /**
         * 出厂默认的两个学期（2026-2027 学年，陇东学院实际校历）：
         * 第一学期 2026-08-31（周一）开学，第二学期 2027-03-01（周一）开学，各 18 周。
         */
        fun defaultSheets(): List<TimetableSheet> = listOf(
            TimetableSheet(DEFAULT_ID, "2026-2027第一学期", LocalDate.of(2026, 8, 31), 18),
            TimetableSheet(2, "2026-2027第二学期", LocalDate.of(2027, 3, 1), 18)
        )

        fun listToJson(list: List<TimetableSheet>): String {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        /** 解析失败返回 null（调用方用自己的兜底值），单条坏数据会被跳过 */
        fun listFromJson(raw: String?): List<TimetableSheet>? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val arr = JSONArray(raw)
                val out = mutableListOf<TimetableSheet>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optInt("id", 0)
                    val name = o.optString("name", "").ifBlank { "课表$id" }
                    val start = runCatching { LocalDate.parse(o.optString("start")) }.getOrNull() ?: continue
                    val weeks = o.optInt("weeks", 20).coerceIn(1, 30)
                    if (id <= 0) continue
                    out += TimetableSheet(id, name, start, weeks)
                }
                out.distinctBy { it.id }.sortedBy { it.id }
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }

        /** 下一张课表的 id（不复用已删除的 id，避免旧课程错挂到新课表） */
        fun nextId(list: List<TimetableSheet>): Int =
            (list.maxOfOrNull { it.id } ?: 0) + 1
    }
}
