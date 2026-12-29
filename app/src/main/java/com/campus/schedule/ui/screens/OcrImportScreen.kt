package com.campus.schedule.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.campus.schedule.ocr.ScheduleJsonImporter
import com.campus.schedule.ocr.ScheduleOcrParser
import com.campus.schedule.ocr.ScheduleRecognitionPrompt
import com.campus.schedule.ui.ScheduleViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 图片识别导入页，两条路线：
 * A. 离线 OCR：选图 → ML Kit 识别 → 网格化解析成草稿 → 进入校对页；
 * B. 大模型识别（可选）：复制提示词发给视觉模型 → 保存返回的 JSON → 导入 JSON 成草稿。
 * 识别失败 / 解析不出课程 → 弹窗引导手动录入。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OcrImportScreen(vm: ScheduleViewModel, nav: NavController, showBack: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var loading by remember { mutableStateOf(false) }
    var loadingText by remember { mutableStateOf("正在识别…") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var copiedHint by remember { mutableStateOf(false) }

    // 系统照片选择器（无需存储权限）
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loading = true
            loadingText = "正在识别截图中的课表…"
            try {
                val result = ScheduleOcrParser.recognize(context, uri, settings.totalWeeks)
                if (result.courses.isEmpty()) {
                    errorMsg = "未能从图片中解析出课程信息，请手动录入，或改用下方“大模型识别”"
                } else {
                    vm.setDrafts(result.courses, result.warnings)
                    nav.navigate("review")
                }
            } catch (e: Exception) {
                errorMsg = "识别失败（${e.message ?: "未知错误"}），请手动录入"
            } finally {
                loading = false
            }
        }
    }

    // 导入大模型识别结果 JSON（文件选择器，无需存储权限）
    val jsonPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loading = true
            loadingText = "正在导入识别 JSON…"
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                } ?: error("无法读取文件")
                val result = ScheduleJsonImporter.parse(text)
                if (result.courses.isEmpty()) {
                    errorMsg = result.warnings.joinToString("；").ifBlank { "JSON 里没有解析出课程" }
                } else {
                    vm.setDrafts(result.courses, result.warnings)
                    nav.navigate("review")
                }
            } catch (e: Exception) {
                errorMsg = "导入失败（${e.message ?: "JSON 格式不正确"}）"
            } finally {
                loading = false
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("识别导入") },
            navigationIcon = {
                if (showBack) {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                }
            }
        )
    }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ---- 路线 手动：只补录一节课 ----
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("手动添加一节课", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "只有个别课程要补录时，不用识别截图，直接填课程名、星期、节次和教室即可。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { nav.navigate("edit") },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("添加一节课")
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(20.dp))

            // ---- 路线 0：教务系统自动导入（陇东学院，需联网） ----
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("教务系统一键导入（推荐）", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "登录陇东学院教务系统，打开“个人课表”后自动提取全部课程生成草稿。" +
                            "账号密码只输在学校页面里，本 App 不读取、不保存。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { nav.navigate("jwxt") }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.School, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("去教务系统导入")
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(20.dp))

            Icon(Icons.Default.ImageSearch, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text("识别课表截图", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "按“星期列 × 节次块行”切分表格，格内自动拆出课程名、学分、老师、周次（支持 4-7,9-16 多段）、" +
                    "节次、教室、分班和校区；同一格多门课会拆成多条。\n识别结果会先进入校对页，确认无误后才保存。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            if (loading) {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text(loadingText)
            } else {
                Button(onClick = {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("选择课表截图（离线识别）") }
            }

            Spacer(Modifier.height(28.dp))
            HorizontalDivider()
            Spacer(Modifier.height(20.dp))

            // ---- 路线 B：大模型识别 ----
            Text("大模型识别（更准，可选）", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "1. 点“复制识别提示词”，把它和课表截图一起发给豆包等视觉大模型\n" +
                    "2. 把模型返回的 JSON 保存为 .json 文件\n" +
                    "3. 点“导入识别 JSON”，校对后保存",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clipText = ScheduleRecognitionPrompt.SYSTEM_PROMPT + "\n\n" + ScheduleRecognitionPrompt.USER_INSTRUCTION
                        cm.setPrimaryClip(ClipData.newPlainText("课表识别提示词", clipText))
                        copiedHint = true
                    },
                    enabled = !loading,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("复制提示词")
                }
                OutlinedButton(
                    onClick = { jsonPicker.launch(arrayOf("application/json", "text/*")) },
                    enabled = !loading,
                    modifier = Modifier.weight(1f)
                ) { Text("导入识别 JSON") }
            }
            if (copiedHint) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "已复制，直接粘贴给大模型并附上课表截图即可",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }

    // 识别失败 → 引导手动录入
    errorMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { errorMsg = null },
            title = { Text("识别未成功") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { errorMsg = null; nav.navigate("edit") }) { Text("手动录入") }
            },
            dismissButton = { TextButton(onClick = { errorMsg = null }) { Text("取消") } }
        )
    }
}