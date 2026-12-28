package com.snipsearch.extraction

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** An event draft. Android expects UTC midnights for all-day events, local time otherwise. */
internal data class CalendarSelection(val start: Long, val end: Long, val allDay: Boolean) {
    companion object {
        private const val DATE = """(?:\d{4}-\d{2}-\d{2}|(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?) +\d{1,2},? +\d{4})"""
        private const val TIME = """(?:\d{1,2}:\d{2}(?: *[ap]m)?|\d{1,2} *[ap]m)"""
        val pattern = Regex("""(?i)\b(?:($DATE)(?:[ ,]+(?:at +)?($TIME))?|($TIME))\b""")

        fun parse(value: String, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): CalendarSelection? {
            val match = pattern.matchEntire(value) ?: return null
            val (day, attached, standalone) = match.destructured
            return try {
                val date = when {
                    day.isEmpty() -> today
                    day.first().isDigit() -> LocalDate.parse(day)
                    else -> {
                        val (name, number, year) = day.split(Regex(",? +"))
                        val month = Month.entries.first { it.name.startsWith(name.take(3).uppercase(Locale.ROOT)) }
                        LocalDate.of(year.toInt(), month, number.toInt())
                    }
                }
                val clock = attached.ifEmpty { standalone }.lowercase(Locale.ROOT)
                if (clock.isEmpty()) {
                    val start = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                    CalendarSelection(start, start + 86_400_000, true)
                } else {
                    val parts = clock.trimEnd(' ', 'a', 'p', 'm').split(':')
                    var hour = parts.first().toInt()
                    if (clock.endsWith("m")) {
                        if (hour !in 1..12) return null
                        hour = hour % 12 + if (clock.endsWith("pm")) 12 else 0
                    }
                    val time = LocalTime.of(hour, parts.getOrNull(1)?.toInt() ?: 0)
                    val start = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
                    CalendarSelection(start, start + 3_600_000, false)
                }
            } catch (_: DateTimeException) {
                null
            }
        }
    }
}
