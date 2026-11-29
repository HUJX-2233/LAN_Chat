package com.lanchat.ui.util

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** 时间只用于显示，不参与排序（design.md D3）。DateTimeFormatter 不可变、线程安全。 */
object TimeFormat {

    private val clockFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val monthDayFormatter = DateTimeFormatter.ofPattern("MM-dd")
    private val zone: ZoneId = ZoneId.systemDefault()

    fun clock(ts: Long): String =
        clockFormatter.format(Instant.ofEpochMilli(ts).atZone(zone))

    fun listLabel(ts: Long, now: Long = System.currentTimeMillis()): String {
        if (ts <= 0L) return ""
        val date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val diffDays = ChronoUnit.DAYS.between(date, today).toInt()
        return when {
            diffDays <= 0 -> clock(ts)
            diffDays == 1 -> "昨天"
            diffDays < 7 -> "周" + weekdayName(date.dayOfWeek.value)
            else -> monthDayFormatter.format(date)
        }
    }

    private fun weekdayName(isoDayOfWeek: Int): String = when (isoDayOfWeek) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        else -> "日"
    }
}
