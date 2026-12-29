package com.campus.schedule.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.campus.schedule.data.AppSettings
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.data.CourseOverride
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.data.WeekPlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 把某一周的课表画成一张 PNG（离线绘制，不截屏）：
 * - 好处：不受屏幕滚动位置影响，整周 8~14 节全画进去，分辨率固定（1600px 宽，发微信不糊）
 * - 与屏幕一致：用同一套 [WeekPlanner] 结果渲染，停课=灰卡"已停课"，调课=带"调"角标
 * - 生成后交给系统分享面板（ACTION_SEND），可发微信/QQ、存相册、发邮件
 */
object ScheduleImageExporter {

    // ---- 画布尺寸（px）----
    private const val PAD = 40f          // 外边距
    private const val AXIS_W = 150f      // 左侧节次栏宽
    private const val COL_W = 200f       // 每天列宽
    private const val ROW_H = 132f       // 每节行高
    private const val HEADER_H = 104f    // 表头（周一…周日）高
    private const val TITLE_H = 132f     // 标题区高
    private const val GAP = 6f           // 卡片与格线间距

    private val DayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    private val DateFmt = DateTimeFormatter.ofPattern("M/d")

    // ---- 配色（与 App 主题一致）----
    private const val BG = 0xFFFFFFFF.toInt()
    private const val GRID = 0xFFE8F0E9.toInt()
    private const val TEXT_DARK = 0xFF2F3B33.toInt()
    private const val TEXT_SUB = 0xFF6B7A70.toInt()
    private const val GREEN = 0xFF4C9A82.toInt()
    private const val CANCELLED_BG = 0xFFE6EAE6.toInt()
    private const val MOVED_TAG = 0xFFE6854C.toInt()

    /**
     * 生成图片文件（放在 cache/schedule_images 下），返回 File。
     * 同一周重复导出会覆盖同一个文件。
     */
    suspend fun exportWeek(
        context: Context,
        settings: AppSettings,
        courses: List<CourseEntity>,
        overrides: List<CourseOverride>,
        week: Int
    ): File = withContext(Dispatchers.IO) {
        // 确保节次时间是这份设置算出来的（小组件/提醒可能改过全局值）
        PeriodTimes.configure(settings.periodSlots)
        val periodCount = PeriodTimes.PERIOD_COUNT

        val width = (PAD * 2 + AXIS_W + COL_W * 7).toInt()
        val height = (PAD * 2 + TITLE_H + HEADER_H + ROW_H * periodCount).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BG)

        val monday = settings.semesterStart.plusWeeks((week - 1).toLong())
        val dates = (0..6).map { monday.plusDays(it.toLong()) }

        drawTitle(canvas, week, dates, settings, width)
        drawHeader(canvas, dates)
        drawGrid(canvas, periodCount)
        drawBlocks(canvas, WeekPlanner.build(courses, overrides, week))

        val dir = File(context.cacheDir, "schedule_images").apply { mkdirs() }
        val file = File(dir, "课表_第${week}周.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        file
    }

    /** 打开系统分享面板把这个文件发出去 */
    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            // Android 10 起：只给 EXTRA_STREAM 不会把读权限传给目标 App / 系统预览，
            // 必须放进 ClipData，否则分享面板里缩略图和部分应用会报 Permission Denial。
            clipData = ClipData.newUri(context.contentResolver, "课表图片", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享课表图片").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // 从非 Activity 上下文启动时需要
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    // ---------------- 具体绘制 ----------------

    private fun drawTitle(
        canvas: Canvas,
        week: Int,
        dates: List<LocalDate>,
        settings: AppSettings,
        width: Int
    ) {
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_DARK
            textSize = 52f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("第${week}周 · 校园课表", PAD, PAD + 56f, title)

        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_SUB
            textSize = 30f
        }
        val range = "${dates.first().format(DateFmt)} - ${dates.last().format(DateFmt)}"
        val info = "$range   共 ${settings.totalWeeks} 周"
        canvas.drawText(info, PAD, PAD + 100f, sub)

        // 右上角小圆点 + 学期信息，纯装饰
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GREEN }
        canvas.drawCircle(width - PAD - 12f, PAD + 46f, 12f, dot)
        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GREEN
            textSize = 26f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("CampusSchedule", width - PAD - 34f, PAD + 54f, brand)
    }

    private fun drawHeader(canvas: Canvas, dates: List<LocalDate>) {
        val top = PAD + TITLE_H
        // 左侧"节次"两个字
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_SUB
            textSize = 26f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("节次", PAD + AXIS_W / 2, top + HEADER_H / 2 + 9f, axisPaint)

        val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_DARK
            textSize = 32f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_SUB
            textSize = 24f
            textAlign = Paint.Align.CENTER
        }
        DayNames.forEachIndexed { i, name ->
            val cx = PAD + AXIS_W + COL_W * i + COL_W / 2
            canvas.drawText(name, cx, top + 46f, dayPaint)
            canvas.drawText(dates[i].format(DateFmt), cx, top + 82f, datePaint)
        }
        // 表头下分隔线
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GRID
            strokeWidth = 2f
        }
        canvas.drawLine(
            PAD, top + HEADER_H, PAD + AXIS_W + COL_W * 7, top + HEADER_H, line
        )
    }

    private fun drawGrid(canvas: Canvas, periodCount: Int) {
        val gridTop = PAD + TITLE_H + HEADER_H
        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GRID }
        val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_DARK
            textSize = 28f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_SUB
            textSize = 20f
            textAlign = Paint.Align.CENTER
        }

        for (p in 1..periodCount) {
            val top = gridTop + ROW_H * (p - 1)

            // 左侧：节次 + 起止时间
            canvas.drawText("$p", PAD + AXIS_W / 2, top + ROW_H / 2 - 4f, numPaint)
            canvas.drawText(
                PeriodTimes.startTime(p).toString(), PAD + AXIS_W / 2, top + ROW_H / 2 + 22f, timePaint
            )
            canvas.drawText(
                PeriodTimes.endTime(p).toString(), PAD + AXIS_W / 2, top + ROW_H / 2 + 46f, timePaint
            )

            // 7 天的空白格子（浅底 + 圆角）
            for (d in 0..6) {
                val left = PAD + AXIS_W + COL_W * d
                val rect = RectF(left + GAP, top + GAP, left + COL_W - GAP, top + ROW_H - GAP)
                canvas.drawRoundRect(rect, 10f, 10f, cellPaint)
            }
        }
    }

    private fun drawBlocks(canvas: Canvas, items: List<com.campus.schedule.data.PlacedCourse>) {
        val gridTop = PAD + TITLE_H + HEADER_H

        items.forEach { item ->
            val c = item.course
            val left = PAD + AXIS_W + COL_W * (item.day - 1)
            val top = gridTop + ROW_H * (item.startPeriod - 1)
            val span = (item.endPeriod - item.startPeriod + 1).coerceAtLeast(1)
            val rect = RectF(
                left + GAP + 1f,
                top + GAP + 1f,
                left + COL_W - GAP - 1f,
                top + ROW_H * span - GAP - 1f
            )
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (item.cancelled) CANCELLED_BG else c.colorArgb
            }
            canvas.drawRoundRect(rect, 12f, 12f, fill)

            val textColor = if (item.cancelled) blend(TEXT_DARK, BG, 0.55f) else TEXT_DARK
            val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = textColor
                textSize = 24f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = textColor
                textSize = 20f
                alpha = 200
            }

            val textX = rect.left + 12f
            val maxWidth = rect.width() - 24f - if (item.moved) 34f else 0f

            // "调"角标
            if (item.moved) {
                val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = MOVED_TAG
                    textSize = 18f
                    textAlign = Paint.Align.CENTER
                }
                val tagRect = RectF(rect.right - 34f, rect.top + 8f, rect.right - 8f, rect.top + 34f)
                canvas.drawRoundRect(tagRect, 6f, 6f, tagPaint)
                val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 17f
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText(
                    "调",
                    (tagRect.left + tagRect.right) / 2,
                    tagRect.centerY() + 7f,
                    tagText
                )
            }

            // 课程名（自动换行，最多 4 行）+ 教室 + 停课标记
            val bottom = drawWrapped(
                canvas, c.name, textX, rect.top + 32f, maxWidth,
                namePaint, maxLines = if (span > 1) 4 else 2, lineGap = 6f
            )
            var lineY = bottom + 26f
            if (item.cancelled) {
                canvas.drawText("已停课", textX, lineY.coerceAtMost(rect.bottom - 10f), smallPaint)
            } else {
                if (item.location.isNotBlank() && lineY <= rect.bottom - 10f) {
                    canvas.drawText("@${item.location}", textX, lineY, smallPaint)
                    lineY += 24f
                }
                // 空间够就补一行老师
                if (span >= 3 && c.teacher.isNotBlank() && lineY <= rect.bottom - 10f) {
                    canvas.drawText(c.teacher, textX, lineY, smallPaint)
                }
            }
        }
    }

    /** 逐字测量换行，返回最后一行的基线 y */
    private fun drawWrapped(
        canvas: Canvas,
        text: String,
        x: Float,
        firstBaseline: Float,
        maxWidth: Float,
        paint: Paint,
        maxLines: Int,
        lineGap: Float
    ): Float {
        var y = firstBaseline
        var line = StringBuilder()
        var lines = 0
        val lineHeight = paint.textSize + lineGap

        for (ch in text) {
            val test = line.toString() + ch
            if (paint.measureText(test) > maxWidth && line.isNotEmpty()) {
                canvas.drawText(line.toString(), x, y, paint)
                lines++
                if (lines >= maxLines) return y
                line = StringBuilder(ch.toString())
                y += lineHeight
            } else {
                line.append(ch)
            }
        }
        if (line.isNotEmpty()) {
            canvas.drawText(line.toString(), x, y, paint)
        }
        return y
    }

    /** 简单混色：把 fg 按比例混到 bg 上 */
    private fun blend(fg: Int, bg: Int, ratio: Float): Int {
        val r = (Color.red(fg) * (1 - ratio) + Color.red(bg) * ratio).toInt()
        val g = (Color.green(fg) * (1 - ratio) + Color.green(bg) * ratio).toInt()
        val b = (Color.blue(fg) * (1 - ratio) + Color.blue(bg) * ratio).toInt()
        return Color.rgb(r, g, b)
    }
}
