package com.campus.schedule.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

/**
 * 一节课的时间段（HH:mm 字符串，便于直接持久化与展示）。
 */
data class PeriodSlot(
    val start: String,
    val end: String
) {
    val startTime: LocalTime get() = LocalTime.parse(start)
    val endTime: LocalTime get() = LocalTime.parse(end)

    /** "08:00-08:50" */
    val label: String get() = "$start-$end"
}

/**
 * 作息表工具：节数 8~14，每节独立的开始/结束时间。
 *
 * 持久化格式（DataStore 里存一个字符串）：
 * `[{"s":"08:00","e":"08:50"},{"s":"09:00","e":"09:50"}, ...]`
 *
 * 默认值为陇东学院实际作息（11 节）。
 */
object PeriodSchedule {

    const val MIN_COUNT = 8
    const val MAX_COUNT = 14

    /** 默认 11 节（陇东学院实际作息） */
    val DEFAULT: List<PeriodSlot> = listOf(
        "08:00" to "08:50", "09:00" to "09:50", "10:10" to "11:00", "11:10" to "12:00",
        "14:30" to "15:20", "15:30" to "16:20", "16:40" to "17:30", "17:40" to "18:30",
        "19:30" to "20:20", "20:30" to "21:20", "21:30" to "22:20"
    ).map { PeriodSlot(it.first, it.second) }

    fun toJson(slots: List<PeriodSlot>): String {
        val arr = JSONArray()
        slots.forEach { s -> arr.put(JSONObject().put("s", s.start).put("e", s.end)) }
        return arr.toString()
    }

    /** 解析失败、数量越界、时间格式非法时返回 null，交由调用方兜底 */
    fun fromJson(raw: String?): List<PeriodSlot>? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<PeriodSlot>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val s = o.getString("s")
                val e = o.getString("e")
                // 先校验格式，非法直接抛异常 → 整体返回 null
                LocalTime.parse(s)
                LocalTime.parse(e)
                out += PeriodSlot(s, e)
            }
            out.takeIf { it.size in MIN_COUNT..MAX_COUNT }
        }.getOrNull()
    }

    /**
     * 旧版数据兼容：老键是"每节开始时间列表 + 统一时长"，
     * 这里换算成"每节开始/结束时间"。数量或格式不合法则回落到默认作息。
     */
    fun fromLegacy(startTimes: List<String>, durationMinutes: Int): List<PeriodSlot> {
        val safeDuration = durationMinutes.coerceIn(20, 120)
        val list = startTimes.mapNotNull { raw ->
            runCatching {
                val s = LocalTime.parse(raw)
                PeriodSlot(s.toString(), s.plusMinutes(safeDuration.toLong()).toString())
            }.getOrNull()
        }
        return list.takeIf { it.size in MIN_COUNT..MAX_COUNT } ?: DEFAULT
    }

    /**
     * 调整节数：多了就用"上一节结束 + 10 分钟"续排 45 分钟一节的默认时间，少了就截断尾部。
     */
    fun resize(old: List<PeriodSlot>, newCount: Int): List<PeriodSlot> {
        val target = newCount.coerceIn(MIN_COUNT, MAX_COUNT)
        if (target == old.size) return old
        if (target < old.size) return old.take(target)
        val out = old.toMutableList()
        while (out.size < target) {
            val last = out.lastOrNull()
            val start = if (last == null) LocalTime.parse("08:00")
            else last.endTime.plusMinutes(10)
            out += PeriodSlot(start.toString(), start.plusMinutes(45).toString())
        }
        return out
    }
}
