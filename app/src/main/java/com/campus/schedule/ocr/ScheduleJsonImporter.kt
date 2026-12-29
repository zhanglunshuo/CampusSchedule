package com.campus.schedule.ocr

import com.campus.schedule.data.BackupData
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.ui.theme.CoursePalette
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.LocalDate

/**
 * JSON → 课程草稿 / 备份数据。
 *
 * 支持两种 schema：
 * 1. 「课表识别提示词」要求大模型返回的结构：
 *    { meta:{...}, courses:[{weekday, block, startSection, endSection, courseName, credit, teacher,
 *      weeksRaw, weeksRanges:[{start,end}], location, campus, group, remark}], obscured:[...] }
 * 2. 设置页导出的备份结构（CourseEntity 字段名）：
 *    { version, semesterStart, totalWeeks, courses:[{name, teacher, dayOfWeek, ...}] }
 */
object ScheduleJsonImporter {

    private val dayMap = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )

    /** 粗判一段 JSON 是不是大模型识别结果（带 courseName/weekday 字段） */
    fun looksLikeRecognition(text: String): Boolean = runCatching {
        val root = JsonParser.parseString(stripFence(text))
        val arr = when {
            root.isJsonObject && root.asJsonObject.get("courses")?.isJsonArray == true ->
                root.asJsonObject.getAsJsonArray("courses")
            root.isJsonArray -> root.asJsonArray
            else -> null
        } ?: return false
        val first = arr.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        first.has("courseName") || first.has("weekday") || first.has("startSection")
    }.getOrDefault(false)

    /** 解析大模型返回的识别 JSON → 课程草稿 */
    fun parse(text: String): OcrParseResult {
        val root = JsonParser.parseString(stripFence(text))
        val obj = if (root.isJsonObject) root.asJsonObject else null
        val arr: JsonArray = when {
            obj != null && obj.get("courses")?.isJsonArray == true -> obj.getAsJsonArray("courses")
            root.isJsonArray -> root.asJsonArray
            else -> throw IllegalArgumentException("JSON 中找不到 courses 数组")
        }
        val meta = parseMeta(obj?.get("meta")?.takeIf { it.isJsonObject }?.asJsonObject)
        val obscured = obj?.get("obscured")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0

        val drafts = mutableListOf<CourseEntity>()
        var skipped = 0
        for (el in arr) {
            if (!el.isJsonObject) { skipped++; continue }
            val c = courseOf(el.asJsonObject)
            if (c == null) skipped++ else drafts += c
        }

        val valid = drafts
            .distinctBy { "${it.dayOfWeek}-${it.startPeriod}-${it.endPeriod}-${it.name}-${it.weekRanges}-${it.teacher}" }
            .sortedWith(compareBy({ it.dayOfWeek }, { it.startPeriod }, { it.startWeek }))
            .mapIndexed { i, c -> c.copy(colorArgb = CoursePalette.colors[i % CoursePalette.colors.size]) }

        val warnings = mutableListOf<String>()
        if (skipped > 0) warnings += "有 $skipped 条记录缺少课程名或格式不正确，已跳过"
        if (obscured > 0) warnings += "原课表有 $obscured 个格子被遮挡，内容不可见，请在课表里手动补录"
        if (valid.isEmpty()) warnings += "没有解析出任何课程"
        return OcrParseResult(courses = valid, obscuredCount = obscured, warnings = warnings, meta = meta)
    }

    /** 解析设置页导出的备份 JSON（兼容 v1 旧备份） */
    fun parseBackup(text: String): BackupData {
        val root = JsonParser.parseString(stripFence(text))
        require(root.isJsonObject) { "备份文件格式不正确" }
        val o = root.asJsonObject
        val arr = o.get("courses")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw IllegalArgumentException("备份文件中没有课程数据")
        val courses = mutableListOf<CourseEntity>()
        for (el in arr) {
            if (!el.isJsonObject) continue
            val co = el.asJsonObject
            val base = courseOf(co) ?: continue
            courses += base.copy(
                colorArgb = co.int("colorArgb") ?: CoursePalette.colors[0],
                reminderEnabled = co.bool("reminderEnabled") ?: true,
                reminderMinutes = (co.int("reminderMinutes") ?: 15).coerceIn(0, 180)
            )
        }
        val semesterStart = o.str("semesterStart").ifBlank { LocalDate.now().toString() }
        val totalWeeks = (o.int("totalWeeks") ?: 18).coerceIn(1, 30)
        return BackupData(
            version = o.int("version") ?: 1,
            semesterStart = semesterStart,
            totalWeeks = totalWeeks,
            courses = courses
        )
    }

    // ------------------------------------------------------------------

    private fun courseOf(o: JsonObject): CourseEntity? {
        val name = o.str("courseName", "name")
        if (name.isBlank()) return null

        // 星期：weekday/dayOfWeek 数字，或从 "星期一" 文本里取
        var day = o.int("weekday", "dayOfWeek", "day") ?: 0
        if (day !in 1..7) {
            val ds = o.str("weekdayText", "dayText", "weekday")
            day = Regex("[一二三四五六日天]").find(ds)?.value?.let { dayMap[it] } ?: 1
        }
        day = day.coerceIn(1, 7)

        // 节次：优先起止节次，其次按 block（1~5 → 1-2/3-4/5-6/7-8/9-10）换算
        val def = blockPeriods(o.int("block"))
        var sp = o.int("startSection", "startPeriod") ?: def.first
        var ep = o.int("endSection", "endPeriod") ?: def.second
        // 与自定义作息上限（8~14 节）保持一致，不能截到 12 节
        sp = sp.coerceIn(1, 14)
        ep = ep.coerceIn(sp, 14)

        // 周次：weeksRanges 优先 → weeksRaw 解析 → startWeek/endWeek
        val ranges = mutableListOf<IntRange>()
        val wr = o.get("weeksRanges") ?: o.get("weeks_ranges")
        if (wr != null && wr.isJsonArray) {
            for (r in wr.asJsonArray) {
                if (!r.isJsonObject) continue
                val ro = r.asJsonObject
                val s = ro.int("start") ?: continue
                val e = ro.int("end") ?: s
                if (s >= 1 && e >= s) ranges += s..e
            }
        }
        if (ranges.isEmpty()) ranges += CourseEntity.parseWeekRanges(o.str("weeksRaw", "weeks"))
        if (ranges.isEmpty()) {
            val sw = o.int("startWeek") ?: 1
            val ew = o.int("endWeek") ?: sw
            if (sw >= 1 && ew >= sw) ranges += sw..ew
        }
        val sorted = ranges.sortedBy { it.first }
        val sw = sorted.firstOrNull()?.first ?: 1
        val ew = sorted.ifEmpty { listOf(1..1) }.last().last

        return CourseEntity(
            name = name,
            teacher = o.str("teacher"),
            location = o.str("location"),
            dayOfWeek = day,
            startPeriod = sp,
            endPeriod = ep,
            startWeek = sw,
            endWeek = ew,
            weekType = (o.int("weekType") ?: 0).coerceIn(0, 2),
            colorArgb = 0,
            weekRanges = CourseEntity.formatWeekRanges(sorted),
            credit = o.dbl("credit"),
            groupName = o.str("group", "groupName", "classGroup"),
            campus = o.str("campus"),
            remark = o.str("remark", "note")
        )
    }

    private fun blockPeriods(block: Int?): Pair<Int, Int> = when (block) {
        1 -> 1 to 2
        2 -> 3 to 4
        3 -> 5 to 6
        4 -> 7 to 8
        5 -> 9 to 10
        6 -> 11 to 12
        else -> 1 to 2
    }

    private fun parseMeta(o: JsonObject?): OcrMeta {
        if (o == null) return OcrMeta()
        return OcrMeta(
            title = o.str("title"),
            college = o.str("college"),
            grade = o.str("grade"),
            major = o.str("major"),
            className = o.str("className"),
            classSize = o.int("classSize"),
            semester = o.str("semester")
        )
    }

    /** 去掉大模型常见的 ```json 代码围栏 / 前后说明文字，截出 JSON 主体 */
    private fun stripFence(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            val nl = s.indexOf('\n')
            s = if (nl >= 0) s.substring(nl + 1) else s.removePrefix("```").removePrefix("json").removePrefix("JSON")
            s = s.trim().removeSuffix("```").trim()
        }
        val firstObj = s.indexOf('{')
        val firstArr = s.indexOf('[')
        val start = listOf(firstObj, firstArr).filter { it >= 0 }.minOrNull()
        if (start != null && start > 0) {
            val end = maxOf(s.lastIndexOf('}'), s.lastIndexOf(']'))
            if (end > start) s = s.substring(start, end + 1)
        }
        return s
    }

    // ---- JsonObject 安全取值 ----

    private fun JsonObject.str(vararg keys: String): String {
        for (k in keys) {
            val e = get(k) ?: continue
            if (e.isJsonPrimitive) return e.asString.trim()
        }
        return ""
    }

    private fun JsonObject.int(vararg keys: String): Int? {
        for (k in keys) {
            val e = get(k) ?: continue
            if (!e.isJsonPrimitive) continue
            val p = e.asJsonPrimitive
            if (p.isNumber) return p.asInt
            if (p.isString) p.asString.trim().toIntOrNull()?.let { return it }
        }
        return null
    }

    private fun JsonObject.dbl(vararg keys: String): Double? {
        for (k in keys) {
            val e = get(k) ?: continue
            if (!e.isJsonPrimitive) continue
            val p = e.asJsonPrimitive
            if (p.isNumber) return p.asDouble
            if (p.isString) p.asString.trim().toDoubleOrNull()?.let { return it }
        }
        return null
    }

    private fun JsonObject.bool(vararg keys: String): Boolean? {
        for (k in keys) {
            val e = get(k) ?: continue
            if (!e.isJsonPrimitive) continue
            val p = e.asJsonPrimitive
            if (p.isBoolean) return p.asBoolean
            if (p.isString) p.asString.trim().toBooleanStrictOrNull()?.let { return it }
        }
        return null
    }
}