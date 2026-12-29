package com.campus.schedule.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.compose.ui.platform.LocalContext
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.data.CourseOverride
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.data.PlacedCourse
import com.campus.schedule.data.TimetableSheet
import com.campus.schedule.data.WeekPlanner
import com.campus.schedule.R
import com.campus.schedule.ui.ScheduleImageExporter
import com.campus.schedule.ui.ScheduleViewModel
import com.campus.schedule.ui.theme.CourseTextDark
import com.campus.schedule.ui.theme.contrastOn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

private val CellHeight = 56.dp
private val AxisWidth = 46.dp
private val DayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private val DayChars = listOf("一", "二", "三", "四", "五", "六", "日")

/** 用背景亮度判断当前是否深色模式，卡片层不用逐层透传 darkMode */
@Composable
private fun currentIsDark(): Boolean {
    val c = MaterialTheme.colorScheme.background
    val luminance = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue
    return luminance < 0.5f
}

/**
 * 课表主界面：周视图（周一到周日 x 当前节数），支持切换周数。
 * - 单击课程 → 编辑；长按课程 → 编辑/删除/复制到/本周停课/本周调课/撤销本周调整
 * - 单击空白格 → 按该天该节快速新建课程
 * - 左右滑动切换周数
 * - 当前节次高亮；"显示非本周"开启后，其他周的课淡色显示
 * - 顶栏"分享"图标 → 把当前这周课表导出成 PNG 分享给同学
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ScheduleScreen(vm: ScheduleViewModel, nav: NavController) {
    val courses by vm.courses.collectAsStateWithLifecycle()
    val overrides by vm.overrides.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val week by vm.currentWeek.collectAsStateWithLifecycle()
    val dbReady by vm.dbReady.collectAsStateWithLifecycle()
    var longPressed by remember { mutableStateOf<PlacedCourse?>(null) }
    var cancelTarget by remember { mutableStateOf<PlacedCourse?>(null) }
    var moveTarget by remember { mutableStateOf<PlacedCourse?>(null) }
    var copyTarget by remember { mutableStateOf<PlacedCourse?>(null) }
    // 导出图片中：防止连点重复生成
    var exporting by remember { mutableStateOf(false) }
    // 是否把"不在本周"的课程也淡色画出来（默认关，避免太乱）
    var showOtherWeeks by rememberSaveable { mutableStateOf(false) }
    // 视图模式：0=周视图 1=日视图
    var viewMode by rememberSaveable { mutableIntStateOf(0) }
    // 日视图选中的星期：0=自动（本周看今天，其他周看周一）
    var daySel by rememberSaveable { mutableIntStateOf(0) }
    // 课表切换菜单 / 新建、重命名弹窗
    var sheetMenuOpen by remember { mutableStateOf(false) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var showRenameSheet by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    // 每 30 秒走一次，让"当前节次高亮 / 今日概览"跟着时间走
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalTime.now()
            delay(30_000)
        }
    }

    val today = LocalDate.now()
    val monday = settings.semesterStart.plusWeeks((week - 1).toLong())
    val weekDates = (0..6).map { monday.plusDays(it.toLong()) }
    val sunday = weekDates.last()

    val todayWeek = vm.weekOfToday(settings)
    val isCurrentWeek = week == todayWeek
    val inSemester = todayWeek in 1..settings.totalWeeks

    // 本周要显示的条目（含停课/调课处理）
    val weekItems = remember(courses, overrides, week) {
        WeekPlanner.build(courses, overrides, week)
    }

    // 今天（按真实"本周"算）的课程，已剔除停课、已按调课后的时间/教室
    val todayCourses = remember(courses, overrides, todayWeek, today, inSemester) {
        if (!inSemester) emptyList()
        else WeekPlanner.build(courses, overrides, todayWeek)
            .filter { it.day == today.dayOfWeek.value && !it.cancelled }
            .sortedBy { it.startPeriod }
    }
    // 结束时间早于开始时间说明这一节跨了零点（如 23:25-00:10），按"次日"算，否则会被误判成已上完
    val nextCourse = todayCourses.firstOrNull {
        val start = PeriodTimes.startTime(it.startPeriod)
        val end = PeriodTimes.endTime(it.endPeriod)
        val endDay = if (end.isBefore(start)) today.plusDays(1) else today
        LocalDateTime.of(endDay, end).isAfter(LocalDateTime.of(today, now))
    }

    // 当前正上着的节次（只在显示本周时高亮）
    val nowPeriod = if (isCurrentWeek) {
        (1..PeriodTimes.PERIOD_COUNT).firstOrNull { p ->
            !now.isBefore(PeriodTimes.startTime(p)) && now.isBefore(PeriodTimes.endTime(p))
        } ?: 0
    } else 0

    // 日视图要显示哪一天：用户手选了就用手选的；没选时"本周看今天、其他周看周一"
    val effectiveDay = daySel.takeIf { it in 1..7 }
        ?: if (isCurrentWeek) today.dayOfWeek.value else 1

    /** 删除单门课 + 底部提示条里给"撤销" */
    fun deleteWithUndo(c: CourseEntity) {
        vm.deleteCourse(c)
        scope.launch {
            val r = snackbar.showSnackbar(
                message = "已删除「${c.name}」",
                actionLabel = "撤销",
                duration = SnackbarDuration.Short
            )
            if (r == SnackbarResult.ActionPerformed) vm.restoreCourses(listOf(c))
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("校园课表", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                actions = {
                    // 导出当前这周课表为图片并分享（交给系统分享面板，选微信/QQ/相册都行）
                    IconButton(
                        enabled = !exporting,
                        onClick = {
                            exporting = true
                            scope.launch {
                                val result = runCatching {
                                    ScheduleImageExporter.exportWeek(context, settings, courses, overrides, week)
                                }
                                exporting = false
                                result.onSuccess { file ->
                                    val ok = runCatching { ScheduleImageExporter.share(context, file) }
                                    if (ok.isFailure) snackbar.showSnackbar("分享失败：${ok.exceptionOrNull()?.message}")
                                }.onFailure {
                                    snackbar.showSnackbar("导出图片失败：${it.message}")
                                }
                            }
                        }
                    ) {
                        if (exporting) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Share, "导出课表图片")
                        }
                    }
                    IconButton(onClick = {
                        showOtherWeeks = !showOtherWeeks
                    }) {
                        Icon(
                            if (showOtherWeeks) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            if (showOtherWeeks) "隐藏非本周课程" else "显示非本周课程"
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            FloatingActionButton(onClick = { nav.navigate("edit") }) { Icon(Icons.Default.Add, "添加课程") }
        }
    ) { padding ->
        Column(Modifier.padding(padding)) {
            // ---- 今日概览 ----
            if (isCurrentWeek && inSemester && todayCourses.isNotEmpty()) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    )
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "今天 ${DayNames[today.dayOfWeek.value - 1]} ${today.monthValue}/${today.dayOfMonth}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                "共 ${todayCourses.size} 节",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        if (nextCourse != null) {
                            Text(
                                "下一节 ${PeriodTimes.startTime(nextCourse.startPeriod)} ${nextCourse.course.name}" +
                                    if (nextCourse.location.isNotBlank()) " · ${nextCourse.location}" else "",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text("今天的课都上完了 🎉", fontSize = 12.sp)
                        }
                    }
                }
            }

            // ---- 课表（学期）切换 + 周/日视图切换 ----
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    AssistChip(
                        onClick = { sheetMenuOpen = true },
                        label = {
                            Text(
                                settings.activeSheetName,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(15.dp))
                        },
                        trailingIcon = {
                            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
                        }
                    )
                    DropdownMenu(expanded = sheetMenuOpen, onDismissRequest = { sheetMenuOpen = false }) {
                        settings.sheets.forEach { sheet ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (sheet.id == settings.activeSheetId) "✓ ${sheet.name}" else sheet.name,
                                        fontSize = 13.sp
                                    )
                                },
                                onClick = {
                                    sheetMenuOpen = false
                                    daySel = 0
                                    vm.switchSheet(sheet.id)
                                }
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("新建课表…", fontSize = 13.sp) },
                            onClick = { sheetMenuOpen = false; showCreateSheet = true }
                        )
                        DropdownMenuItem(
                            text = { Text("重命名当前课表…", fontSize = 13.sp) },
                            onClick = { sheetMenuOpen = false; showRenameSheet = true }
                        )
                        DropdownMenuItem(
                            text = { Text("管理课表（设置页）", fontSize = 13.sp) },
                            onClick = { sheetMenuOpen = false; nav.navigate("settings") }
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                // 周视图 / 日视图
                listOf("周", "日").forEachIndexed { i, label ->
                    if (i > 0) Spacer(Modifier.width(6.dp))
                    FilterChip(
                        selected = viewMode == i,
                        onClick = { viewMode = i },
                        label = { Text(label, fontSize = 12.sp) },
                        modifier = Modifier.height(34.dp)
                    )
                }
            }

            // ---- 周数切换栏 + 学期进度 ----
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                IconButton(onClick = { if (week > 1) vm.currentWeek.value = week - 1 }) {
                    Icon(Icons.Default.ChevronLeft, "上一周")
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("第 $week 周", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${monday.monthValue}.${monday.dayOfMonth} - ${sunday.monthValue}.${sunday.dayOfMonth}",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { if (week < settings.totalWeeks) vm.currentWeek.value = week + 1 }) {
                    Icon(Icons.Default.ChevronRight, "下一周")
                }
                TextButton(onClick = { vm.currentWeek.value = todayWeek }, enabled = week != todayWeek) {
                    Text("回本周")
                }
            }
            LinearProgressIndicator(
                progress = { (week.toFloat() / settings.totalWeeks).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp).padding(horizontal = 16.dp)
            )

            // ---- 首次使用引导（等数据库读完再判断，避免启动闪一下）----
            if (dbReady && courses.isEmpty()) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                ) {
                    Column(
                        Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Image(
                            painter = painterResource(R.drawable.mascot_family),
                            contentDescription = "吉祥物家族",
                            modifier = Modifier.fillMaxWidth().height(96.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("还没有课程", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "先在设置里填好开学日期，再拍照导入课表或手动添加。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { nav.navigate("ocr") }) { Text("拍照导入") }
                            OutlinedButton(onClick = { nav.navigate("edit") }) { Text("手动添加") }
                        }
                    }
                }
            }

            if (viewMode == 0) {
            // ---- 表头：周一 ~ 周日 + 对应日期 ----
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Spacer(Modifier.width(AxisWidth))
                DayNames.forEachIndexed { i, name ->
                    val date = weekDates[i]
                    val isToday = date == today
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                name, fontSize = 12.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                if (isToday) "今" else "${date.monthValue}/${date.dayOfMonth}",
                                fontSize = 9.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // ---- 课表网格（纵向可滚动，左右滑动切周）----
            var dragTotal by remember { mutableStateOf(0f) }
            Row(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .pointerInput(week, settings.totalWeeks) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragTotal = 0f },
                            onHorizontalDrag = { _, delta -> dragTotal += delta },
                            onDragEnd = {
                                if (dragTotal < -110f && week < settings.totalWeeks) {
                                    vm.currentWeek.value = week + 1
                                } else if (dragTotal > 110f && week > 1) {
                                    vm.currentWeek.value = week - 1
                                }
                            }
                        )
                    }
                    .padding(bottom = 80.dp)
            ) {
                // 左侧节次轴：节次 + 上课/下课时间（当前节次高亮）
                Column(Modifier.width(AxisWidth)) {
                    repeat(PeriodTimes.PERIOD_COUNT) { i ->
                        val p = i + 1
                        val isNow = p == nowPeriod
                        Column(
                            Modifier.height(CellHeight).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                if (isNow) "▶$p" else "$p",
                                fontSize = 12.sp,
                                fontWeight = if (isNow) FontWeight.Bold else FontWeight.Medium,
                                color = if (isNow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                PeriodTimes.startTime(p).toString(), fontSize = 8.sp, lineHeight = 10.sp,
                                color = if (isNow) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                PeriodTimes.endTime(p).toString(), fontSize = 8.sp, lineHeight = 10.sp,
                                color = if (isNow) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        }
                    }
                }
                // 7 天列
                for (day in 1..7) {
                    Box(Modifier.weight(1f).height(CellHeight * PeriodTimes.PERIOD_COUNT)) {
                        // 背景格线：点空白格 = 按该天该节新建课程
                        Column {
                            repeat(PeriodTimes.PERIOD_COUNT) { i ->
                                val p = i + 1
                                val isNow = p == nowPeriod
                                Box(
                                    Modifier.height(CellHeight).fillMaxWidth()
                                        .padding(1.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            if (isNow) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                        )
                                        .clickable {
                                            nav.navigate("edit?courseId=0&draftIndex=-1&day=$day&period=$p")
                                        }
                                )
                            }
                        }

                        // "不在本周"的课：可选淡色打底（不参与调停课）
                        if (showOtherWeeks) {
                            courses.filter { it.dayOfWeek == day && !it.activeInWeek(week) }.forEach { c ->
                                DimCourseCard(c) { nav.navigate("edit?courseId=${c.id}") }
                            }
                        }

                        // 本周的课：按 override 展开（停课灰卡 / 调课带"调"角标）
                        weekItems.filter { it.day == day }.forEach { item ->
                            CourseCard(
                                item = item,
                                onClick = { nav.navigate("edit?courseId=${item.course.id}") },
                                onLongClick = { longPressed = item }
                            )
                        }
                    }
                }
            }
            } else {
                // ---- 日视图：单独看某一天（同样支持停课/调课、点空白新建、长按菜单）----
                DayScheduleView(
                    day = effectiveDay,
                    weekDates = weekDates,
                    today = today,
                    items = weekItems,
                    nowPeriod = nowPeriod,
                    onSelectDay = { daySel = it },
                    onOpenCourse = { id -> nav.navigate("edit?courseId=$id") },
                    onNewCourse = { d, p -> nav.navigate("edit?courseId=0&draftIndex=-1&day=$d&period=$p") },
                    onLongPress = { longPressed = it }
                )
            }
        }
    }

    // ---- 长按弹窗：课程信息 + 编辑/删除/本周停课/本周调课/撤销调整 ----
    longPressed?.let { item ->
        val c = item.course
        // 这门课在本周是否有调整记录（用于显示"撤销"）
        val hasOverride = overrides.any { it.courseId == c.id && it.week == week }
        AlertDialog(
            onDismissRequest = { longPressed = null },
            title = { Text(c.name) },
            text = {
                val lines = buildList {
                    if (item.moved) {
                        add("本周已调课 → ${DayNames[item.day - 1]} 第${item.startPeriod}-${item.endPeriod}节")
                    }
                    if (item.cancelled) add("本周已停课")
                    add("原安排：${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节")
                    add("时间：${PeriodTimes.rangeLabel(item.startPeriod, item.endPeriod)}")
                    if (item.location.isNotBlank()) {
                        add("教室：${item.location}" + if (c.campus.isNotBlank()) "（${c.campus}）" else "")
                    }
                    if (c.teacher.isNotBlank()) add("老师：${c.teacher}")
                    add(c.weeksLabel())
                    c.credit?.let { add("学分：${formatCredit(it)}") }
                    if (c.groupName.isNotBlank()) add("分班：${c.groupName}")
                    if (c.remark.isNotBlank()) add("备注：${c.remark}")
                    add("——")
                    add("下面的调整只影响第${week}周")
                }
                Column {
                    Text(lines.joinToString("\n"), fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    // 用列表式按钮，避免 AlertDialog 只有两个按钮放不下
                    TextButton(onClick = { longPressed = null; nav.navigate("edit?courseId=${c.id}") }) {
                        Text("编辑课程")
                    }
                    if (item.cancelled) {
                        TextButton(onClick = {
                            longPressed = null
                            vm.clearOverride(c, week)
                        }) { Text("撤销本周停课") }
                    } else {
                        TextButton(onClick = {
                            longPressed = null
                            cancelTarget = item
                        }) { Text("本周停课") }
                        TextButton(onClick = {
                            longPressed = null
                            moveTarget = item
                        }) { Text("本周调课（改时间/教室）") }
                    }
                    // 复制：新建一条内容相同、换个星期/节次的课程（原课不动）
                    TextButton(onClick = {
                        longPressed = null
                        copyTarget = item
                    }) { Text("复制到其他时段…") }
                    if (hasOverride && !item.cancelled) {
                        TextButton(onClick = {
                            longPressed = null
                            vm.clearOverride(c, week)
                        }) { Text("撤销本周调整") }
                    }
                    TextButton(onClick = { longPressed = null; deleteWithUndo(c) }) {
                        Text("删除这门课", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { longPressed = null }) { Text("关闭") }
            }
        )
    }

    // ---- 停课确认 ----
    cancelTarget?.let { item ->
        val c = item.course
        AlertDialog(
            onDismissRequest = { cancelTarget = null },
            title = { Text("第${week}周停课") },
            text = {
                Text(
                    "「${c.name}」在第${week}周（${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节）停课。\n\n" +
                        "本周不会再弹提醒；其他周不受影响。之后想恢复，长按这张灰卡点「撤销本周停课」即可。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    cancelTarget = null
                    vm.cancelWeek(c, week)
                }) { Text("确认停课") }
            },
            dismissButton = { TextButton(onClick = { cancelTarget = null }) { Text("取消") } }
        )
    }

    // ---- 调课编辑 ----
    moveTarget?.let { item ->
        val c = item.course
        key(c.id) {
            QuickMoveDialog(
                courseName = c.name,
                originalLabel = "${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节 · ${c.location} · ${c.weeksLabel()}",
                totalWeeks = settings.totalWeeks,
                initialWeek = week,
                initialDay = item.day,
                initialStart = item.startPeriod,
                initialEnd = item.endPeriod,
                initialLocation = item.location,
                initialScope = com.campus.schedule.ui.MoveScope.THIS_WEEK,
                onDismiss = { moveTarget = null },
                onConfirm = { scope, weeks, days, s, e, loc ->
                    moveTarget = null
                    vm.applyMove(c, scope, weeks, days, s, e, loc, sourceWeek = week)
                }
            )
        }
    }

    // ---- 复制到其他时段 ----
    copyTarget?.let { item ->
        val c = item.course
        CopyCourseDialog(
            courseName = c.name,
            initialStart = item.startPeriod,
            initialEnd = item.endPeriod,
            initialLocation = item.location,
            onDismiss = { copyTarget = null },
            onConfirm = { days, start, end, location ->
                copyTarget = null
                vm.copyCourse(c, days, start, end, location)
            }
        )
    }

    // ---- 新建课表 ----
    if (showCreateSheet) {
        CreateSheetDialog(
            defaultWeeks = settings.totalWeeks,
            existingNames = settings.sheets.map { it.name },
            onDismiss = { showCreateSheet = false },
            onConfirm = { name, start, weeks ->
                showCreateSheet = false
                daySel = 0
                vm.createSheet(name, start, weeks)
            }
        )
    }

    // ---- 重命名当前课表 ----
    if (showRenameSheet) {
        SheetNameDialog(
            title = "重命名课表",
            initial = settings.activeSheetName,
            hint = "只改名字，课程和学期设置不受影响。",
            confirmLabel = "保存",
            onDismiss = { showRenameSheet = false },
            onConfirm = { name ->
                showRenameSheet = false
                vm.renameActiveSheet(name)
            }
        )
    }
}

/** 课表名输入弹窗（新建 / 重命名共用） */
@Composable
private fun SheetNameDialog(
    title: String,
    initial: String,
    hint: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(12); error = null },
                    label = { Text("课表名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (text.isBlank()) error = "课表名不能为空" else onConfirm(text)
            }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/**
 * 新建课表弹窗：选「学年 + 第几学期」，名称和开学日期自动生成。
 * 第一学期默认 8/31（秋季）开学，第二学期默认次年 3/1（春季）开学。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CreateSheetDialog(
    defaultWeeks: Int,
    existingNames: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (name: String, start: LocalDate, weeks: Int) -> Unit
) {
    // 默认选当前学期；如果同名课表已存在，自动换到另一学期，避免用户误点 + 学年
    val (defYear, defTerm) = remember(existingNames) {
        val (y0, t0) = TimetableSheet.defaultsFromDate(LocalDate.now())
        if (existingNames.none { it == TimetableSheet.defaultName(t0, y0) }) {
            y0 to t0
        } else if (t0 == TimetableSheet.TermType.FIRST) {
            y0 to TimetableSheet.TermType.SECOND
        } else {
            (y0 + 1) to TimetableSheet.TermType.FIRST
        }
    }
    var year by remember { mutableStateOf(defYear) }
    var term by remember { mutableStateOf(defTerm) }
    var weeks by remember { mutableStateOf(defaultWeeks.coerceIn(1, 30)) }

    val name = TimetableSheet.defaultName(term, year)
    val start = TimetableSheet.defaultStart(term, year)
    val duplicate = existingNames.any { it == name }
    val weekday = DayChars[start.dayOfWeek.value - 1]

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建课表") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("学期", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TimetableSheet.TermType.entries.forEach { t ->
                            FilterChip(
                                selected = term == t,
                                onClick = { term = t },
                                label = { Text(t.label) }
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("学年", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = { year = (year - 1).coerceIn(2000, 2100) }) {
                        Icon(Icons.Default.Remove, "减一年")
                    }
                    Text("$year-${year + 1}")
                    IconButton(onClick = { year = (year + 1).coerceIn(2000, 2100) }) {
                        Icon(Icons.Default.Add, "加一年")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("总周数", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = { weeks = (weeks - 1).coerceIn(1, 30) }) {
                        Icon(Icons.Default.Remove, "减一周")
                    }
                    Text("$weeks 周")
                    IconButton(onClick = { weeks = (weeks + 1).coerceIn(1, 30) }) {
                        Icon(Icons.Default.Add, "加一周")
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("名称：$name", fontSize = 13.sp)
                        Text("开学：$start（周$weekday）", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            if (term == TimetableSheet.TermType.FIRST) "第一学期 8/31 开学（秋季）"
                            else "第二学期 3/1 开学（春季）",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (duplicate) {
                    Text("已存在同名课表，仍可以创建。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, start, weeks) }) { Text("创建") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/**
 * 日视图：左边节次时间轴，右边这一天的时间线。
 * 与周视图共用同一份 [WeekPlanner] 数据，停课灰卡、调课"调"角标表现一致。
 */
@Composable
private fun DayScheduleView(
    day: Int,
    weekDates: List<LocalDate>,
    today: LocalDate,
    items: List<PlacedCourse>,
    nowPeriod: Int,
    onSelectDay: (Int) -> Unit,
    onOpenCourse: (Long) -> Unit,
    onNewCourse: (day: Int, period: Int) -> Unit,
    onLongPress: (PlacedCourse) -> Unit
) {
    val dayItems = items.filter { it.day == day }.sortedBy { it.startPeriod }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 80.dp)
    ) {
        // 星期选择条：显示"一 二 三 …"和日期，今天标"今"
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            DayChars.forEachIndexed { i, ch ->
                val d = i + 1
                val selected = d == day
                val isToday = weekDates[i] == today
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            else Color.Transparent
                        )
                        .clickable { onSelectDay(d) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        ch, fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        if (isToday) "今" else "${weekDates[i].monthValue}/${weekDates[i].dayOfMonth}",
                        fontSize = 9.sp,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (dayItems.isEmpty()) {
            Text(
                "这一天没有课，点空白格可以随手加一门",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            // 左侧节次时间轴
            Column(Modifier.width(AxisWidth)) {
                repeat(PeriodTimes.PERIOD_COUNT) { i ->
                    val p = i + 1
                    val isNow = p == nowPeriod
                    Column(
                        Modifier.height(CellHeight).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            if (isNow) "▶$p" else "$p",
                            fontSize = 12.sp,
                            fontWeight = if (isNow) FontWeight.Bold else FontWeight.Medium,
                            color = if (isNow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            PeriodTimes.startTime(p).toString(), fontSize = 8.sp, lineHeight = 10.sp,
                            color = if (isNow) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            PeriodTimes.endTime(p).toString(), fontSize = 8.sp, lineHeight = 10.sp,
                            color = if (isNow) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                }
            }

            // 右侧：该天的时间线
            Box(Modifier.weight(1f).height(CellHeight * PeriodTimes.PERIOD_COUNT)) {
                Column {
                    repeat(PeriodTimes.PERIOD_COUNT) { i ->
                        val p = i + 1
                        val isNow = p == nowPeriod
                        Box(
                            Modifier.height(CellHeight).fillMaxWidth()
                                .padding(2.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (isNow) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)
                                )
                                .clickable { onNewCourse(day, p) }
                        )
                    }
                }
                dayItems.forEach { item ->
                    DayCourseCard(
                        item = item,
                        onClick = { onOpenCourse(item.course.id) },
                        onLongClick = { onLongPress(item) }
                    )
                }
            }
        }
    }
}

/** 日视图里的大号课程卡：课程名 + 时间 + 教室/老师 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DayCourseCard(
    item: PlacedCourse,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val c = item.course
    val dark = currentIsDark()
    val span = (item.endPeriod - item.startPeriod + 1).coerceAtLeast(1)
    // 只有一节课时高度有限，只显示课程名 + 时间，避免文字被裁掉
    val compact = span <= 1
    val courseColor = Color(c.colorArgb)
    val bg = when {
        item.cancelled -> if (dark) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFE6EAE6)
        dark -> courseColor.copy(alpha = 0.22f)
        else -> courseColor
    }
    val fg = when {
        item.cancelled -> (if (dark) MaterialTheme.colorScheme.onSurface else CourseTextDark).copy(alpha = 0.5f)
        dark -> MaterialTheme.colorScheme.onSurface
        else -> contrastOn(courseColor)
    }
    Column(
        Modifier
            .offset(y = CellHeight * (item.startPeriod - 1))
            .height(CellHeight * span - 4.dp)
            .fillMaxWidth()
            .padding(2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = if (compact) 5.dp else 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                c.name,
                fontSize = if (compact) 14.sp else 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, false)
            )
            when {
                item.cancelled -> BadgeText("已停课", Color(0xFF8A9690))
                item.moved -> BadgeText("调", Color(0xFFE6854C))
            }
        }
        Text(
            PeriodTimes.rangeLabel(item.startPeriod, item.endPeriod) + " · " +
                if (item.startPeriod == item.endPeriod) "第${item.startPeriod}节"
                else "第${item.startPeriod}-${item.endPeriod}节",
            fontSize = if (compact) 11.sp else 12.sp,
            color = fg.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!compact) {
            val sub = buildList {
                if (item.location.isNotBlank()) add("@${item.location}")
                if (c.teacher.isNotBlank()) add(c.teacher)
            }.joinToString("  ")
            if (sub.isNotBlank()) {
                Text(
                    sub, fontSize = 11.sp, color = fg.copy(alpha = 0.75f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (c.remark.isNotBlank()) {
                Text(
                    c.remark, fontSize = 10.sp, color = fg.copy(alpha = 0.65f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BadgeText(text: String, color: Color) {
    Text(
        text, fontSize = 9.sp, color = Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color)
            .padding(horizontal = 4.dp, vertical = 1.dp)
    )
}

/** 本周课卡：正常配色；停课=灰卡带"已停课"；调课=带"调"角标 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CourseCard(
    item: PlacedCourse,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val c = item.course
    val dark = currentIsDark()
    val span = (item.endPeriod - item.startPeriod + 1).coerceAtLeast(1)
    val courseColor = Color(c.colorArgb)
    val bg = when {
        item.cancelled -> if (dark) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFE6EAE6)
        dark -> courseColor.copy(alpha = 0.20f)
        else -> courseColor
    }
    val fg = when {
        item.cancelled -> (if (dark) MaterialTheme.colorScheme.onSurface else CourseTextDark).copy(alpha = 0.45f)
        dark -> MaterialTheme.colorScheme.onSurface
        else -> contrastOn(courseColor)
    }
    Column(
        Modifier
            .offset(y = CellHeight * (item.startPeriod - 1))
            .height(CellHeight * span - 2.dp)
            .fillMaxWidth()
            .padding(1.5.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                c.name, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold,
                color = fg, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false)
            )
            // 调课角标
            if (item.moved) {
                Text(
                    "调", fontSize = 9.sp, color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0xFFE6854C))
                        .padding(horizontal = 3.dp, vertical = 1.dp)
                )
            }
        }
        if (item.cancelled) {
            Text("已停课", fontSize = 10.sp, lineHeight = 12.sp, color = fg.copy(alpha = 0.9f))
        } else if (item.location.isNotBlank()) {
            Text(
                "@${item.location}", fontSize = 10.sp, lineHeight = 12.sp,
                color = fg.copy(alpha = 0.8f), maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 非本周课程：淡灰、不可长按（仅提示"这周没有它"） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DimCourseCard(c: CourseEntity, onClick: () -> Unit) {
    val span = (c.endPeriod - c.startPeriod + 1).coerceAtLeast(1)
    val dark = currentIsDark()
    Column(
        Modifier
            .offset(y = CellHeight * (c.startPeriod - 1))
            .height(CellHeight * span - 2.dp)
            .fillMaxWidth()
            .padding(1.5.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (dark) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f) else Color(0xFFE6EAE6))
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(3.dp)
    ) {
        Text(
            c.name, fontSize = 11.sp, lineHeight = 13.sp,
            color = (if (dark) MaterialTheme.colorScheme.onSurface else CourseTextDark).copy(alpha = 0.45f),
            maxLines = 4, overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 复制课程弹窗：星期可多选（一次复制到周一/周三/周五），节次与教室可改。
 * 确认后生成全新的课程记录，原课程不受影响（含它的周次、单双周、提醒设置）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CopyCourseDialog(
    courseName: String,
    initialStart: Int,
    initialEnd: Int,
    initialLocation: String,
    onDismiss: () -> Unit,
    onConfirm: (days: List<Int>, start: Int, end: Int, location: String) -> Unit
) {
    // 默认不勾任何一天（勾上原来的那天会复制出一张重复的课），由用户自己选目标星期
    var days by remember { mutableStateOf(emptySet<Int>()) }
    var start by remember { mutableIntStateOf(initialStart) }
    var end by remember { mutableIntStateOf(initialEnd) }
    var location by remember { mutableStateOf(initialLocation) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("复制课程") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("把「$courseName」复制到（可多选星期）：", fontSize = 13.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayChars.forEachIndexed { i, ch ->
                        val d = i + 1
                        FilterChip(
                            selected = d in days,
                            onClick = {
                                days = if (d in days) days - d else days + d
                                error = null
                            },
                            label = { Text(ch) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("开始节次", fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (start > 1) start-- }) {
                                Icon(Icons.Default.Remove, "减一节")
                            }
                            Text("第${start}节", fontSize = 13.sp)
                            IconButton(onClick = {
                                if (start < PeriodTimes.PERIOD_COUNT) start++
                                if (end < start) end = start
                            }) { Icon(Icons.Default.Add, "加一节") }
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text("结束节次", fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (end > start) end-- }) {
                                Icon(Icons.Default.Remove, "减一节")
                            }
                            Text("第${end}节", fontSize = 13.sp)
                            IconButton(onClick = {
                                if (end < PeriodTimes.PERIOD_COUNT) end++
                            }) { Icon(Icons.Default.Add, "加一节") }
                        }
                    }
                }
                Text(
                    "节次时间：${PeriodTimes.startTime(start)}-${PeriodTimes.endTime(end)}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("教室") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                Text(
                    if (days.isEmpty()) "先选要复制到哪几天"
                    else "会生成 ${days.size} 条新课程；周次、单双周、提醒设置沿用原课程。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (days.isEmpty()) error = "请至少选一个星期" else onConfirm(days.sorted(), start, end, location)
            }) { Text("复制") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
