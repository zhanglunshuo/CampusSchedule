package com.campus.schedule

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.campus.schedule.reminder.NotificationHelper
import com.campus.schedule.ui.AppIcons
import com.campus.schedule.ui.ScheduleViewModel
import com.campus.schedule.ui.screens.*
import com.campus.schedule.ui.theme.CampusTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val vm: ScheduleViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()

            // Android 13+ 首次启动统一申请通知权限
            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { /* 拒绝也不阻塞使用，设置页可再次申请 */ }
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            // 提醒音变了就重建通知渠道（渠道声音创建后不可改，只能换 id 重建）
            LaunchedEffect(settings.reminderSoundId) {
                NotificationHelper.ensureChannel(
                    this@MainActivity, settings.reminderSoundId, settings.reminderSoundLabel
                )
            }

            // 启动时按持久化选择校准桌面图标别名（重装/更新后别名状态可能被系统重置）
            LaunchedEffect(settings.appIcon) {
                AppIcons.apply(this@MainActivity, settings.appIcon)
            }

            CampusTheme(darkMode = settings.darkMode) {
                val nav = rememberNavController()
                val backStackEntry by nav.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route

                // 底部导航只在四个主页面显示；编辑 / 校对 / 作息等子页面不显示
                val mainRoutes = setOf("schedule", "search", "ocr", "settings")

                Scaffold(
                    bottomBar = {
                        if (currentRoute in mainRoutes) {
                            AppBottomBar(nav, currentRoute)
                        }
                    }
                ) { innerPadding ->
                    NavHost(
                        navController = nav,
                        startDestination = "schedule",
                        modifier = androidx.compose.ui.Modifier.padding(innerPadding)
                    ) {
                        composable("schedule") { ScheduleScreen(vm, nav) }
                        composable("search") { SearchScreen(vm, nav, showBack = false) }
                        composable("ocr") { OcrImportScreen(vm, nav, showBack = false) }
                        // 教务系统在线导入（陇东学院）：WebView 登录 → 自动提取课表 → 校对页
                        composable("jwxt") { JwxtImportScreen(vm, nav) }
                        composable("review") { OcrReviewScreen(vm, nav) }
                        composable("settings") {
                            SettingsScreen(
                                vm,
                                onOpenPeriods = { nav.navigate("periods") },
                                onBack = { nav.popBackStack() },
                                showBack = false
                            )
                        }
                        // 作息时间设置：每节开始/结束时间、节数（8~14）
                        composable("periods") { PeriodSettingsScreen(vm, onBack = { nav.popBackStack() }) }
                        // 编辑页：courseId>0 编辑库中课程；draftIndex>=0 编辑草稿；-2 新增草稿；否则新增课程
                        // day/period：从课表空白格点进来时预填的星期和节次（0 表示不预填）
                        composable(
                            "edit?courseId={courseId}&draftIndex={draftIndex}&day={day}&period={period}",
                            arguments = listOf(
                                navArgument("courseId") { type = NavType.LongType; defaultValue = 0L },
                                navArgument("draftIndex") { type = NavType.IntType; defaultValue = -1 },
                                navArgument("day") { type = NavType.IntType; defaultValue = 0 },
                                navArgument("period") { type = NavType.IntType; defaultValue = 0 }
                            )
                        ) { entry ->
                            CourseEditScreen(
                                vm, nav,
                                courseId = entry.arguments?.getLong("courseId") ?: 0L,
                                draftIndex = entry.arguments?.getInt("draftIndex") ?: -1,
                                prefillDay = entry.arguments?.getInt("day") ?: 0,
                                prefillPeriod = entry.arguments?.getInt("period") ?: 0
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 底部四栏导航（离线版，不做联网消息）：
 * 课表 / 调课 / 导入 / 我的，分别对应现有主页面。
 */
@Composable
private fun AppBottomBar(nav: NavController, currentRoute: String?) {
    val items = listOf(
        BottomTab("schedule", "课表", Icons.Default.CalendarMonth),
        BottomTab("search", "调课", Icons.Default.Search),
        BottomTab("ocr", "导入", Icons.Default.ImageSearch),
        BottomTab("settings", "我的", Icons.Default.Person)
    )
    NavigationBar {
        items.forEach { tab ->
            NavigationBarItem(
                selected = currentRoute == tab.route,
                onClick = {
                    nav.navigate(tab.route) {
                        // 底部导航标准行为：回栈到课表根页，保存状态、互不重复压栈
                        popUpTo("schedule") { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                icon = { Icon(tab.icon, tab.label) },
                label = { Text(tab.label) }
            )
        }
    }
}

private data class BottomTab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
