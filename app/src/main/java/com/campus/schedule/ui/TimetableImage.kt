package com.campus.schedule.ui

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
import com.campus.schedule.data.PeriodTimes
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate

/**
 * 课表图片导出的一行数据：某门课在这一天的第几节到第几节。
 * （停课/调课在导出图里也会体现，和课表页保持一致）
 */
data class TimetableRow(
    val name: String,
    val day: Int,
    val startPeriod: Int,
    val endPeriod: Int,
    val location: String,
    val colorArgb: Int,
    val cancelled: Boolean = false,
    val moved: Boolean = false
)

/**
 * 把"某一周的课表"画成 PNG 并调系统分享。
 *
 * 为什么要用 Canvas 手画，而不是截 Compose 的 View：
 * 1. 截屏受可见区域限制，7 天 x 12 节通常超出屏幕；
 * 2. 需要在小组件/后台等没有 View 的场景复用；
 * 3. Canvas 出图分辨率可控（固定 1080 宽），分享到微信不会被压得很糊。
 */
object TimetableImage {

    private const val W = 1080
    private const val PAD = 26f
    private const val AXIS = 96f
    private const val HEADER = 96f
    private const val ROW_H = 108f
    private const val TITLE_H = 132f
    private const val FOOTER_H = 68f

    private val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF22312B.toInt()
        textSize = 44f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7A887E.toInt()
        textSize = 24f
    }
    private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF22312B.toInt()
        textSize = 26f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A968D.toInt()
        textSize = 19f
        textAlign = Paint.Align.CENTER
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3C4A41.toInt()
        textSize = 24f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A968D.toInt()
        textSize = 16f
        textAlign = Paint.Align.CENTER
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE4E9E5.toInt()
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF20302A.toInt()
        textSize = 23f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val locPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4A5A50.toInt()
        textSize = 18f
    }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 18f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE6854C.toInt()
        style = Paint.Style.FILL
    }
    private val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF9AA79E.toInt()
        textSize = 20f
    }

    /**
     * 渲染成位图（纯计算，不碰 UI 线程以外的东西，可以放到 Dispatchers.Default）。
     *
     * @param monday 该周周一
     * @param rows 该周要显示的所有条目（由课表页按 override 展开后传入）
     */
    fun render(
        settings: AppSettings,
        week: Int,
        monday: LocalDate,
        rows: List<TimetableRow>
    ): Bitmap {
        val count = PeriodTimes.PERIOD_COUNT.coerceIn(1, 30)
        val height = (TITLE_H + HEADER + ROW_H * count + FOOTER_H).toInt()
        val bmp = Bitmap.createBitmap(W, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        // ---- 标题 ----
        canvas.drawText("第${week}周 课表", PAD, 72f, titlePaint)
        val sunday = monday.plusDays(6)
        val activeCount = rows.count { !it.cancelled }
        canvas.drawText(
            "${monday.monthValue}月${monday.dayOfMonth}日 - ${sunday.monthValue}月${sunday.dayOfMonth}日" +
                "  ·  共 ${activeCount} 节课",
            PAD, 112f, subPaint
        )

        // ---- 表头（周一到周日 + 日期）----
        val gridLeft = PAD + AXIS
        val colW = (W - gridLeft - PAD) / 7f
        val headerTop = TITLE_H
        for (i in 0 until 7) {
            val cx = gridLeft + colW * i + colW / 2f
            canvas.drawText(dayNames[i], cx, headerTop + 38f, dayPaint)
            val d = monday.plusDays(i.toLong())
            canvas.drawText("${d.monthValue}/${d.dayOfMonth}", cx, headerTop + 68f, datePaint)
        }

        val gridTop = TITLE_H + HEADER

        // ---- 网格线 ----
        for (i in 0..7) {
            val x = gridLeft + colW * i
            canvas.drawLine(x, gridTop, x, gridTop + ROW_H * count, gridPaint)
        }
        for (p in 0..count) {
            val y = gridTop + ROW_H * p
            canvas.drawLine(PAD, y, W - PAD, y, gridPaint)
        }

        // ---- 左侧节次轴：节次 + 起止时间 ----
        for (p in 1..count) {
            val top = gridTop + ROW_H * (p - 1)
            canvas.drawText("$p", PAD + AXIS / 2f, top + 42f, axisPaint)
            canvas.drawText(PeriodTimes.startTime(p).toString(), PAD + AXIS / 2f, top + 68f, timePaint)
            canvas.drawText(PeriodTimes.endTime(p).toString(), PAD + AXIS / 2f, top + 88f, timePaint)
        }

        // ---- 课程卡片 ----
        rows.forEach { row ->
            val dayIdx = (row.day - 1).coerceIn(0, 6)
            val sp = row.startPeriod.coerceIn(1, count)
            val ep = row.endPeriod.coerceIn(sp, count)
            val left = gridLeft + colW * dayIdx + 4f
            val right = left + colW - 8f
            val top = gridTop + ROW_H * (sp - 1) + 4f
            val bottom = gridTop + ROW_H * ep - 4f
            val rect = RectF(left, top, right, bottom)

            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (row.cancelled) 0xFFE6EAE6.toInt() else row.colorArgb
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(rect, 12f, 12f, fill)

            // "调"角标
            var textRight = right - 10f
            if (row.moved) {
                val tagW = 38f
                val tagRect = RectF(right - tagW - 8f, top + 8f, right - 8f, top + 34f)
                canvas.drawRoundRect(tagRect, 6f, 6f, tagBgPaint)
                canvas.drawText("调", tagRect.centerX(), tagRect.bottom - 6f, tagPaint)
                textRight = tagRect.left - 6f
            }

            val textLeft = left + 10f
            val maxWidth = (textRight - textLeft).coerceAtLeast(30f)
            val availHeight = bottom - top - 16f
            val lines = wrap(row.name, namePaint, maxWidth, (availHeight / 26f).toInt().coerceIn(1, 3))
            var ty = top + 28f
            lines.forEach { line ->
                canvas.drawText(line, textLeft, ty, namePaint)
                ty += 26f
            }
            when {
                row.cancelled -> canvas.drawText("已停课", textLeft, ty + 2f, locPaint)
                row.location.isNotBlank() -> {
                    val locLines = wrap("@" + row.location, locPaint, maxWidth, 2)
                    locLines.forEach { line ->
                        canvas.drawText(line, textLeft, ty + 2f, locPaint)
                        ty += 22f
                    }
                }
            }
        }

        // ---- 页脚 ----
        canvas.drawText(
            "由「校园课表」生成 · 作息 ${count} 节 / 第 1 节 ${PeriodTimes.startTime(1)} 起" +
                " · 开学 ${settings.semesterStart}",
            PAD, height - 26f, footerPaint
        )
        return bmp
    }

    /** 按像素宽度逐字折行（中文没有空格，只能按字符量） */
    private fun wrap(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(ch)
            if (paint.measureText(sb.toString()) > maxWidth) {
                sb.deleteCharAt(sb.length - 1)
                if (sb.isEmpty()) continue
                out += sb.toString()
                sb.setLength(0)
                sb.append(ch)
                if (out.size == maxLines) return out
            }
        }
        if (sb.isNotEmpty() && out.size < maxLines) out += sb.toString()
        return out
    }

    /**
     * 存到 cacheDir/share 并经 FileProvider 分享出去。
     * @return 生成的图片文件（失败时抛出，由调用方提示）
     */
    fun share(context: Context, bitmap: Bitmap, week: Int): File {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, "课表_第${week}周.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "第${week}周课表")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "分享课表图片"))
        return file
    }
}
