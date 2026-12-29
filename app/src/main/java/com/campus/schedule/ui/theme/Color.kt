package com.campus.schedule.ui.theme

import androidx.compose.ui.graphics.Color

// ---- 校园风配色（绿 + 奶油色吉祥物主题） ----
val CampusGreen = Color(0xFF4C9A82)      // 主色：柔和绿
val CampusGreenDark = Color(0xFF7FC5AE)  // 深色模式主色
val CampusBlue = Color(0xFF7FA8C9)       // 次色：雾蓝
val CampusBgLight = Color(0xFFF6F9F6)    // 浅色背景：米白偏绿
val CampusBgDark = Color(0xFF121714)     // 深色背景
val CampusSurfaceDark = Color(0xFF1C2420)
val CourseTextDark = Color(0xFF2F3B33)   // 浅底色卡片上的深色文字

/**
 * 课程颜色标签候选：参考主流课表 App 的饱和色块（蓝 / 粉 / 紫 / 青 / 橙 / 黄 / 绿 / 松石绿），
 * 浅色模式下纯色铺底，文字按底色亮度自动配白字或深字。
 */
object CoursePalette {
    val colors = listOf(
        0xFF5B8DEF.toInt(), // 蓝
        0xFFF06FAE.toInt(), // 粉
        0xFF9B7ED9.toInt(), // 紫
        0xFF45B7C7.toInt(), // 青
        0xFFF2904C.toInt(), // 橙
        0xFFF5B82E.toInt(), // 黄
        0xFF66BB6A.toInt(), // 绿
        0xFF3FA994.toInt()  // 松石绿（呼应主色）
    )
}

/**
 * 根据底色亮度返回适配的文字颜色：
 * 深 / 饱和底色用白字，浅底色用深字（沿用旧粉彩数据时也能保证对比度）。
 */
fun contrastOn(bg: Color): Color {
    val luminance = 0.299f * bg.red + 0.587f * bg.green + 0.114f * bg.blue
    return if (luminance < 0.62f) Color.White else CourseTextDark
}
