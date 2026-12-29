package com.campus.schedule.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 周期自检兜底广播：由 [ReminderScheduler.ensureSelfCheck] 每 12 小时触发一次。
 * App 进程被后台杀掉后，系统把进程拉起来：重排一遍提醒闹钟，并按开关把课表同步进系统日历。
 */
class SelfCheckReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderScheduler.ACTION_SELF_CHECK) return

        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ReminderLogger.log(context, "自检", "12 小时自检触发，开始重排提醒")
                ReminderScheduler(context).rescheduleAll()
                CalendarSync.syncAllIfEnabled(context)
            } finally {
                result.finish()
            }
        }
    }
}
