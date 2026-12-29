package com.campus.schedule.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.ui.theme.CoursePalette
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** OCR 识别结果：课程草稿 + 遮挡提示 + 表头元信息 */
data class OcrParseResult(
    val courses: List<CourseEntity> = emptyList(),
    val obscuredCount: Int = 0,
    val warnings: List<String> = emptyList(),
    val meta: OcrMeta = OcrMeta()
)

/** 课表顶部元信息（学院 / 年级 / 专业 / 班级 / 学期） */
data class OcrMeta(
    val title: String = "",
    val college: String = "",
    val grade: String = "",
    val major: String = "",
    val className: String = "",
    val classSize: Int? = null,
    val semester: String = ""
)

/**
 * 课表截图 OCR 识别 + 解析（v5：网格化，对齐"课表识别提示词"的拆分规则）。
 *
 * 识别步骤：
 * 1. 表头：找"星期一~星期日"得到 7 列的横坐标；
 * 2. 节次轴：找左侧"一/二/三/四/五"（或 1-2 等数字）得到 5 个节次块的行边界；
 * 3. 每个文字块按 (星期列, 节次块行) 落进 7×5 网格；
 * 4. 格内文字按"课程名 学分 教师 [周次]周 节次 地点/分班 校区 备注"拆成多条课程：
 *    - 同一格多门课（不同周次）按"周次锚点"切开，各自成一条；
 *    - 周次支持 [4-16]周、[17]周、[4-7,9-16]周 多段写法；
 *    - 折行文字自动拼回；
 *    - 空白且整块发黑的格子记为"遮挡"，不生成课程。
 * 结果只进草稿，校对页确认后才写库。
 */
object ScheduleOcrParser {

    private val dayTokenRegex = Regex("(?:星期|周)([一二三四五六日天])")
    private val dayFullRegex = Regex("^(?:星期|周)([一二三四五六日天])$")
    // 节次："1-2节" "3~4节"
    private val sectionRegex = Regex("(\\d{1,2})\\s*[-~—–至到]\\s*(\\d{1,2})\\s*节")
    // 周次锚点：[4-17]周 / [4-7,9-16]周 / 4-17周 / 【4-16】周
    private val weekTokenRegex = Regex(
        "[\\[【(]?((?:\\d{1,2}(?:\\s*[-~—–至到]\\s*\\d{1,2})?)" +
            "(?:\\s*[,，、]\\s*\\d{1,2}(?:\\s*[-~—–至到]\\s*\\d{1,2})?)*)[\\]】)]?\\s*周"
    )
    // "课程名 + 学分 + 教师"，如 高等数学AI5金晶 / 形势与政策I0.5任艳红
    private val creditTeacherRegex = Regex("^(.+?)(\\d{1,2}(?:\\.\\d{1,2})?)([\\u4e00-\\u9fa5]{2,4})$")
    private val creditOnlyRegex = Regex("^(.+?)(\\d{1,2}(?:\\.\\d{1,2})?)$")
    private val nameTeacherRegex = Regex("^(.+?)([\\u4e00-\\u9fa5]{2,4})$")

    // 格内尾部（节次之后）的组成元素：备注 / 校区 / 分班 / 地点，顺序不限
    private val remarkRegex = Regex("^(?:详细内容见|详见)?备注[：:]?\\d+")
    private val remarkAnywhereRegex = Regex("(?:详细内容见|详见)?备注[：:]?\\d+")
    private val campusRegex = Regex("^[\\u4e00-\\u9fa5]{1,3}校区")
    private val groupRegex = Regex("^(?:20)?\\d{2}级[\\u4e00-\\u9fa5A-Za-z0-9]+?班")
    private val locationRegex = Regex(
        "^[0-9A-Za-z\\u4e00-\\u9fa5]{0,10}?(?:教学楼|实验楼|实训楼|信息工程楼|逸夫楼|综合楼|楼|馆|教室|实训中心|中心|操场|体育场|运动场)[A-Za-z]?\\d{0,4}"
    )

    // 左侧节次轴中文大节次：一=第1-2节，二=3-4，三=5-6，四=7-8，五=9-10，六=11-12
    private val axisChineseMap = mapOf(
        "一" to (1 to 2), "二" to (3 to 4), "三" to (5 to 6),
        "四" to (7 to 8), "五" to (9 to 10), "六" to (11 to 12)
    )

    private val dayMap = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )

    /** 一个文字块（element 或 line）+ 坐标 */
    private data class Tok(
        val text: String, val left: Float, val right: Float,
        val top: Float, val bottom: Float
    ) {
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val h = (bottom - top).coerceAtLeast(1f)
    }

    private data class AxisLabel(val y: Float, val start: Int, val end: Int, val index: Int)
    private data class ParsedHead(val name: String, val credit: Double?, val teacher: String)
    private data class TailParts(
        val end: Int, val location: String, val campus: String, val group: String, val remark: String
    )

    suspend fun recognize(context: Context, uri: Uri, totalWeeks: Int): OcrParseResult {
        val bitmap = loadBitmap(context, uri)
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        try {
            var best: OcrParseResult? = null
            var bestScore = -1
            for (rotation in listOf(0, 90, 270, 180)) {
                val result = recognizer.process(InputImage.fromBitmap(bitmap, rotation)).await()
                val (parsed, score) = parseResult(result, bitmap, rotation, totalWeeks)
                if (score > bestScore) { best = parsed; bestScore = score }
                if (score >= 500 && parsed.courses.size >= 3) break
            }
            return best ?: OcrParseResult()
        } finally {
            recognizer.close()
        }
    }

    private fun loadBitmap(context: Context, uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val maxSide = maxOf(info.size.width, info.size.height)
            if (maxSide > 2048) {
                val scale = 2048f / maxSide
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1)
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 主解析流程
    // ------------------------------------------------------------------

    private fun parseResult(
        result: Text, bitmap: Bitmap?, rotation: Int, totalWeeks: Int
    ): Pair<OcrParseResult, Int> {
        val toks = mutableListOf<Tok>()
        val lines = mutableListOf<Tok>()
        for (block in result.textBlocks) for (line in block.lines) {
            val lb = line.boundingBox ?: continue
            val lt = line.text.trim()
            if (lt.isNotEmpty()) lines += Tok(lt, lb.left.toFloat(), lb.right.toFloat(), lb.top.toFloat(), lb.bottom.toFloat())
            for (el in line.elements) {
                val eb = el.boundingBox ?: continue
                val et = el.text.trim()
                if (et.isNotEmpty()) toks += Tok(et, eb.left.toFloat(), eb.right.toFloat(), eb.top.toFloat(), eb.bottom.toFloat())
            }
        }
        if (lines.isEmpty()) return OcrParseResult() to 0
        val units = if (toks.isNotEmpty()) toks else lines
        val meta = parseMeta(lines)

        // ---- 1. 表头：找"星期X"的横坐标 ----
        val header = detectHeader(units, lines)
        if (header == null) {
            // 找不到网格表头 → 按列表式课表（每条显式写"周X a-b节"）兜底
            val drafts = finishList(parseListFormat(result, totalWeeks))
            return OcrParseResult(courses = drafts, meta = meta) to drafts.size * 10
        }
        val centers = header.centers
        val colWidth = header.colWidth
        val headerBottom = header.bottom
        val firstColLeft = centers[1]!! - colWidth / 2f

        fun columnOf(cx: Float): Int =
            ((cx - centers[1]!!) / colWidth).roundToInt().coerceIn(0, 6) + 1

        // ---- 2. 左侧节次轴：一/二/三/四/五 或数字节次 ----
        val axisRaw = mutableListOf<AxisLabel>()
        for (u in units) {
            if (u.cx >= firstColLeft - 2f) continue
            if (u.top < headerBottom - 4f) continue
            val t = u.text.replace(" ", "").trim()
            parseBlockLabel(t)?.let { (s, e) ->
                axisRaw += AxisLabel(u.cy, s, e, s)
            }
        }
        val axis = axisRaw.groupBy { it.index }
            .map { (idx, ls) -> AxisLabel(ls.map { it.y }.average().toFloat(), ls.first().start, ls.first().end, idx) }
            .sortedBy { it.y }
        val imageBottom = bitmap?.height?.toFloat() ?: (units.maxOf { it.bottom } + 12f)
        val effectiveAxis = if (axis.isNotEmpty()) axis else listOf(
            AxisLabel((headerBottom + imageBottom) / 2f, 1, 2, 0)
        )
        val bandTops = effectiveAxis.mapIndexed { i, a ->
            if (i == 0) headerBottom else (effectiveAxis[i - 1].y + a.y) / 2f
        }
        val bandBottoms = effectiveAxis.mapIndexed { i, a ->
            if (i == effectiveAxis.lastIndex) imageBottom else (a.y + effectiveAxis[i + 1].y) / 2f
        }
        fun bandOf(cy: Float): Int {
            for (i in effectiveAxis.indices) {
                if (cy >= bandTops[i] && cy < bandBottoms[i]) return i
            }
            return if (cy < bandTops.first()) 0 else effectiveAxis.lastIndex
        }

        // ---- 3. 正文文字块落进 (星期列, 节次块) 网格 ----
        val cells = LinkedHashMap<Pair<Int, Int>, MutableList<Tok>>()
        val topLimit = headerBottom - 2f
        val leftLimit = firstColLeft - colWidth * 0.10f
        val rightLimit = (centers[7] ?: 0f) + colWidth * 0.60f
        for (u in units) {
            if (u.top < topLimit) continue
            if (u.cx < leftLimit || u.cx > rightLimit) continue
            if (dayFullRegex.matchEntire(u.text.replace(" ", "").trim()) != null) continue
            val key = columnOf(u.cx) to bandOf(u.cy)
            cells.getOrPut(key) { mutableListOf() } += u
        }

        // ---- 4. 遮黑格子检测（仅未旋转图片的坐标与 bitmap 一致）----
        var obscured = 0
        if (bitmap != null && rotation == 0) {
            for (d in 1..7) for (b in effectiveAxis.indices) {
                val toksInCell = cells[d to b]
                if (!toksInCell.isNullOrEmpty()) continue
                val left = (centers[d] ?: continue) - colWidth / 2f + 5f
                val rectL = max(0f, left)
                val rectT = max(0f, bandTops[b] + 5f)
                val rectR = min(bitmap.width.toFloat(), (centers[d] ?: 0f) + colWidth / 2f - 5f)
                val rectB = min(bitmap.height.toFloat(), bandBottoms[b] - 5f)
                if (rectR - rectL > 12f && rectB - rectT > 12f &&
                    isDarkRegion(bitmap, rectL.toInt(), rectT.toInt(), rectR.toInt(), rectB.toInt())
                ) obscured++
            }
        }

        // ---- 5. 逐格解析 ----
        val raws = mutableListOf<CourseEntity>()
        for (d in 1..7) for (b in effectiveAxis.indices) {
            val cellToks = cells[d to b] ?: continue
            val cellText = rowsToText(cellToks)
            if (cellText.isBlank()) continue
            val periods = effectiveAxis[b].let { it.start to it.end }
            raws += parseCell(cellText, d, periods, totalWeeks)
        }

        return finish(raws, 7, effectiveAxis.size, obscured, meta)
    }

    // ------------------------------------------------------------------
    // 表头 & 节次轴
    // ------------------------------------------------------------------

    private data class Header(val centers: Map<Int, Float>, val colWidth: Float, val bottom: Float)

    private fun detectHeader(units: List<Tok>, lines: List<Tok>): Header? {
        // 优先：单独成词的"星期X"
        data class Hit(val cx: Float, val cy: Float, val h: Float, val day: Int)
        val rawHits = mutableListOf<Hit>()
        for (u in units) {
            val cleaned = u.text.replace(" ", "").trim()
            val m = dayFullRegex.matchEntire(cleaned) ?: continue
            rawHits += Hit(u.cx, u.cy, u.h, dayMap.getValue(m.groupValues[1]))
        }
        val hits = mutableListOf<Hit>()
        var headerBottom = 0f
        if (rawHits.isNotEmpty()) {
            // 按纵坐标聚类，选"不同星期最多"的一行，避免正文里偶然出现的"周X"干扰
            val clusters = mutableListOf<MutableList<Hit>>()
            for (h in rawHits.sortedBy { it.cy }) {
                val last = clusters.lastOrNull()
                if (last != null && abs(h.cy - last.map { it.cy }.average()) < max(h.h, last.first().h) * 1.2f) {
                    last += h
                } else clusters += mutableListOf(h)
            }
            val best = clusters.maxByOrNull { c -> c.map { it.day }.distinct().size } ?: emptyList()
            hits += best
            headerBottom = best.maxOfOrNull { it.cy + it.h / 2f } ?: 0f
        }

        // 兜底：整行合并的"星期一 星期二 ..."按字符比例插值
        if (hits.map { it.day }.distinct().size < 5) {
            for (line in lines) {
                val clean = line.text.replace(" ", "")
                val ms = dayTokenRegex.findAll(clean).toList()
                if (ms.size < 5) continue
                val leftover = dayTokenRegex.replace(clean, "").replace(Regex("[\\s/、,，.\\-—|]"), "")
                if (leftover.isNotEmpty()) continue
                for (m in ms) {
                    val frac = (m.range.first + m.range.last + 1) / 2f / clean.length
                    hits += Hit(line.left + (line.right - line.left) * frac, line.cy, line.h,
                        dayMap.getValue(m.groupValues[1]))
                }
                headerBottom = max(headerBottom, line.bottom)
            }
        }

        val measured = hits.groupBy { it.day }
            .mapValues { (_, ls) -> ls.map { it.cx }.average().toFloat() }
            .toMutableMap()
        if (measured.size < 2) return null

        val days = measured.keys.sorted()
        val gaps = days.zipWithNext { a, b -> (measured[b]!! - measured[a]!!) / (b - a) }
            .filter { it > 10f }.sorted()
        val colWidth = if (gaps.isEmpty()) 100f else gaps[gaps.size / 2]
        val refDay = days.first()
        val refX = measured[refDay]!!
        val centers = (1..7).associateWith { d ->
            measured[d] ?: (refX + (d - refDay) * colWidth)
        }
        return Header(centers, colWidth, headerBottom)
    }

    /** 解析左侧节次轴文字，返回节次区间；不是节次轴返回 null */
    private fun parseBlockLabel(t: String): Pair<Int, Int>? {
        if (t.isEmpty() || t.length > 4) return null
        axisChineseMap[t]?.let { return it }
        val digit = Regex("^第?(\\d{1,2})(?:\\s*[-~—–至到]\\s*(\\d{1,2}))?节?$").matchEntire(t)
        if (digit != null) {
            val s = digit.groupValues[1].toIntOrNull() ?: return null
            val e = digit.groupValues[2].toIntOrNull() ?: s
            if (s in 1..12 && e in s..12) return s to e
        }
        return null
    }

    // ------------------------------------------------------------------
    // 格内解析
    // ------------------------------------------------------------------

    /** 格内文字按行重建：先按纵坐标聚类成行，行内按横坐标拼接 */
    private fun rowsToText(toks: List<Tok>): String {
        val rows = mutableListOf<MutableList<Tok>>()
        for (t in toks.sortedBy { it.cy }) {
            val last = rows.lastOrNull()
            if (last != null && abs(t.cy - last.map { it.cy }.average()) < max(t.h, last.first().h) * 0.6f) {
                last += t
            } else rows += mutableListOf(t)
        }
        return rows.sortedBy { r -> r.minOf { it.top } }
            .joinToString("") { r -> r.sortedBy { it.left }.joinToString("") { it.text.trim() } }
    }

    /**
     * 解析一个格子的文字为一门或多门课。
     * 有周次锚点（[..]周）时按锚点切分多门课；没有则走节次锚点兜底。
     */
    private fun parseCell(
        cellText: String, day: Int, blockPeriods: Pair<Int, Int>?, totalWeeks: Int
    ): List<CourseEntity> {
        val text = cellText.replace(Regex("\\s+"), "")
        if (text.isEmpty()) return emptyList()
        val anchors = weekTokenRegex.findAll(text).toList()
        if (anchors.isEmpty()) return parseCellFallback(text, day, blockPeriods, totalWeeks)

        val out = mutableListOf<CourseEntity>()
        var cursor = 0
        for ((idx, a) in anchors.withIndex()) {
            if (a.range.first < cursor) continue
            val rawHead = text.substring(cursor, a.range.first)
            val ranges = CourseEntity.parseWeekRanges(a.groupValues[1])
            var after = a.range.last + 1

            // 节次：紧跟"周"之后的 "a-b节"
            val sec = sectionRegex.find(text.substring(after))?.takeIf { it.range.first <= 4 }
            val start: Int; val end: Int
            if (sec != null) {
                val p1 = sec.groupValues[1].toIntOrNull() ?: 1
                val p2 = sec.groupValues[2].toIntOrNull() ?: p1
                start = min(p1, p2).coerceIn(1, 12)
                end = max(p1, p2).coerceIn(start, 12)
                after += sec.range.last + 1
            } else {
                val bp = blockPeriods ?: (1 to 2)
                start = bp.first; end = bp.second
            }

            // 尾部：地点 / 分班 / 校区 / 备注（顺序不限，循环消费）
            val tail = consumeTail(text, after)
            cursor = tail.end

            // 尾部被截断（如 "202..."）导致备注没吃到时，在下一门课之前再找一次备注
            var remark = tail.remark
            if (remark.isEmpty()) {
                val nextAnchorStart = anchors.getOrNull(idx + 1)?.range?.first ?: text.length
                if (nextAnchorStart > cursor) {
                    remark = remarkAnywhereRegex.find(text.substring(cursor, nextAnchorStart))?.value ?: ""
                }
            }

            val head = parseHead(rawHead)
            if (head.name.isBlank()) continue
            val maxWeek = totalWeeks.coerceAtLeast(1)
            val sw = (ranges.firstOrNull()?.first ?: 1).coerceIn(1, maxWeek)
            val ew = (ranges.lastOrNull()?.last ?: sw).coerceIn(sw, maxWeek)
            out += CourseEntity(
                name = head.name,
                teacher = head.teacher,
                location = tail.location,
                dayOfWeek = day,
                startPeriod = start,
                endPeriod = end,
                startWeek = sw,
                endWeek = ew,
                weekType = 0,
                colorArgb = 0,
                weekRanges = CourseEntity.formatWeekRanges(ranges),
                credit = head.credit,
                groupName = tail.group,
                campus = tail.campus,
                remark = remark
            )
        }
        return out
    }

    /** 没有周次锚点的格子：以 "a-b节" 为锚点兜底；都没有则整格当一门课 */
    private fun parseCellFallback(
        text: String, day: Int, blockPeriods: Pair<Int, Int>?, totalWeeks: Int
    ): List<CourseEntity> {
        val out = mutableListOf<CourseEntity>()
        val maxWeek = totalWeeks.coerceAtLeast(1)
        val secs = sectionRegex.findAll(text).toList()
        if (secs.isEmpty()) {
            val bp = blockPeriods ?: (1 to 2)
            val head = parseHead(text)
            if (head.name.isBlank()) return emptyList()
            out += CourseEntity(
                name = head.name, teacher = head.teacher, location = "",
                dayOfWeek = day, startPeriod = bp.first, endPeriod = bp.second,
                startWeek = 1, endWeek = maxWeek, weekType = 0, colorArgb = 0, credit = head.credit
            )
            return out
        }
        var cursor = 0
        for (s in secs) {
            if (s.range.first < cursor) continue
            val rawHead = text.substring(cursor, s.range.first)
            val tail = consumeTail(text, s.range.last + 1)
            cursor = tail.end
            val p1 = s.groupValues[1].toIntOrNull() ?: 1
            val p2 = s.groupValues[2].toIntOrNull() ?: p1
            val st = min(p1, p2).coerceIn(1, 12)
            val en = max(p1, p2).coerceIn(st, 12)
            val head = parseHead(rawHead)
            if (head.name.isBlank()) continue
            out += CourseEntity(
                name = head.name, teacher = head.teacher, location = tail.location,
                dayOfWeek = day, startPeriod = st, endPeriod = en,
                startWeek = 1, endWeek = maxWeek, weekType = 0, colorArgb = 0,
                credit = head.credit, groupName = tail.group, campus = tail.campus, remark = tail.remark
            )
        }
        return out
    }

    /** 拆"课程名 + 学分 + 教师"：高等数学AI5金晶 → (高等数学AI, 5, 金晶) */
    private fun parseHead(rawHead: String): ParsedHead {
        var h = rawHead.replace(Regex("\\s+"), "")
        h = h.trimStart('，', ',', '、', ';', '；', '。', '·', '.', '：', ':', '-', '—')
        if (h.isEmpty()) return ParsedHead("", null, "")
        creditTeacherRegex.matchEntire(h)?.let { m ->
            return ParsedHead(m.groupValues[1].trim(), m.groupValues[2].toDoubleOrNull(), m.groupValues[3])
        }
        creditOnlyRegex.matchEntire(h)?.let { m ->
            return ParsedHead(m.groupValues[1].trim(), m.groupValues[2].toDoubleOrNull(), "")
        }
        nameTeacherRegex.matchEntire(h)?.let { m ->
            if (m.groupValues[1].isNotBlank()) {
                return ParsedHead(m.groupValues[1].trim(), null, m.groupValues[2])
            }
        }
        return ParsedHead(h, null, "")
    }

    /** 从 from 开始循环消费"地点 / 分班 / 校区 / 备注"，直到下一个元素不再匹配 */
    private fun consumeTail(text: String, from: Int): TailParts {
        var after = from
        var loc = ""; var campus = ""; var group = ""; var remark = ""
        var progress = true
        while (progress) {
            progress = false
            if (after >= text.length) break
            val rest = text.substring(after)
            val mRemark = remarkRegex.find(rest)
            if (mRemark != null && mRemark.range.first == 0) {
                remark = mRemark.value; after += mRemark.range.last + 1; progress = true; continue
            }
            val mCampus = campusRegex.find(rest)
            if (mCampus != null && mCampus.range.first == 0) {
                campus = mCampus.value; after += mCampus.range.last + 1; progress = true; continue
            }
            val mGroup = groupRegex.find(rest)
            if (mGroup != null && mGroup.range.first == 0) {
                group = mGroup.value; after += mGroup.range.last + 1; progress = true; continue
            }
            val mLoc = locationRegex.find(rest)
            if (mLoc != null && mLoc.range.first == 0) {
                loc = mLoc.value; after += mLoc.range.last + 1; progress = true; continue
            }
        }
        return TailParts(after, loc, campus, group, remark)
    }

    // ------------------------------------------------------------------
    // 列表式课表兜底
    // ------------------------------------------------------------------

    private fun parseListFormat(result: Text, totalWeeks: Int): List<CourseEntity> {
        val out = mutableListOf<CourseEntity>()
        for (block in result.textBlocks) {
            val clean = block.text.replace(Regex("\\s+"), "")
            if (clean.isEmpty()) continue
            val day = dayTokenRegex.find(clean)?.groupValues?.get(1)?.let { dayMap[it] } ?: 1
            val body = dayTokenRegex.replace(clean, "")
            out += parseCell(body, day, null, totalWeeks)
        }
        return out
    }

    private fun finishList(raws: List<CourseEntity>): List<CourseEntity> =
        cleanDrafts(raws)
            .distinctBy { "${it.dayOfWeek}-${it.startPeriod}-${it.endPeriod}-${it.name}-${it.weekRanges}" }
            .sortedWith(compareBy({ it.dayOfWeek }, { it.startPeriod }))
            .mapIndexed { i, c -> c.copy(colorArgb = CoursePalette.colors[i % CoursePalette.colors.size]) }

    /**
     * 清洗识别出来的课程名，去掉表格里混进来的日期/时间前缀，并丢掉压根不是课名的脏数据。
     *
     * 典型脏数据：表头那一行的"12/14""1-2""第3节""08:00"被当成课程名；
     * 或者"12/15Math"这种日期和课名粘在一起的，清洗后保留 Math。
     */
    private fun cleanDrafts(raws: List<CourseEntity>): List<CourseEntity> {
        val datePrefix = Regex("^\\d{1,2}\\s*[/.\\-]\\s*\\d{1,2}(\\s*[日号])?(\\s*周?[一二三四五六日天])?\\s*")
        val timePrefix = Regex("^\\d{1,2}:\\d{2}(\\s*[-—~]\\s*\\d{1,2}:\\d{2})?\\s*")
        return raws.mapNotNull { c ->
            var n = c.name.trim()
            n = n.replace(datePrefix, "").replace(timePrefix, "").trim()
            n = n.trim('·', '-', '—', '：', ':', ' ')
            // 清洗完只剩数字/符号的，肯定不是课程名（真课名至少含一个字母或汉字）
            if (n.isEmpty() || n.none { it.isLetter() }) return@mapNotNull null
            c.copy(name = n)
        }
    }

    // ------------------------------------------------------------------
    // 元信息 / 遮挡检测
    // ------------------------------------------------------------------

    private fun parseMeta(lines: List<Tok>): OcrMeta {
        val top = lines.sortedBy { it.top }.take(8).joinToString(" ") { it.text }
        val compact = top.replace(Regex("\\s+"), " ")
        fun after(labelRegex: String): String {
            val m = Regex(labelRegex).find(compact) ?: return ""
            return compact.substring(m.range.last + 1).trimStart(':', '：', ' ').takeWhile { !it.isWhitespace() }
        }
        val title = Regex("\\S{2,20}20\\d{2}\\s*[-~—–]\\s*20\\d{2}\\s*学年\\S{0,15}课表").find(compact)?.value ?: ""
        val college = after("院[（(]?系[)）]?\\s*[/／]?\\s*部")
        val grade = after("年级")
        val major = after("专业")
        val classFull = after("班级")
        val className = classFull.substringBefore("[").substringBefore("【").trim()
        val classSize = Regex("班级\\S*?[\\[【](\\d{1,3})[\\]】]").find(compact)?.groupValues?.get(1)?.toIntOrNull()
        val semester = Regex("(20\\d{2})\\s*[-~—–]\\s*(20\\d{2})\\s*学年\\s*(第[一二三]学期)").find(compact)
            ?.let { "${it.groupValues[1]}-${it.groupValues[2]}学年${it.groupValues[3]}" } ?: ""
        return OcrMeta(title, college, grade, major, className, classSize, semester)
    }

    /** 区域内是否几乎全黑（表格被黑色遮挡块涂掉） */
    private fun isDarkRegion(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        val x0 = left.coerceIn(0, bitmap.width - 1)
        val y0 = top.coerceIn(0, bitmap.height - 1)
        val x1 = right.coerceIn(x0 + 1, bitmap.width)
        val y1 = bottom.coerceIn(y0 + 1, bitmap.height)
        if (x1 - x0 < 10 || y1 - y0 < 10) return false
        var sum = 0.0; var n = 0
        var y = y0 + 6
        while (y < y1 - 6) {
            var x = x0 + 6
            while (x < x1 - 6) {
                val p = bitmap.getPixel(x, y)
                val lum = 0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)
                sum += lum; n++
                x += 8
            }
            y += 8
        }
        return n > 0 && sum / n < 40.0
    }

    private fun finish(
        raws: List<CourseEntity>, headerCount: Int, axisCount: Int, obscured: Int, meta: OcrMeta
    ): Pair<OcrParseResult, Int> {
        val drafts = cleanDrafts(raws)
            .distinctBy { "${it.dayOfWeek}-${it.startPeriod}-${it.endPeriod}-${it.name}-${it.weekRanges}-${it.teacher}" }
            .sortedWith(compareBy({ it.dayOfWeek }, { it.startPeriod }, { it.startWeek }))
            .mapIndexed { i, c -> c.copy(colorArgb = CoursePalette.colors[i % CoursePalette.colors.size]) }
        val warnings = mutableListOf<String>()
        if (obscured > 0) {
            warnings += "有 ${obscured} 个格子被遮挡，内容不可见，请在课表里手动补录"
        }
        val result = OcrParseResult(courses = drafts, obscuredCount = obscured, warnings = warnings, meta = meta)
        val score = headerCount * 100 + axisCount * 20 + drafts.size * 10
        return result to score
    }
}