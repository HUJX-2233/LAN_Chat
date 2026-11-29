package com.lanchat.ui.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 时间只用于显示，不参与排序（design.md D3）。 */
object TimeFormat {

    private val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val monthDay = SimpleDateFormat("MM-dd", Locale.getDefault())

    fun clock(ts: Long): String = clock.format(Date(ts))

    fun listLabel(ts: Long, now: Long = System.currentTimeMillis()): String {
        if (ts <= 0L) return ""
        val today = startOfDay(now)
        val day = startOfDay(ts)
        val diffDays = ((today - day) / 86_400_000L).toInt()
        return when {
            diffDays <= 0 -> clock(ts)
            diffDays == 1 -> "昨天"
            diffDays < 7 -> "周" + weekdayName(ts)
            else -> monthDay.format(Date(ts))
        }
    }

    private fun startOfDay(ts: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = ts
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    private fun weekdayName(ts: Long): String {
        val index = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.DAY_OF_WEEK)
        return when (index) {
            Calendar.MONDAY -> "一"
            Calendar.TUESDAY -> "二"
            Calendar.WEDNESDAY -> "三"
            Calendar.THURSDAY -> "四"
            Calendar.FRIDAY -> "五"
            Calendar.SATURDAY -> "六"
            else -> "日"
        }
    }
}
