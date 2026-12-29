package com.campus.schedule.reminder

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 提醒运行日志（本地私有文件，不需要存储权限）。
 *
 * 用途：排查"上课提醒为什么没响"。把闹钟调度、触发、通知发送、调停课变更、
 * 周期自检等关键动作追加记到 files/reminder_log.txt，保留最近 [MAX_LINES] 行。
 * 出问题时可以把这个文件导出查看，判断是没排上闹钟、闹钟没触发，还是通知被系统拦了。
 */
object ReminderLogger {

    private const val FILE_NAME = "reminder_log.txt"
    private const val MAX_LINES = 500
    private val timeFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    @Synchronized
    fun log(context: Context, tag: String, message: String) {
        runCatching {
            val f = File(context.filesDir, FILE_NAME)
            val ts = LocalDateTime.now().format(timeFormat)
            val line = "[$ts][$tag] $message"

            val existing = if (f.exists()) f.readLines() else emptyList()
            val kept = if (existing.size >= MAX_LINES) existing.takeLast(MAX_LINES - 1) else existing
            f.writeText((kept + line).joinToString("\n") + "\n")
        }
    }

    /** 导出当前日志文本（设置页"查看提醒日志"用）；读不到返回空串 */
    fun readAll(context: Context): String = runCatching {
        File(context.filesDir, FILE_NAME).readText()
    }.getOrDefault("")

    /** 清空日志 */
    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }
}
