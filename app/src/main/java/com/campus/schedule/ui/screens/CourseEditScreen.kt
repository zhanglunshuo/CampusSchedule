package com.campus.schedule.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.ui.ScheduleViewModel
import com.campus.schedule.ui.theme.CoursePalette

private val DayLabels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private val WeekTypeLabels = listOf("全部周", "单周", "双周")

/**
 * 课程表单页，三种模式复用：
 * 1. courseId>0：编辑数据库课程
 * 2. draftIndex>=0：编辑 OCR 草稿；draftIndex==-2：向草稿列表新增一门
 * 3. 都为默认值：手动新增课程（prefillDay/prefillPeriod 可预填星期与节次，来自点课表空白格）
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CourseEditScreen(
    vm: ScheduleViewModel,
    nav: NavController,
    courseId: Long,
    draftIndex: Int,
    prefillDay: Int = 0,
    prefillPeriod: Int = 0
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val isDraftMode = draftIndex != -1

    // 取初始值：库中课程 / 草稿 / 空白
    val source: CourseEntity? = remember {
        when {
            draftIndex >= 0 -> vm.drafts.value.getOrNull(draftIndex)
            courseId > 0 -> vm.courses.value.find { it.id == courseId }
            else -> null
        }
    }

    var name by rememberSaveable { mutableStateOf(source?.name ?: "") }
    var teacher by rememberSaveable { mutableStateOf(source?.teacher ?: "") }
    var location by rememberSaveable { mutableStateOf(source?.location ?: "") }
    /**
     * 星期选择：
     * - 编辑已有课程 / 校对草稿：单选（一个格子一条记录）
     * - 新增课程：可多选，保存时一天生成一条，"周一三五 1-2 节"一次录完
     * 用 "13" 这样的数字串存，rememberSaveable 能直接保存 String。
     */
    val multiDay = !isDraftMode && courseId <= 0
    var daySel by rememberSaveable {
        mutableStateOf(
            (source?.dayOfWeek ?: prefillDay.takeIf { it in 1..7 } ?: 1).toString()
        )
    }
    val selectedDays = remember(daySel) {
        daySel.map { it - '0' }.filter { it in 1..7 }.distinct().sorted()
    }
    var startPeriod by rememberSaveable {
        mutableIntStateOf(source?.startPeriod ?: prefillPeriod.takeIf { it in 1..PeriodTimes.PERIOD_COUNT } ?: 1)
    }
    var endPeriod by rememberSaveable {
        mutableIntStateOf(source?.endPeriod ?: prefillPeriod.takeIf { it in 1..PeriodTimes.PERIOD_COUNT } ?: 2)
    }
    var startWeek by rememberSaveable { mutableStateOf((source?.startWeek ?: 1).toString()) }
    var endWeek by rememberSaveable { mutableStateOf((source?.endWeek ?: settings.totalWeeks).toString()) }
    var weekType by rememberSaveable { mutableIntStateOf(source?.weekType ?: 0) }
    var weekRangesStr by rememberSaveable { mutableStateOf(source?.weekRanges ?: "") }
    var creditStr by rememberSaveable { mutableStateOf(source?.credit?.let { formatCredit(it) } ?: "") }
    var groupName by rememberSaveable { mutableStateOf(source?.groupName ?: "") }
    var campus by rememberSaveable { mutableStateOf(source?.campus ?: "") }
    var remark by rememberSaveable { mutableStateOf(source?.remark ?: "") }
    var color by rememberSaveable { mutableIntStateOf(source?.colorArgb ?: CoursePalette.colors[0]) }
    var reminderOn by rememberSaveable { mutableStateOf(source?.reminderEnabled ?: true) }
    var reminderMinText by rememberSaveable { mutableStateOf((source?.reminderMinutes ?: settings.defaultReminderMinutes).toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    // 保存时检测到时间冲突：先存下待保存课程，等用户点"仍然保存"
    var conflictPending by remember { mutableStateOf<CourseEntity?>(null) }
    var conflictDesc by remember { mutableStateOf("") }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    /** 校验 + 保存；force=true 时跳过冲突检查（用户已确认） */
    fun submit(force: Boolean = false) {
        var sw = startWeek.toIntOrNull() ?: 0
        var ew = endWeek.toIntOrNull() ?: 0
        var normalizedRanges = ""
        val creditVal = if (creditStr.isBlank()) null else creditStr.toDoubleOrNull()
        val parsedRanges = CourseEntity.parseWeekRanges(weekRangesStr)
        val days = selectedDays
        when {
            name.isBlank() -> { error = "请填写课程名"; return }
            days.isEmpty() -> { error = "请至少选一个星期"; return }
            creditStr.isNotBlank() && (creditVal == null || creditVal < 0 || creditVal > 30) -> {
                error = "学分格式不正确"; return
            }
            weekRangesStr.isNotBlank() -> {
                if (parsedRanges.isEmpty() ||
                    parsedRanges.any { it.first < 1 || it.last > settings.totalWeeks }
                ) {
                    error = "多段周次格式不对或超出 1 ~ ${settings.totalWeeks}，示例：4-7,9-16"; return
                }
                sw = parsedRanges.first().first
                ew = parsedRanges.last().last
                normalizedRanges = CourseEntity.formatWeekRanges(parsedRanges)
            }
            sw < 1 || ew < sw || ew > settings.totalWeeks -> {
                error = "周范围不合法（1 ~ ${settings.totalWeeks}，且结束周 ≥ 起始周）"; return
            }
        }

        /** 按某个星期构造一条课程（其余字段共用） */
        fun buildFor(dayOfWeek: Int) = CourseEntity(
            id = if (isDraftMode) 0 else (source?.id ?: 0),
            name = name.trim(), teacher = teacher.trim(), location = location.trim(),
            dayOfWeek = dayOfWeek, startPeriod = startPeriod, endPeriod = endPeriod,
            startWeek = sw, endWeek = ew, weekType = weekType,
            colorArgb = color, reminderEnabled = reminderOn,
            reminderMinutes = reminderMinText.toIntOrNull()?.coerceIn(0, 180) ?: 0,
            weekRanges = normalizedRanges, credit = creditVal,
            groupName = groupName.trim(), campus = campus.trim(), remark = remark.trim(),
            // 编辑已有课程时保留它原来所属的课表；新增时 0 由 ViewModel 填成当前课表
            sheetId = source?.sheetId ?: 0
        )

        if (!force) {
            // 多天录入时逐天查冲突，报第一个撞上的
            for (d in days) {
                val cand = buildFor(d)
                val other = findConflict(cand, vm.courses.value, settings.totalWeeks)
                if (other != null) {
                    conflictPending = cand
                    conflictDesc =
                        "「${other.name}」${DayLabels[other.dayOfWeek - 1]} 第${other.startPeriod}-${other.endPeriod}节"
                    return
                }
            }
        }
        if (isDraftMode) {
            // 草稿模式：写回草稿列表（-2 表示追加）
            vm.updateDraft(if (draftIndex >= 0) draftIndex else vm.drafts.value.size, buildFor(days.first()))
        } else if (courseId > 0) {
            // 编辑已有课程：只改这一条（星期保持单选）
            vm.saveCourse(buildFor(days.first()))
        } else {
            // 新增：选了几天就生成几条
            vm.saveCourses(days.map { buildFor(it) })
        }
        nav.popBackStack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(when { isDraftMode -> "校对课程"; courseId > 0 -> "编辑课程"; else -> "添加课程" })
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                // 表单比较长，顶栏也放一个保存，不用滑到底
                actions = {
                    TextButton(onClick = { submit() }) { Text("保存") }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OutlinedTextField(name, { name = it }, label = { Text("课程名 *") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(teacher, { teacher = it }, label = { Text("授课老师") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(location, { location = it }, label = { Text("上课地点") }, modifier = Modifier.weight(1f))
                OutlinedTextField(
                    creditStr,
                    { creditStr = it.filter { ch -> ch.isDigit() || ch == '.' }.take(4) },
                    label = { Text("学分") }, modifier = Modifier.width(96.dp), singleLine = true
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(groupName, { groupName = it }, label = { Text("分班/合班（可选）") }, modifier = Modifier.weight(1f))
                OutlinedTextField(campus, { campus = it }, label = { Text("校区（可选）") }, modifier = Modifier.width(130.dp))
            }
            OutlinedTextField(remark, { remark = it }, label = { Text("备注（可选）") }, modifier = Modifier.fillMaxWidth())

            // 星期选择（新增时可多选：周一三五 1-2 节，一次生成三条）
            Text(
                if (multiDay) "星期（可多选）" else "星期",
                style = MaterialTheme.typography.labelLarge
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DayLabels.forEachIndexed { i, label ->
                    val d = i + 1
                    val selected = d in selectedDays
                    FilterChip(
                        selected = selected,
                        onClick = {
                            daySel = if (multiDay) {
                                if (selected) (selectedDays - d).joinToString("")
                                else (selectedDays + d).joinToString("")
                            } else {
                                d.toString()
                            }
                            error = null
                        },
                        label = { Text(label) }
                    )
                }
            }
            if (multiDay) {
                Text(
                    if (selectedDays.size > 1)
                        "将一次生成 ${selectedDays.size} 条：${selectedDays.joinToString("、") { DayLabels[it - 1] }}，" +
                            "第${startPeriod}-${endPeriod}节"
                    else
                        "多选星期可以一次录完「周一三五 1-2 节」这样的课",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 节次选择（下拉，显示对应时间）
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PeriodDropdown("开始节次", startPeriod, 1..endPeriod, Modifier.weight(1f)) { startPeriod = it }
                PeriodDropdown("结束节次", endPeriod, startPeriod..PeriodTimes.PERIOD_COUNT, Modifier.weight(1f)) { endPeriod = it }
            }

            // 周范围
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(startWeek, { startWeek = it.filter(Char::isDigit) },
                    label = { Text("起始周") }, modifier = Modifier.weight(1f))
                OutlinedTextField(endWeek, { endWeek = it.filter(Char::isDigit) },
                    label = { Text("结束周") }, modifier = Modifier.weight(1f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                WeekTypeLabels.forEachIndexed { i, label ->
                    FilterChip(selected = weekType == i, onClick = { weekType = i }, label = { Text(label) })
                }
            }
            // 多段周次（识别结果里 [4-7,9-16]周 这种不连续周次）
            OutlinedTextField(
                weekRangesStr,
                { weekRangesStr = it },
                label = { Text("多段周次（可选，如 4-7,9-16）") },
                supportingText = { Text("填写后优先于上方起止周，用于不连续的周次") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            // 颜色标签
            Text("颜色标签", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CoursePalette.colors.forEach { c ->
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(Color(c))
                            .then(if (c == color) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                            .clickable { color = c }
                    )
                }
            }

            // 提醒开关 + 提前时长
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("上课提醒", Modifier.weight(1f))
                Switch(checked = reminderOn, onCheckedChange = { reminderOn = it })
            }
            if (reminderOn) {
                Text("提前提醒（分钟，0~180，0=准点提醒）", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value = reminderMinText,
                    onValueChange = { v -> reminderMinText = v.filter(Char::isDigit).take(3) },
                    label = { Text("分钟数（0~180）") },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                    )
                )
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Button(onClick = { submit() }, modifier = Modifier.fillMaxWidth()) { Text("保存") }

            // 已入库的课程才给删除入口（草稿在核对页删）
            if (!isDraftMode && courseId > 0 && source != null) {
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("删除这门课") }
            }
        }
    }

    // ---- 时间冲突确认 ----
    conflictPending?.let { pending ->
        AlertDialog(
            onDismissRequest = { conflictPending = null },
            title = { Text("时间冲突") },
            text = { Text("和已有课程 $conflictDesc 时间重叠了。仍然要保存吗？") },
            confirmButton = {
                TextButton(onClick = {
                    conflictPending = null
                    submit(force = true)
                }) { Text("仍然保存") }
            },
            dismissButton = { TextButton(onClick = { conflictPending = null }) { Text("返回修改") } }
        )
    }

    // ---- 删除确认 ----
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除课程") },
            text = { Text("确定删除「$name」？删除后不能恢复，删错了需要重新添加。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    source?.let { vm.deleteCourse(it) }
                    nav.popBackStack()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") } }
        )
    }
}

/** 找出与 candidate 时间（星期 + 节次 + 周次）真正重叠的已有课程 */
private fun findConflict(
    candidate: CourseEntity,
    all: List<CourseEntity>,
    totalWeeks: Int
): CourseEntity? = all.firstOrNull { other ->
    other.id != candidate.id &&
        other.dayOfWeek == candidate.dayOfWeek &&
        other.startPeriod <= candidate.endPeriod &&
        candidate.startPeriod <= other.endPeriod &&
        (1..totalWeeks).any { w -> other.activeInWeek(w) && candidate.activeInWeek(w) }
}

/** 节次下拉选择器：显示"第N节 08:00-08:50" */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeriodDropdown(label: String, value: Int, range: IntRange, modifier: Modifier, onChange: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = "第${value}节 ${PeriodTimes.rangeLabel(value)}",
            onValueChange = {}, readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            range.forEach { p ->
                DropdownMenuItem(
                    text = { Text("第${p}节 ${PeriodTimes.rangeLabel(p)}") },
                    onClick = { onChange(p); expanded = false }
                )
            }
        }
    }
}
