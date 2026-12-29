package com.campus.schedule.reminder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.campus.schedule.MainActivity
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.data.PeriodTimes

object NotificationHelper {

    private const val CHANNEL_PREFIX = "course_reminder"

    /**
     * 渠道配置版本号。渠道的「声音 / 重要性 / 震动」一旦创建就不能被 App 改回来
     * （只有用户能在系统设置里改），所以只要渠道参数变了就把版本号 +1，
     * 让系统认为这是一个新渠道，按新参数重新创建。
     * v2：显式指定声音、打开震动、修正部分机型渠道被系统置为静音的问题。
     * v3：新增锁屏通知——渠道允许在锁屏上完整显示通知内容。
     * v4：通知本身显式带声音/震动（不再只依赖渠道），并重建渠道清掉老的静音残留。
     * v5：修掉铃声 URI 漏拼行 ID 导致渠道静默的问题；重建渠道把旧坏 URI 清掉。
     * v6：符号默认音不再误判为不可读；再次重建渠道清掉 v5 残留的内置音渠道。
     */
    private const val CHANNEL_VERSION = "v6"

    /** 旧版本固定渠道 id，升级后会被 [ensureChannel] 清掉 */
    const val LEGACY_CHANNEL_ID = CHANNEL_PREFIX

    /**
     * 通知渠道 id 由「渠道版本 + 提醒音 id」决定：
     * 渠道的声音一旦创建就不能修改（只有用户自己在系统设置里能改），
     * 所以换提醒音 = 换一个渠道 id，然后把旧渠道删掉。
     */
    fun channelId(soundId: String): String =
        if (soundId == ReminderSound.SYSTEM_ID) "${CHANNEL_PREFIX}_${CHANNEL_VERSION}_default"
        else "${CHANNEL_PREFIX}_${CHANNEL_VERSION}_" + Integer.toHexString(soundId.hashCode())

    /**
     * 按当前提醒音创建/复用通知渠道，并清理其它同名系列的历史渠道。
     * 返回本次通知应使用的渠道 id。
     */
    fun ensureChannel(context: Context, soundId: String, soundLabel: String = ""): String {
        val id = channelId(soundId)
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return id

        runCatching {
            manager.notificationChannels.forEach { old ->
                if (old.id.startsWith(CHANNEL_PREFIX) && old.id != id) {
                    manager.deleteNotificationChannel(old.id)
                }
            }
        }

        // 显式给声音：自定义音频用它的 uri；"系统默认"就用系统的默认通知音。
        // 不能只在自定义时才调用 setSound —— 有的机型会把"没设声音"的渠道建成静音渠道。
        // resolveUri 已校验 URI 可读，失效时退回系统通知音 / 内置兜底音，保证渠道一定有声音。
        val soundUri = ReminderSound.resolveUri(context, soundId)
        val channel = NotificationChannel(id, "上课提醒", NotificationManager.IMPORTANCE_HIGH).apply {
            description = if (soundLabel.isBlank()) "上课前的课程提醒"
            else "上课前的课程提醒（提醒音：$soundLabel）"
            setSound(
                soundUri,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 300, 200, 300)
            setShowBadge(true)
            // 锁屏通知：渠道层面允许在锁屏上显示完整内容（含设置了密码/图案的锁屏）。
            // 每条通知再用 setVisibility 决定实际显示 PUBLIC（完整内容）还是 PRIVATE（隐藏内容），
            // 所以用户在设置里开关「锁屏通知」不需要重建渠道。
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
        ReminderLogger.log(context, "渠道", "渠道 $id 已创建，声音方案=${soundUri.scheme}（$soundLabel）")
        return id
    }

    /**
     * 发送一条上课提醒：标题=课程名，内容=教室+老师+上课时间。
     *
     * @param overrideLocation 本周调课后的教室（null 表示用课程原教室）
     * @param overrideStartPeriod 本周调课后的节次（null 表示用课程原节次）
     * @param lockScreen 锁屏通知：true=锁屏上显示完整内容；false=锁屏上隐藏内容
     */
    fun showCourseReminder(
        context: Context,
        course: CourseEntity,
        soundId: String = ReminderSound.SYSTEM_ID,
        soundLabel: String = "",
        overrideLocation: String? = null,
        overrideStartPeriod: Int? = null,
        lockScreen: Boolean = true
    ) {
        // 用户未授予通知权限时静默跳过（设置页有统一授权入口）
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return

        val channel = ensureChannel(context, soundId, soundLabel)

        val intent = Intent(context, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            context, course.id.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val room = overrideLocation?.takeIf { it.isNotBlank() } ?: course.location
        val startText = PeriodTimes.label(overrideStartPeriod ?: course.startPeriod)
        val movedTag = if (overrideStartPeriod != null || overrideLocation != null) "（调课）" else ""

        // 显式在通知上带声音 + 震动：部分 ROM 只靠渠道声音不响，这里双保险
        val soundUri = ReminderSound.resolveUri(context, soundId)

        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(course.name + movedTag)
            .setContentText("教室：$room · 老师：${course.teacher} · $startText 上课")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                " $room\n 授课：${course.teacher}\n ${course.reminderMinutes} 分钟后（$startText）开始上课"
            ))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(soundUri)
            .setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            // 锁屏可见性：PUBLIC=锁屏直接显示课程名/教室/时间；PRIVATE=锁屏只显示"内容已隐藏"
            .setVisibility(
                if (lockScreen) NotificationCompat.VISIBILITY_PUBLIC
                else NotificationCompat.VISIBILITY_PRIVATE
            )
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(course.id.toInt(), notification)
        } catch (_: SecurityException) { /* 权限被收回时忽略 */ }
    }

    // ---------------- 自检 & 测试通知（设置页用）----------------

    const val TEST_NOTIFICATION_ID = 99001

    /**
     * 通知渠道自检结果。设置页据此告诉用户"为什么没声音"：
     * 通知总开关被关、渠道被系统静音、勿扰模式开着……这些 App 都改不了，只能引导用户去系统设置。
     */
    data class ChannelStatus(
        val notificationsEnabled: Boolean,
        val paused: Boolean,
        val exists: Boolean,
        val importanceText: String,
        val hasSound: Boolean,
        val blocked: Boolean
    ) {
        /** 一切正常 */
        val healthy: Boolean
            get() = notificationsEnabled && !paused && exists && hasSound && !blocked
    }

    fun channelStatus(context: Context, soundId: String): ChannelStatus {
        val nm = context.getSystemService(NotificationManager::class.java)
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val paused = runCatching { nm?.areNotificationsPaused() == true }.getOrDefault(false)
        val channel = runCatching { nm?.getNotificationChannel(channelId(soundId)) }.getOrNull()
            ?: return ChannelStatus(enabled, paused, false, "", false, false)
        val importanceText = when (channel.importance) {
            NotificationManager.IMPORTANCE_HIGH -> "高（会响铃并弹出）"
            NotificationManager.IMPORTANCE_DEFAULT -> "默认"
            NotificationManager.IMPORTANCE_LOW -> "低（不响铃）"
            NotificationManager.IMPORTANCE_MIN -> "最低（不响铃）"
            else -> "已关闭"
        }
        // 渠道声音既非 null、又能真正打开（content://settings/... 是系统符号 URI，放行），才算有声音
        val soundOk = channel.sound != null &&
            (channel.sound.authority == "settings" || ReminderSound.canRead(context, channel.sound))
        return ChannelStatus(
            notificationsEnabled = enabled,
            paused = paused,
            exists = true,
            importanceText = importanceText,
            hasSound = soundOk,
            blocked = channel.importance == NotificationManager.IMPORTANCE_NONE
        )
    }

    /** 立刻发一条示例提醒，用来确认提示音到底响不响（锁屏显示跟随设置里的开关） */
    fun showTestReminder(
        context: Context,
        soundId: String,
        soundLabel: String,
        lockScreen: Boolean = true
    ) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val channel = ensureChannel(context, soundId, soundLabel)
        val pi = PendingIntent.getActivity(
            context, TEST_NOTIFICATION_ID, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val soundUri = ReminderSound.resolveUri(context, soundId)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("测试提醒 · 校园课表")
            .setContentText("听到提示音就说明提醒正常；没声音请看设置页的「通知渠道状态」")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "这是一条测试提醒。\n听到提示音说明提醒链路正常；\n如果没声音，多半是系统把这个通知渠道设成了静音，或开了勿扰。"
            ))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(soundUri)
            .setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            .setVisibility(
                if (lockScreen) NotificationCompat.VISIBILITY_PUBLIC
                else NotificationCompat.VISIBILITY_PRIVATE
            )
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(TEST_NOTIFICATION_ID, notification) }
    }
}
