package com.campus.schedule.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.ui.ScheduleViewModel

private val DayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/**
 * OCR 校对页：对识别草稿逐条修改/删除，也可补加课程；
 * 顶部展示识别提示（遮挡格、跳过记录等）；点"全部保存"才真正写入数据库。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OcrReviewScreen(vm: ScheduleViewModel, nav: NavController) {
    val drafts by vm.drafts.collectAsStateWithLifecycle()
    val warnings by vm.ocrWarnings.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("校对识别结果（${drafts.size}门）") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { nav.navigate("edit?draftIndex=-2") },
                        modifier = Modifier.weight(1f)
                    ) { Text("补加一门") }
                    Button(
                        onClick = {
                            vm.saveDrafts()
                            nav.popBackStack("schedule", inclusive = false)
                        },
                        enabled = drafts.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) { Text("全部保存") }
                }
            }
        }
    ) { padding ->
        if (drafts.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("草稿为空，可补加课程或直接返回")
            }
        } else {
            LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (warnings.isNotEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                warnings.forEach { w ->
                                    Text(
                                        "· $w",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }
                }
                itemsIndexed(drafts) { index, c ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            // 颜色标签圆点
                            Box(Modifier.size(14.dp).clip(CircleShape).background(Color(c.colorArgb)))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(c.name, style = MaterialTheme.typography.titleSmall)
                                    c.credit?.let { cr ->
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "${formatCredit(cr)} 学分",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    "${DayNames[c.dayOfWeek - 1]} 第${c.startPeriod}-${c.endPeriod}节 " +
                                        "(${PeriodTimes.rangeLabel(c.startPeriod, c.endPeriod)}) · " +
                                        c.weeksLabel(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                val where = buildList {
                                    if (c.location.isNotBlank()) add(c.location)
                                    if (c.campus.isNotBlank()) add(c.campus)
                                }.joinToString(" · ")
                                if (where.isNotEmpty()) {
                                    Text(
                                        where, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (c.groupName.isNotBlank()) {
                                    Text(
                                        "分班：${c.groupName}", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (c.remark.isNotBlank()) {
                                    Text(
                                        c.remark, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(onClick = { nav.navigate("edit?draftIndex=$index") }) {
                                Icon(Icons.Default.Edit, "修改", tint = MaterialTheme.colorScheme.primary)
                            }
                            IconButton(onClick = { vm.removeDraft(index) }) {
                                Icon(Icons.Default.Delete, "删除", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 学分显示：5.0 → "5"，0.5 → "0.5" */
internal fun formatCredit(v: Double): String =
    if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()