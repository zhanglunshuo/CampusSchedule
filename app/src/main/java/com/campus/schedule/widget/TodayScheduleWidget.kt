package com.campus.schedule.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.campus.schedule.MainActivity
import com.campus.schedule.data.AppDatabase
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.data.SettingsStore
import com.campus.schedule.data.WeekPlanner
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * 桌面小组件"今日课表"：
 * - 显示今天还剩哪些课（已上完的置灰）
 * - 顶部显示"今天 周三"和"第N周"
 * - 点一下直接进 App
 * - 数据由 ViewModel 在课程变化时主动刷新，另外每 30 分钟自动刷新一次
 */
class TodayScheduleWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = loadSnapshot(context)
        provideContent { WidgetContent(snapshot) }
    }
}

class TodayScheduleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TodayScheduleWidget()
}

// ---------------- 数据 ----------------

private data class TodayItem(
    val time: String,
    val title: String,
    /** 0=已上完 1=正在上 2=还没上 */
    val state: Int,
    /** 课程标签色 ARGB；0 表示未上色，用主色兜底 */
    val colorArgb: Int
)

private data class TodaySnapshot(
    val dayLabel: String,
    val weekLabel: String,
    /** 当前/下一节放大展示的主卡片；今天没课或已全部上完时为 null */
    val featured: TodayItem?,
    /** 今日其余课程（小格列出） */
    val others: List<TodayItem>,
    val extraCount: Int
)

/** 小组件里一条今日课程（已按本周调课/停课展开） */
private data class TodayCourse(
    val name: String,
    val startPeriod: Int,
    val endPeriod: Int,
    val location: String,
    val colorArgb: Int
)

private val DayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private const val MAX_ROWS = 3

private suspend fun loadSnapshot(context: Context): TodaySnapshot {
    val app = context.applicationContext
    val settings = SettingsStore(app).settings.first()
    // 用自定义作息（8~14 节、每节独立起止时间）
    PeriodTimes.configure(settings.periodSlots)

    val today = LocalDate.now()
    val days = ChronoUnit.DAYS.between(settings.semesterStart, today)
    val week = ((days / 7) + 1).toInt()
    val inSemester = week in 1..settings.totalWeeks

    val db = AppDatabase.get(app)
    val all = runCatching { db.courseDao().getAllOnce() }.getOrDefault(emptyList())
        // 多课表：只显示当前这张课表的课
        .filter { it.sheetId == settings.activeSheetId }
    // 本周的调课/停课记录：和课表页/导出图片共用 WeekPlanner，
    // 这样「同一周多天调课」「跨周调课」「停课覆盖旧调课」在小组件里也一致。
    val weekOverrides = if (inSemester) {
        runCatching { db.courseOverrideDao().getByWeek(week) }.getOrDefault(emptyList())
    } else emptyList()

    val now = LocalTime.now()
    val todayDow = today.dayOfWeek.value

    val courses = if (inSemester) {
        WeekPlanner.build(all, weekOverrides, week)
            .filter { !it.cancelled && it.day == todayDow }
            .map { TodayCourse(it.course.name, it.startPeriod, it.endPeriod, it.location, it.course.colorArgb) }
            .sortedBy { it.startPeriod }
    } else emptyList()

    val items = courses.map { c ->
        val start = PeriodTimes.startTime(c.startPeriod)
        val end = PeriodTimes.endTime(c.endPeriod)
        TodayItem(
            time = "$start-$end",
            title = if (c.location.isBlank()) c.name else "${c.name} · ${c.location}",
            state = when {
                now.isAfter(end) -> 0
                !now.isBefore(start) -> 1
                else -> 2
            },
            colorArgb = c.colorArgb
        )
    }

    // 主卡片：优先"正在上"，否则取最早的一节"还没上"；都没有则不放大
    val featuredIdx = items.indexOfFirst { it.state == 1 }.let {
        if (it >= 0) it else items.indexOfFirst { it.state == 2 }
    }
    val featured = items.getOrNull(featuredIdx)
    val others = if (featuredIdx >= 0) items.filterIndexed { i, _ -> i != featuredIdx } else items

    return TodaySnapshot(
        dayLabel = DayNames[todayDow - 1],
        weekLabel = if (inSemester) "第${week}周" else "假期",
        featured = featured,
        others = others.take(MAX_ROWS),
        extraCount = (others.size - MAX_ROWS).coerceAtLeast(0)
    )
}

// ---------------- 界面 ----------------

private val BgColor = Color(0xFFF7FAF8)
private val TitleColor = Color(0xFF2F3B33)
private val SubColor = Color(0xFF6B7A70)
private val DoneColor = Color(0xFFB6C2B9)
private val AccentColor = Color(0xFF4C9A82)

/** 底色亮度低（饱和色）配白字，浅底色配深字 */
private fun contrastOn(bg: Color): Color {
    val l = 0.299f * bg.red + 0.587f * bg.green + 0.114f * bg.blue
    return if (l < 0.62f) Color.White else TitleColor
}

/** 课程色兜底：未上色（0）用主色 */
private fun swatch(argb: Int): Color =
    if (argb == 0) AccentColor else Color(argb)

@Composable
private fun WidgetContent(s: TodaySnapshot) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(BgColor)
            .cornerRadius(20.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(14.dp)
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "今天 ${s.dayLabel}",
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = ColorProvider(TitleColor))
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                s.weekLabel,
                style = TextStyle(fontSize = 11.sp, color = ColorProvider(AccentColor))
            )
        }

        Spacer(GlanceModifier.height(10.dp))

        if (s.featured == null && s.others.isEmpty()) {
            Text(
                "今天没课，好好休息",
                style = TextStyle(fontSize = 12.sp, color = ColorProvider(SubColor))
            )
        } else {
            s.featured?.let { FeaturedCard(it) }
            if (s.featured != null) Spacer(GlanceModifier.height(8.dp))
            s.others.forEach { item -> SmallRow(item) }
            if (s.extraCount > 0) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    "还有 ${s.extraCount} 节…",
                    style = TextStyle(fontSize = 10.sp, color = ColorProvider(SubColor))
                )
            }
        }
    }
}

/** 主卡片：当前/下一节放大，用课程色块铺底 */
@Composable
private fun FeaturedCard(item: TodayItem) {
    val bg = swatch(item.colorArgb)
    val fg = contrastOn(bg)
    Column(
        GlanceModifier
            .fillMaxWidth()
            .background(ColorProvider(bg))
            .cornerRadius(14.dp)
            .padding(12.dp)
    ) {
        Text(
            if (item.state == 1) "正在上课" else "下一节",
            style = TextStyle(fontSize = 10.sp, color = ColorProvider(fg.copy(alpha = 0.85f)))
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            item.title,
            maxLines = 2,
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = ColorProvider(fg))
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            item.time,
            style = TextStyle(fontSize = 12.sp, color = ColorProvider(fg.copy(alpha = 0.9f)))
        )
    }
}

/** 其余课程小格：左侧课程色点 + 课程名 + 时间 */
@Composable
private fun SmallRow(item: TodayItem) {
    val dim = item.state == 0
    Row(
        GlanceModifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            GlanceModifier
                .size(10.dp)
                .background(ColorProvider(swatch(item.colorArgb)))
                .cornerRadius(3.dp)
        ) {}
        Spacer(GlanceModifier.width(8.dp))
        Text(
            item.time,
            modifier = GlanceModifier.width(76.dp),
            style = TextStyle(
                fontSize = 10.sp,
                color = ColorProvider(if (dim) DoneColor else SubColor)
            )
        )
        Text(
            item.title,
            modifier = GlanceModifier.defaultWeight(),
            maxLines = 1,
            style = TextStyle(
                fontSize = 12.sp,
                color = ColorProvider(if (dim) DoneColor else TitleColor)
            )
        )
    }
}
