package com.campus.schedule.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.data.CourseOverride
import com.campus.schedule.ui.ScheduleViewModel
import kotlinx.coroutines.launch

private val DayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/**
 * 调课：按课程名 / 老师 / 教室模糊匹配；
 * 点课程直接打开调课弹窗，改到目标周次（可一段范围）/ 星期 / 节次；
 * 右侧 ⋮ 可编辑、本周停课、撤销本周调整、删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(vm: ScheduleViewModel, nav: NavController, showBack: Boolean = true) {
    val courses by vm.courses.collectAsStateWithLifecycle()
    val overrides by vm.overrides.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val currentWeek = vm.currentWeek.value

    // 课程操作弹窗状态
    var actionCourse by remember { mutableStateOf<CourseEntity?>(null) }
    var cancelCourse by remember { mutableStateOf<CourseEntity?>(null) }
    var moveCourse by remember { mutableStateOf<CourseEntity?>(null) }

    val filtered = remember(query, courses) {
        if (query.isBlank()) courses
        else courses.filter {
            it.name.contains(query, true) || it.teacher.contains(query, true) || it.location.contains(query, true) ||
                it.campus.contains(query, true) || it.groupName.contains(query, true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("调课") },
                navigationIcon = {
                    if (showBack) {
                        IconButton(onClick = { nav.popBackStack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 12.dp)) {
            OutlinedTextField(
                query, { query = it },
                placeholder = { Text("课程名 / 老师 / 教室") },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                singleLine = true,
                trailingIcon = if (query.isBlank()) null else {
                    { TextButton(onClick = { query = "" }) { Text("清空") } }
                }
            )
            Text(
                "搜到课程后点一下，即可调到目标周次 / 星期 / 节次；⋮ 可停课、编辑或删除。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (courses.isEmpty()) "课表还是空的" else "没有匹配的课程",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(filtered, key = { it.id }) { c ->
                        Card(
                            onClick = { moveCourse = c },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                    Text(c.name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节 · ${c.location} · ${c.teacher} · ${c.weeksLabel()}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { actionCourse = c }) {
                                    Icon(Icons.Default.MoreVert, "更多操作")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- 课程操作弹窗：编辑 / 停课 / 调课 / 撤销 / 删除 ----
    actionCourse?.let { c ->
        val cur = overrides.firstOrNull { it.courseId == c.id && it.week == currentWeek }
        val cancelled = cur?.type == CourseOverride.TYPE_CANCEL
        val moved = cur?.type == CourseOverride.TYPE_MOVE
        AlertDialog(
            onDismissRequest = { actionCourse = null },
            title = { Text(c.name) },
            text = {
                Column {
                    Text(
                        "${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节 · ${c.location} · ${c.teacher}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (cancelled) Text("第${currentWeek}周已停课", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    if (moved) Text("第${currentWeek}周已调课", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { actionCourse = null; nav.navigate("edit?courseId=${c.id}") }) {
                        Text("编辑课程")
                    }
                    if (cancelled) {
                        TextButton(onClick = {
                            actionCourse = null
                            vm.clearOverride(c, currentWeek)
                        }) { Text("撤销本周停课") }
                    } else {
                        TextButton(onClick = { actionCourse = null; cancelCourse = c }) { Text("本周停课") }
                        TextButton(onClick = { actionCourse = null; moveCourse = c }) { Text("调课") }
                    }
                    if (moved) {
                        TextButton(onClick = {
                            actionCourse = null
                            vm.clearOverride(c, currentWeek)
                        }) { Text("撤销本周调整") }
                    }
                    TextButton(onClick = {
                        actionCourse = null
                        vm.deleteCourse(c)
                        scope.launch {
                            val r = snackbar.showSnackbar(
                                message = "已删除「${c.name}」",
                                actionLabel = "撤销",
                                duration = SnackbarDuration.Short
                            )
                            if (r == SnackbarResult.ActionPerformed) vm.restoreCourses(listOf(c))
                        }
                    }) { Text("删除这门课", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { actionCourse = null }) { Text("关闭") } }
        )
    }

    // ---- 停课确认 ----
    cancelCourse?.let { c ->
        AlertDialog(
            onDismissRequest = { cancelCourse = null },
            title = { Text("第${currentWeek}周停课") },
            text = {
                Text(
                    "「${c.name}」在第${currentWeek}周（${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节）停课。\n\n" +
                        "本周不会再弹提醒；其他周不受影响。之后想恢复，在调课页打开这门课点「撤销本周停课」即可。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    cancelCourse = null
                    vm.cancelWeek(c, currentWeek)
                }) { Text("确认停课") }
            },
            dismissButton = { TextButton(onClick = { cancelCourse = null }) { Text("取消") } }
        )
    }

    // ---- 调课（范围三选一 / 星期多选 / 节次 / 教室） ----
    moveCourse?.let { c ->
        key(c.id) {
            QuickMoveDialog(
                courseName = c.name,
                originalLabel = "${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节 · ${c.location} · ${c.weeksLabel()}",
                totalWeeks = settings.totalWeeks,
                initialWeek = currentWeek,
                initialDay = c.dayOfWeek,
                initialStart = c.startPeriod,
                initialEnd = c.endPeriod,
                initialLocation = c.location,
                initialScope = com.campus.schedule.ui.MoveScope.THIS_WEEK,
                onDismiss = { moveCourse = null },
                onConfirm = { scope, weeks, days, s, e, loc ->
                    val target = moveCourse
                    moveCourse = null
                    if (target != null) vm.applyMove(target, scope, weeks, days, s, e, loc)
                }
            )
        }
    }
}
