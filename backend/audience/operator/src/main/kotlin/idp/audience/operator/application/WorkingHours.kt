package idp.audience.operator.application

import idp.sharedkernel.domain.Conflict
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.EnumSet

private const val END_OF_DAY = "24:00"
private val CLOCK_TIME = Regex("""\d{2}:\d{2}""")
private val TIME = DateTimeFormatter.ofPattern("HH:mm")

/** No text but the time: a runner prints it. */
class OutsideWorkingHours(
    val nextOpening: Instant,
) : Conflict("Requests and approvals wait for the working hours, which open next at $nextOpening")

/**
 * The window of `idp.ops.working-hours`, in which operators submit and approve, so a change made at night by a stolen session or
 * a colluding quorum waits for the hours when the others are at work. [end] is exclusive, and `24:00` ends the window at midnight.
 */
class WorkingHours private constructor(
    val zone: ZoneId,
    private val start: LocalTime,
    /** Null for `24:00`. */
    private val end: LocalTime?,
    val days: Set<DayOfWeek>,
) {
    val startText: String get() = start.format(TIME)
    val endText: String get() = end?.format(TIME) ?: END_OF_DAY

    fun isOpen(at: Instant): Boolean {
        val date = at.atZone(zone).toLocalDate()
        return date.dayOfWeek in days && at >= opening(date) && at < closing(date)
    }

    /** Null while the window is open. */
    fun nextOpening(at: Instant): Instant? {
        if (isOpen(at)) return null
        val today = at.atZone(zone).toLocalDate()
        return generateSequence(today) { it.plusDays(1) }
            .filter { it.dayOfWeek in days }
            .map(::opening)
            .first { it > at }
    }

    private fun opening(date: LocalDate): Instant = date.atTime(start).atZone(zone).toInstant()

    private fun closing(date: LocalDate): Instant =
        end?.let { date.atTime(it).atZone(zone).toInstant() } ?: date.plusDays(1).atStartOfDay(zone).toInstant()

    companion object {
        /** [days] names days by their first three letters, as `MON-FRI` or `MON,WED,FRI`. */
        fun of(
            zone: String,
            start: String,
            end: String,
            days: String,
        ): WorkingHours {
            val zoneId =
                try {
                    ZoneId.of(zone.trim())
                } catch (_: DateTimeException) {
                    throw IllegalArgumentException("idp.ops.working-hours.zone must name a time zone such as Europe/Berlin, not '$zone'")
                }
            val opens = time(start, "start") ?: throw IllegalArgumentException("idp.ops.working-hours.start must be before 24:00")
            val closes = time(end, "end")
            require(closes == null || opens < closes) { "idp.ops.working-hours.start must be before idp.ops.working-hours.end" }
            return WorkingHours(zoneId, opens, closes, days(days))
        }

        private fun time(
            value: String,
            name: String,
        ): LocalTime? {
            val text = value.trim()
            if (text == END_OF_DAY) return null
            require(CLOCK_TIME.matches(text)) { "idp.ops.working-hours.$name must be HH:MM, not '$value'" }
            return try {
                LocalTime.parse(text, TIME)
            } catch (_: DateTimeParseException) {
                throw IllegalArgumentException("idp.ops.working-hours.$name must be HH:MM, not '$value'")
            }
        }

        private fun days(value: String): Set<DayOfWeek> {
            val days = EnumSet.noneOf(DayOfWeek::class.java)
            value.split(',').map(String::trim).forEach { part ->
                val range = part.split('-').map { day(it.trim(), value) }
                require(range.size in 1..2 && range.first() <= range.last()) {
                    "idp.ops.working-hours.days must list days or ranges such as MON-FRI, not '$value'"
                }
                days += EnumSet.range(range.first(), range.last())
            }
            return days
        }

        private fun day(
            name: String,
            value: String,
        ): DayOfWeek =
            DayOfWeek.entries.firstOrNull { code(it) == name }
                ?: throw IllegalArgumentException("idp.ops.working-hours.days must list days or ranges such as MON-FRI, not '$value'")

        fun code(day: DayOfWeek): String = day.name.take(3)
    }
}
