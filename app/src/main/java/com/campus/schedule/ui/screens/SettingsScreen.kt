package com.campus.schedule.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.data.TimetableSheet
import com.campus.schedule.reminder.NotificationHelper
import com.campus.schedule.reminder.ReminderLogger
import com.campus.schedule.reminder.ReminderSound
import com.campus.schedule.ui.AppIcons
import com.campus.schedule.ui.ScheduleViewModel
import com.campus.schedule.widget.TodayScheduleWidgetReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 设置页：开学日期、学期周数、作息入口、默认提醒时长、深色模式、通知权限、
 * 桌面小组件、调课停课记录、JSON 备份、清空课表。
 *
 * @param onOpenPeriods 点"编辑作息时间"时跳转到作息设置页
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: ScheduleViewModel, onOpenPeriods: () -> Unit = {}, onBack: () -> Unit = {}, showBack: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val courses by vm.courses.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showDatePicker by remember { mutableStateOf(false) }
    var showSoundPicker by remember { mutableStateOf(false) }
    var showMinutesDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    // 批量提醒开关：节次（null=全部）、周次（null=全部）
    var batchPeriod by remember { mutableStateOf<Int?>(null) }
    var batchWeek by remember { mutableStateOf<Int?>(null) }
    // 课表（学期）管理：新建 / 重命名 / 删除
    var showCreateSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<TimetableSheet?>(null) }
    var deleteTarget by remember { mutableStateOf<TimetableSheet?>(null) }

    // 离开设置页时停掉试听
    DisposableEffect(Unit) { onDispose { ReminderSound.stopPreview() } }

    // ---- 提醒音：从本地导入音频 ----
    val soundImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importReminderSound(uri) }

    // 收集一次性消息（导入结果等）
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    // ---- 通知权限（Android 13+）----
    var notifGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifGranted = it
    }

    // ---- 导出 JSON：SAF 创建文档，无需存储权限 ----
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(vm.exportJson().toByteArray(Charsets.UTF_8))
                    }
                }
                snackbar.showSnackbar("导出成功")
            } catch (e: Exception) { snackbar.showSnackbar("导出失败：${e.message}") }
        }
    }

    // ---- 导入 JSON ----
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                } ?: error("无法读取文件")
                vm.importJson(text)
            } catch (e: Exception) { snackbar.showSnackbar("导入失败：${e.message}") }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("我的") },
                navigationIcon = {
                    if (showBack) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // 开学日期（决定"第N周"对应的真实日期，提醒依赖它）
            Text("学期", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                Text("开学第一周周一：${settings.semesterStart}")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("学期总周数", Modifier.weight(1f))
                var weeksText by remember(settings.totalWeeks) { mutableStateOf(settings.totalWeeks.toString()) }
                OutlinedTextField(
                    value = weeksText,
                    onValueChange = { v ->
                        weeksText = v.filter(Char::isDigit).take(2)
                        v.filter(Char::isDigit).toIntOrNull()?.let { w -> vm.setTotalWeeks(w) }
                    },
                    label = { Text("周数") },
                    singleLine = true,
                    modifier = Modifier.width(130.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                    )
                )
            }

            HorizontalDivider()

            // 多课表（多学期）：一个学期一张表，课程互不干扰，随时切换
            Text("课表 / 学期", style = MaterialTheme.typography.titleMedium)
            settings.sheets.forEach { sheet ->
                val active = sheet.id == settings.activeSheetId
                Row(
                    Modifier.fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { vm.switchSheet(sheet.id) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = active, onClick = { vm.switchSheet(sheet.id) })
                    Column(Modifier.weight(1f)) {
                        Text(
                            sheet.name + if (active) "（当前）" else "",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "开学 ${sheet.semesterStart} · 共 ${sheet.totalWeeks} 周",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { renameTarget = sheet }) {
                        Icon(Icons.Default.Edit, "重命名", Modifier.size(18.dp))
                    }
                    IconButton(
                        enabled = settings.sheets.size > 1,
                        onClick = { deleteTarget = sheet }
                    ) {
                        Icon(
                            Icons.Default.Delete, "删除课表", Modifier.size(18.dp),
                            tint = if (settings.sheets.size > 1) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { showCreateSheet = true }, modifier = Modifier.weight(1f)) {
                    Text("新建课表")
                }
                OutlinedButton(
                    onClick = { settings.activeSheet?.let { renameTarget = it } },
                    modifier = Modifier.weight(1f)
                ) { Text("重命名当前") }
            }
            Text(
                "不同课表的课程完全分开，只有当前课表会排上课提醒；" +
                    "上面的「开学第一周周一」「学期总周数」改的是当前这张表。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()
            Text("作息时间", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onOpenPeriods, modifier = Modifier.fillMaxWidth()) {
                Text("编辑作息时间（当前 ${settings.periodCount} 节）")
            }
            Text(
                "可自定义 8~14 节课，每节独立的开始/结束时间；" +
                    "课表网格、选课表单、上课提醒、桌面小组件都会跟着变。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            // 默认提醒提前时长（新建课程时的默认值，可自定义分钟数）
            Text("提醒", style = MaterialTheme.typography.titleMedium)
            Text("默认提前提醒时长", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { showMinutesDialog = true }, modifier = Modifier.fillMaxWidth()) {
                Text("当前：提前 ${settings.defaultReminderMinutes} 分钟")
            }

            Text("提醒音", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { showSoundPicker = true }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "当前：${settings.reminderSoundLabel}",
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { ReminderSound.preview(context, settings.reminderSoundId) },
                    modifier = Modifier.weight(1f)
                ) { Text("试听") }
                OutlinedButton(
                    onClick = { soundImportLauncher.launch(arrayOf("audio/*")) },
                    modifier = Modifier.weight(1f)
                ) { Text("导入本地音频") }
            }
            Text(
                "导入的音频会复制到手机「铃声／CampusSchedule」目录，也会出现在系统通知音列表里。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // ---- 锁屏通知：开=锁屏直接显示课程内容；关=锁屏隐藏内容（保护隐私） ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("锁屏通知", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "开启后，锁屏上直接显示课程名、教室和上课时间；关闭则隐藏具体内容。" +
                            "若锁屏完全不显示通知，请到系统设置里允许本应用「在锁屏上显示通知」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.lockScreenNotification,
                    onCheckedChange = { vm.setLockScreenNotification(it) }
                )
            }

            // ---- 通知渠道自检：声音是系统播的，被静音/勿扰时 App 改不了，只能引导去系统设置 ----
            var channelRefresh by remember { mutableStateOf(0) }
            val channelStatus = remember(settings.reminderSoundId, channelRefresh, notifGranted) {
                NotificationHelper.channelStatus(context, settings.reminderSoundId)
            }
            val statusText = when {
                !channelStatus.notificationsEnabled -> "系统已关闭本应用的通知，提醒不会出现"
                channelStatus.blocked -> "「上课提醒」渠道被系统关掉了，不会有通知和声音"
                !channelStatus.exists -> "提醒渠道还没创建，点下面「测试通知」发一条就会建好"
                !channelStatus.hasSound -> "渠道里没有声音（系统把它设成静音了）"
                channelStatus.paused -> "勿扰模式开着，通知会静音"
                else -> "渠道正常：重要度${channelStatus.importanceText}，已设置提示音"
            }
            val statusColor = if (channelStatus.healthy) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.error
            Text("通知渠道状态：$statusText", style = MaterialTheme.typography.bodySmall, color = statusColor)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = {
                        NotificationHelper.showTestReminder(
                            context, settings.reminderSoundId, settings.reminderSoundLabel,
                            lockScreen = settings.lockScreenNotification
                        )
                        channelRefresh++
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("测试通知") }
                OutlinedButton(
                    onClick = {
                        val channelId = NotificationHelper.channelId(settings.reminderSoundId)
                        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(channelIntent) }.onFailure {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("系统通知设置") }
            }
            Text(
                "听不到提示音时：先点「测试通知」，再用「系统通知设置」把这个渠道的声音和重要度调回来。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // ---- 提醒运行日志：排查"为什么没响" ----
            var showLogDialog by remember { mutableStateOf(false) }
            var logText by remember { mutableStateOf("") }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = {
                        logText = ReminderLogger.readAll(context)
                        showLogDialog = true
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("查看提醒日志") }
            }
            if (showLogDialog) {
                AlertDialog(
                    onDismissRequest = { showLogDialog = false },
                    title = { Text("提醒运行日志") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("最近的调度、触发、通知与自检记录（最新在最上，最多 500 行）：",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Box(Modifier.height(300.dp).verticalScroll(rememberScrollState())) {
                                val display = if (logText.isBlank()) "暂无日志。触发一次提醒后这里会有记录。"
                                else logText.split("\n").reversed().joinToString("\n")
                                Text(display, fontSize = 11.sp)
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { ReminderLogger.clear(context); logText = "" }) {
                            Text("清空日志")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLogDialog = false }) { Text("关闭") }
                    }
                )
            }
            if (!notifGranted) {
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text("授予通知权限") }
            } else {
                Text("通知权限已开启", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall)
            }

            // ---- 提醒保活：防止系统杀后台导致提醒丢失 ----
            Text("提醒保活（防杀后台）", style = MaterialTheme.typography.bodyMedium)
            val powerManager = context.getSystemService(PowerManager::class.java)
            var ignoringBattery by remember {
                mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true)
            }
            // 从系统设置页返回时刷新白名单状态
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        ignoringBattery =
                            powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            if (ignoringBattery) {
                Text(
                    "已加入电池优化白名单，后台提醒不受省电限制",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }.onFailure {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("允许后台运行（忽略电池优化）") }
            }
            // Android 12 的精确闹钟权限可能被用户收回；13+ 安装即授予，无需入口
            if (Build.VERSION.SDK_INT in 31..32) {
                val alarmManager = context.getSystemService(AlarmManager::class.java)
                if (alarmManager?.canScheduleExactAlarms() == false) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("允许精确闹钟（否则提醒可能延迟）") }
                }
            }
            Text(
                "提醒已改用系统级闹钟：划掉最近任务、后台被清理都会按时触发。" +
                    "小米/华为/OPPO/vivo 等机型请在手机管家里允许本应用「自启动」和「后台运行」，" +
                    "并在最近任务中锁定本应用。只有系统设置里的「强行停止」会取消闹钟，重新打开 App 即自动恢复。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 批量开关：先选节次 / 周次范围（留空即“全部”），再开或关
            Text("批量管理提醒", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("节次", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                BatchSelector(
                    options = (1..PeriodTimes.PERIOD_COUNT).toList(),
                    selected = batchPeriod,
                    allLabel = "全部节次",
                    label = { "第${it}节" }
                ) { batchPeriod = it }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("周次", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                BatchSelector(
                    options = (1..settings.totalWeeks).toList(),
                    selected = batchWeek,
                    allLabel = "全部周次",
                    label = { "第${it}周" }
                ) { batchWeek = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { vm.setRemindersFiltered(true, batchPeriod, batchWeek) },
                    modifier = Modifier.weight(1f)
                ) { Text("开启所选提醒") }
                OutlinedButton(
                    onClick = { vm.setRemindersFiltered(false, batchPeriod, batchWeek) },
                    modifier = Modifier.weight(1f)
                ) { Text("关闭所选提醒") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { vm.setRemindersFiltered(true) },
                    modifier = Modifier.weight(1f)
                ) { Text("全部开启提醒") }
                OutlinedButton(
                    onClick = { vm.setRemindersFiltered(false) },
                    modifier = Modifier.weight(1f)
                ) { Text("全部关闭提醒") }
            }
            Text(
                "新建课程默认开启提醒；提醒为系统通知，带提示音。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            // 深色模式
            Text("外观", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("跟随系统", "浅色", "深色").forEachIndexed { i, label ->
                    FilterChip(selected = settings.darkMode == i,
                        onClick = { vm.setDarkMode(i) }, label = { Text(label) })
                }
            }

            // 桌面吉祥物图标：四个角色任选，切换桌面启动别名
            Text("桌面图标", style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AppIcons.labels.forEachIndexed { i, label ->
                    val selected = settings.appIcon == i
                    Column(
                        Modifier.weight(1f).clickable { vm.setAppIcon(i) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .border(
                                    if (selected) 2.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(AppIcons.drawableRes[i]),
                                contentDescription = label,
                                modifier = Modifier.fillMaxSize().padding(6.dp)
                            )
                        }
                        Text(
                            label,
                            fontSize = 11.sp,
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            Text(
                "选择后桌面图标换成对应吉祥物；个别机型可能需要回到桌面稍等片刻或重启桌面后刷新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            // 桌面小组件
            Text("桌面小组件", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(
                onClick = {
                    val mgr = AppWidgetManager.getInstance(context)
                    if (Build.VERSION.SDK_INT >= 26 && mgr.isRequestPinAppWidgetSupported) {
                        mgr.requestPinAppWidget(
                            ComponentName(context, TodayScheduleWidgetReceiver::class.java), null, null
                        )
                    } else {
                        scope.launch {
                            snackbar.showSnackbar("长按桌面空白处 → 小组件 → 找到「校园课表」→ 今日课表")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("把「今日课表」添加到桌面") }
            Text(
                "小组件显示今天还剩哪些课，点一下直接打开课表；课程有变动会自动刷新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            // JSON 备份
            Text("备份", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { exportLauncher.launch("课表备份.json") }, modifier = Modifier.weight(1f)) {
                    Text("导出 JSON")
                }
                OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/*")) },
                    modifier = Modifier.weight(1f)) {
                    Text("导入 JSON")
                }
            }
            Text(
                "导入会以追加方式合并课程，并应用备份中的学期信息。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            // 危险操作：清空整张课表
            Text("数据管理", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(
                onClick = { showClearConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text("清空全部课表（${courses.size} 门）") }
            Text(
                "只删除课程，学期日期、作息、提醒音等设置会保留。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // 清空确认
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空全部课表") },
            text = {
                Text(
                    "将删除全部 ${courses.size} 门课程及其提醒。\n\n" +
                        "清空后底部提示条可以点「撤销」找回，但退出 App 后失效。" +
                        "重要数据请先用上方「导出 JSON」备份一份。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    vm.clearAllCourses()
                    scope.launch {
                        val r = snackbar.showSnackbar(
                            message = "已清空课表",
                            actionLabel = "撤销",
                            duration = SnackbarDuration.Long
                        )
                        if (r == SnackbarResult.ActionPerformed) vm.restoreLastCleared()
                    }
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("取消") } }
        )
    }

    // 提醒音选择列表
    if (showSoundPicker) {
        val systemSounds = remember { ReminderSound.systemList(context) }
        AlertDialog(
            onDismissRequest = {
                ReminderSound.stopPreview()
                showSoundPicker = false
            },
            title = { Text("选择提醒音") },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    item {
                        SoundRow(
                            ReminderSound.system,
                            settings.reminderSoundId == ReminderSound.SYSTEM_ID
                        ) {
                            vm.setReminderSound(ReminderSound.system)
                            ReminderSound.preview(context, ReminderSound.SYSTEM_ID)
                            showSoundPicker = false
                        }
                    }
                    if (settings.reminderSoundId.startsWith(ReminderSound.CUSTOM_PREFIX)) {
                        item { SoundGroupTitle("已导入") }
                        item {
                            SoundRow(
                                ReminderSound(settings.reminderSoundId, settings.reminderSoundLabel),
                                true
                            ) { ReminderSound.preview(context, settings.reminderSoundId) }
                        }
                    }
                    if (systemSounds.isNotEmpty()) {
                        item { SoundGroupTitle("系统铃声") }
                        items(systemSounds) { s ->
                            SoundRow(s, settings.reminderSoundId == s.id) {
                                vm.setReminderSound(s)
                                ReminderSound.preview(context, s.id)
                                showSoundPicker = false
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    ReminderSound.stopPreview()
                    showSoundPicker = false
                }) { Text("关闭") }
            }
        )
    }

    // 自定义提前提醒分钟数（0~180 分钟；0 = 准点提醒，不提前）
    if (showMinutesDialog) {
        var minutesText by remember { mutableStateOf(settings.defaultReminderMinutes.toString()) }
        var minutesError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showMinutesDialog = false },
            title = { Text("提前提醒时长") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = minutesText,
                        onValueChange = { minutesText = it.filter(Char::isDigit).take(3) },
                        label = { Text("分钟数（0~180，0=准点提醒）") },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        )
                    )
                    minutesError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = minutesText.toIntOrNull() ?: 0
                    if (value !in 0..180) {
                        minutesError = "请输入 0~180 之间的整数"
                    } else {
                        vm.setDefaultReminderMinutes(value)
                        showMinutesDialog = false
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showMinutesDialog = false }) { Text("取消") } }
        )
    }

    // 开学日期选择器
    if (showDatePicker) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = settings.semesterStart.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        vm.setSemesterStart(LocalDate.ofEpochDay(it / 86_400_000L))
                    }
                    showDatePicker = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("取消") } }
        ) { DatePicker(state) }
    }

    // 上课时间选择器已移到独立的"作息时间"页

    // ---- 新建课表 ----
    if (showCreateSheet) {
        CreateSheetDialog(
            defaultWeeks = settings.totalWeeks,
            existingNames = settings.sheets.map { it.name },
            onDismiss = { showCreateSheet = false },
            onConfirm = { name, start, weeks ->
                showCreateSheet = false
                vm.createSheet(name, start, weeks)
            }
        )
    }

    // ---- 重命名课表 ----
    renameTarget?.let { sheet ->
        SheetNameDialog(
            title = "重命名课表",
            initial = sheet.name,
            hint = "只改名字，课程和学期设置不受影响。",
            confirmLabel = "保存",
            onDismiss = { renameTarget = null },
            onConfirm = { name ->
                renameTarget = null
                vm.renameSheet(sheet.id, name)
            }
        )
    }

    // ---- 删除课表（连带课程，二次确认）----
    deleteTarget?.let { sheet ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除课表") },
            text = {
                Text(
                    "「${sheet.name}」以及它里面的全部课程、调课停课记录都会被删除，" +
                        "无法撤销。\n\n确认不是当前要用的那张表再删。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    vm.deleteSheet(sheet.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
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

@Composable
private fun SoundGroupTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp)
    )
}

/** 批量选择下拉：选项为具体节次/周次，或“全部”（selected=null） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchSelector(
    options: List<Int>,
    selected: Int?,
    allLabel: String,
    label: (Int) -> String,
    onChange: (Int?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected?.let { label(it) } ?: allLabel,
            onValueChange = {}, readOnly = true,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            // 150dp 才放得下"全部节次/全部周次"，130dp 会被挤成两行
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).width(150.dp),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) }
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(allLabel) }, onClick = { onChange(null); expanded = false })
            options.forEach { opt ->
                DropdownMenuItem(text = { Text(label(opt)) }, onClick = { onChange(opt); expanded = false })
            }
        }
    }
}

@Composable
private fun SoundRow(sound: ReminderSound, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            sound.label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

