package idp.audience.operator.application

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.DayOfWeek
import java.time.Instant

private fun at(text: String) = Instant.parse(text)

class WorkingHoursTest :
    FunSpec({
        val berlin = WorkingHours.of("Europe/Berlin", "10:00", "15:00", "MON-FRI")

        test("inside the window it is open and names no next opening") {
            val monday = at("2027-01-04T11:00:00Z")

            berlin.isOpen(monday) shouldBe true
            berlin.nextOpening(monday).shouldBeNull()
        }

        test("the start opens it and the end closes it") {
            berlin.isOpen(at("2027-01-04T08:59:59.999Z")) shouldBe false
            berlin.nextOpening(at("2027-01-04T08:59:59.999Z")) shouldBe at("2027-01-04T09:00:00Z")
            berlin.isOpen(at("2027-01-04T09:00:00Z")) shouldBe true
            berlin.isOpen(at("2027-01-04T13:59:59.999Z")) shouldBe true
            berlin.isOpen(at("2027-01-04T14:00:00Z")) shouldBe false
            berlin.nextOpening(at("2027-01-04T14:00:00Z")) shouldBe at("2027-01-05T09:00:00Z")
        }

        test("after the window on Friday and over the weekend it opens next on Monday") {
            listOf("2027-01-08T14:00:00Z", "2027-01-09T11:00:00Z", "2027-01-10T23:59:59Z").forEach {
                berlin.isOpen(at(it)) shouldBe false
                berlin.nextOpening(at(it)) shouldBe at("2027-01-11T09:00:00Z")
            }
        }

        test("the days are those of the zone, not of UTC") {
            val tokyo = WorkingHours.of("Asia/Tokyo", "08:00", "12:00", "MON-FRI")

            tokyo.isOpen(at("2027-01-10T23:30:00Z")) shouldBe true
            tokyo.isOpen(at("2027-01-11T23:30:00Z")) shouldBe true
            tokyo.isOpen(at("2027-01-08T23:30:00Z")) shouldBe false
            tokyo.nextOpening(at("2027-01-08T23:30:00Z")) shouldBe at("2027-01-10T23:00:00Z")
        }

        test("a change to daylight saving time moves the window with the clocks of the zone") {
            val everyDay = WorkingHours.of("Europe/Berlin", "10:00", "15:00", "MON-SUN")

            everyDay.nextOpening(at("2027-03-27T14:00:00Z")) shouldBe at("2027-03-28T08:00:00Z")
            everyDay.isOpen(at("2027-03-28T08:00:00Z")) shouldBe true
            everyDay.isOpen(at("2027-03-28T13:00:00Z")) shouldBe false
            everyDay.nextOpening(at("2027-10-30T14:00:00Z")) shouldBe at("2027-10-31T09:00:00Z")
            everyDay.isOpen(at("2027-10-31T13:30:00Z")) shouldBe true
        }

        test("a start that the change to daylight saving time skips moves later by the length of the gap") {
            val night = WorkingHours.of("Europe/Berlin", "02:30", "05:00", "SUN")

            night.isOpen(at("2027-03-28T01:00:00Z")) shouldBe false
            night.nextOpening(at("2027-03-28T00:00:00Z")) shouldBe at("2027-03-28T01:30:00Z")
            night.isOpen(at("2027-03-28T01:30:00Z")) shouldBe true
            night.isOpen(at("2027-03-28T03:00:00Z")) shouldBe false
        }

        test("24:00 closes at midnight of the zone, also on the day of a change of the clocks") {
            val sunday = WorkingHours.of("Europe/Berlin", "00:00", "24:00", "SUN")

            sunday.isOpen(at("2027-03-27T22:59:59Z")) shouldBe false
            sunday.isOpen(at("2027-03-27T23:00:00Z")) shouldBe true
            sunday.isOpen(at("2027-03-28T21:59:59Z")) shouldBe true
            sunday.isOpen(at("2027-03-28T22:00:00Z")) shouldBe false
            sunday.endText shouldBe "24:00"
            val weekdays = WorkingHours.of("Europe/Berlin", "00:00", "24:00", "MON-FRI")
            weekdays.isOpen(at("2027-01-08T22:59:59Z")) shouldBe true
            weekdays.isOpen(at("2027-01-08T23:00:00Z")) shouldBe false
            weekdays.nextOpening(at("2027-01-08T23:00:00Z")) shouldBe at("2027-01-10T23:00:00Z")
        }

        test("days take lists and ranges, and the window shows as it was set") {
            val some = WorkingHours.of(" UTC ", " 09:30 ", "17:45", "MON, WED-THU,SAT")

            some.days shouldBe setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY)
            some.days.map(WorkingHours::code) shouldBe listOf("MON", "WED", "THU", "SAT")
            some.zone.id shouldBe "UTC"
            some.startText shouldBe "09:30"
            some.endText shouldBe "17:45"
            some.isOpen(at("2027-01-05T12:00:00Z")) shouldBe false
            some.nextOpening(at("2027-01-05T12:00:00Z")) shouldBe at("2027-01-06T09:30:00Z")
        }

        test("a start that is not before the end is refused") {
            listOf("15:00" to "10:00", "10:00" to "10:00").forEach { (start, end) ->
                shouldThrow<IllegalArgumentException> { WorkingHours.of("UTC", start, end, "MON-FRI") }.message.let {
                    it shouldBe "idp.ops.working-hours.start must be before idp.ops.working-hours.end"
                }
            }
            shouldThrow<IllegalArgumentException> { WorkingHours.of("UTC", "24:00", "24:00", "MON-FRI") }.message shouldBe
                "idp.ops.working-hours.start must be before 24:00"
        }

        test("a malformed time, zone or day is refused with the setting it is in") {
            listOf("9:00", "25:00", "10:60", "10:00:00", "", "noon").forEach {
                shouldThrow<IllegalArgumentException> { WorkingHours.of("UTC", it, "15:00", "MON-FRI") }.message!! shouldContain
                    "idp.ops.working-hours.start"
                shouldThrow<IllegalArgumentException> { WorkingHours.of("UTC", "00:00", it, "MON-FRI") }.message!! shouldContain
                    "idp.ops.working-hours.end"
            }
            listOf("", "Mars/Olympus", "+25:00").forEach {
                shouldThrow<IllegalArgumentException> { WorkingHours.of(it, "10:00", "15:00", "MON-FRI") }.message!! shouldContain
                    "idp.ops.working-hours.zone"
            }
            listOf("", "MON-", "FRI-MON", "MON-WED-FRI", "Monday", "mon", "MON,,FRI").forEach {
                shouldThrow<IllegalArgumentException> { WorkingHours.of("UTC", "10:00", "15:00", it) }.message!! shouldContain
                    "idp.ops.working-hours.days"
            }
        }
    })
