package com.campus.schedule.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 开机 / 应用更新后补排提醒：
 * AlarmManager 的闹钟不会跨重启保留，系统开机完成（BOOT_COMPLETED）或
 * App 被覆盖安装（MY_PACKAGE_REPLACED）后，这里把当前课表的提醒全部重排一遍。
 * 两个广播都是受保护广播，只有系统能发，无安全风险。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ReminderScheduler(context).rescheduleAll()
            } finally {
                result.finish()
            }
        }
    }
}