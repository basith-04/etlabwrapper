package edu.vjec.campusday

import java.time.LocalDate
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class PilotTest {
    private val a = Subject("Algorithms", "CST301")
    private val b = Subject("Systems", "CST303")
    private val monday = LocalDate.parse("2026-12-07")
    private fun now(time: String) = ZonedDateTime.parse("2026-12-07T$time+05:30[Asia/Kolkata]")
    private val timetable = Timetable(listOf(
        Lesson(1, a, weekday = 1), Lesson(2, a, weekday = 1), Lesson(3, b, weekday = 1),
        Lesson(4, b, weekday = 1), Lesson(5, null, weekday = 1), Lesson(6, a, weekday = 1),
        Lesson(1, b, weekday = 2)
    ), setOf(1, 2))

    @Test fun exactThresholdsAndRecovery() {
        assertTrue(Count(3, 4).reaches(75))
        assertTrue(Count(17, 20).reaches(85))
        assertFalse(Count(74999, 100000).reaches(75))
        assertFalse(Count(84999, 100000).reaches(85))
        assertFalse(Count(0, 0).reaches(75))
        val lab = (1..3).map { DatedLesson(monday, Lesson(it, a)) }
        assertEquals(3, recovery(Count(0, 1), 75, lab)?.lesson?.period)
    }

    @Test fun widgetLunchAndLastBell() {
        assertEquals(4, timetable.next(now("12:30:00"), Term())?.lesson?.period)
        assertEquals(monday.plusDays(1), timetable.next(now("15:10:00"), Term())?.date)
    }

    @Test fun calendarOverridesAndHoliday() {
        assertTrue(timetable.on(LocalDate.parse("2026-12-21"), Term()).isEmpty())
        assertTrue(timetable.on(LocalDate.parse("2027-01-25"), Term()).isEmpty())
        val saturday = monday.plusDays(5)
        val term = Term(overrides = listOf(DayOverride(monday.toString()), DayOverride(saturday.toString(), 1)))
        assertTrue(timetable.on(monday, term).isEmpty())
        assertEquals(a, timetable.on(saturday, term).first().subject)
        val split = timetable.copy(lessons = timetable.lessons + Lesson(2, b, date = monday.toString()))
        assertEquals(b, split.on(monday, Term()).single { it.period == 2 }.subject)
    }

    @Test fun sameDayRecordsAndIndividualSkip() {
        val attendance = Attendance(listOf(SubjectCount(a, Count(3, 4)), SubjectCount(b, Count(3, 4))))
        val history = History(listOf(PeriodRecord(monday.toString(), 2, a, false)), monday.toString())
        val snapshot = Snapshot(Saved(timetable, 1), Saved(attendance, 2), Saved(history, 3))
        val future = snapshot.future(now("09:30:00"), monday.plusDays(1))
        assertFalse(future.any { it.date == monday && it.lesson.period in 1..2 })
        assertTrue(snapshot.copy(history = null).future(now("09:30:00"), monday.plusDays(1)).none { it.date == monday })
        val scenario = scenarios(attendance.subjects, future, monday, setOf(4)).single()
        assertEquals(b, scenario.subject)
        assertEquals(Count(6, 7), scenario.attend)
        assertEquals(Count(5, 7), scenario.skip)
    }

    @Test fun todayPresetsUseOnlyFutureStartsInCampusTime() {
        val fullAfternoon = timetable.copy(lessons = timetable.lessons + Lesson(5, b, date = monday.toString()))
        val snapshot = Snapshot(
            timetable = Saved(fullAfternoon, 1),
            attendance = Saved(Attendance(listOf(SubjectCount(b, Count(3, 4)))), 2),
            history = Saved(History(emptyList(), monday.toString()), 3)
        )
        fun presets(time: String) = skipPresets(true, snapshot.future(now(time), monday).map { it.lesson.period }).toMap()
        assertEquals(listOf(3), presets("11:05:00").getValue("Next class"))
        assertEquals(listOf(4), presets("12:30:00").getValue("Next class"))
        assertEquals(listOf(5, 6), presets("13:30:00").getValue("Afternoon"))
        assertEquals(listOf(5, 6), presets("13:30:00").getValue("Remaining classes"))
        assertEquals(listOf(6), presets("14:00:00").getValue("Afternoon"))
        assertTrue(presets("13:30:00").getValue("Morning").isEmpty())
        val anotherZone = now("13:30:00").withZoneSameInstant(java.time.ZoneOffset.UTC)
        assertEquals(listOf(5, 6), snapshot.future(anotherZone, monday).map { it.lesson.period })
        assertEquals(monday, snapshot.defaultSimulationDate(anotherZone))
    }

    @Test fun sameDayRequiresFreshCoveredHistoryAndKeepsFutureDatesAvailable() {
        val attendance = Saved(Attendance(listOf(SubjectCount(a, Count(3, 4)))), 20)
        val recorded = PeriodRecord(monday.toString(), 4, b, false)
        val covered = History(listOf(recorded), monday.toString())
        val snapshot = Snapshot(Saved(timetable, 1), attendance, Saved(covered, 20))
        val lunch = now("12:30:00")
        val tomorrow = monday.plusDays(1)
        assertEquals(listOf(6), snapshot.future(lunch, monday).map { it.lesson.period })
        for (history in listOf(null, Saved(covered, 19), Saved(covered.copy(through = null), 21),
                Saved(covered.copy(through = monday.minusDays(1).toString()), 21))) {
            val unsafe = snapshot.copy(history = history)
            assertTrue(unsafe.future(lunch, monday).isEmpty())
            assertEquals(tomorrow, unsafe.defaultSimulationDate(lunch))
            assertEquals(listOf(tomorrow), unsafe.future(lunch, tomorrow).map { it.date })
        }
    }

    @Test fun canceledOrFinishedClassesCannotBeSelectedForToday() {
        val scheduled = Snapshot(
            Saved(timetable, 1), Saved(Attendance(emptyList()), 2), Saved(History(emptyList(), monday.toString()), 3)
        )
        val cancelPeriod = timetable.copy(lessons = timetable.lessons + Lesson(4, null, date = monday.toString()))
        val changed = scheduled.copy(timetable = Saved(cancelPeriod, 4))
        assertEquals(listOf(6), changed.future(now("12:30:00"), monday).map { it.lesson.period })
        val canceled = scheduled.copy(term = Term(overrides = listOf(DayOverride(monday.toString()))))
        assertTrue(canceled.remainingToday(now("08:30:00")).isEmpty())
        assertEquals(monday.plusDays(1), canceled.defaultSimulationDate(now("08:30:00")))
        assertTrue(scheduled.future(now("15:10:00"), monday).isEmpty())
        assertEquals(monday.plusDays(1), scheduled.defaultSimulationDate(now("15:10:00")))
    }

    @Test fun aMonthlyGridCanCoverTodayEvenWhenItAlsoShowsFutureDates() {
        val coverage = PeriodGridCoverage(setOf(monday.toString(), monday.plusDays(1).toString()), bells.keys)
        val record = PeriodRecord(monday.toString(), 4, b, false)
        val history = History(listOf(record), monday.plusDays(1).toString(), coverage)
        val snapshot = Snapshot(
            Saved(timetable, 1), Saved(Attendance(listOf(SubjectCount(a, Count(3, 4)))), 2), Saved(history, 3)
        )
        val lunch = now("12:30:00")
        assertEquals(listOf(6), snapshot.future(lunch, monday).map { it.lesson.period })
        assertTrue(snapshot.copy(history = Saved(history, 1)).future(lunch, monday).isEmpty())
        for (incomplete in listOf(coverage.copy(dates = setOf(monday.plusDays(1).toString())),
                coverage.copy(periods = setOf(1, 2, 3, 4, 5)))) {
            assertTrue(snapshot.copy(history = Saved(history.copy(grid = incomplete), 3)).future(lunch, monday).isEmpty())
        }
    }

    @Test fun regularAttendanceAndMalformedValues() {
        val data = """
            <section><h2>Duty Leave</h2><table><tr><th>Subject</th><th>Present</th><th>Held</th></tr>
            <tr><td>Algorithms</td><td>1</td><td>1</td></tr></table></section>
            <section><h2>Regular Subject Wise Attendance</h2>
            <table><tr><th>Subject Code</th><th>Subject</th><th>Present</th><th>Held</th></tr>
            <tr><td>CST301</td><td>Algorithms</td><td>17</td><td>20</td></tr>
            <tr><td></td><td>Overall</td><td>17</td><td>20</td></tr></table></section>
        """.trimIndent()
        assertEquals(Count(17, 20), PortalHtml.attendance(PortalHtml.document(data), false).overall)
        assertThrows(ChangedMarkup::class.java) {
            PortalHtml.attendance(PortalHtml.document(data.replace("<td>17</td>", "<td>—</td>")), false)
        }
        assertThrows(ChangedMarkup::class.java) { PortalHtml.attendance(PortalHtml.document("<p>Unavailable</p>"), true) }
        assertThrows(ChangedMarkup::class.java) {
            PortalHtml.attendance(PortalHtml.document("<form><input type=password></form>"), true)
        }
    }

    @Test fun expiryKeepsSnapshotAndFreshLoginDropsAccountState() {
        val saved = Snapshot(timetable = Saved(timetable, 123), credits = mapOf(7 to 20.0), session = Session.ACTIVE)
        val expired = saved.expired()
        assertEquals(Session.EXPIRED, expired.session)
        assertEquals(saved.timetable, expired.timetable)
        val fresh = establishedLogin()
        assertEquals(Session.ACTIVE, fresh.session)
        assertNull(fresh.timetable)
        assertTrue(fresh.credits.isEmpty())
    }

    @Test fun placeholderAndDatedHistory() {
        val table = PortalHtml.timetable(PortalHtml.document("""
            <table><tr><th>Date</th><th>Day</th><th>Period</th><th>Subject</th><th>Teacher</th></tr>
            <tr><td>1970-01-05</td><td>Monday</td><td>1</td><td>Algorithms</td><td>Instructor A</td></tr></table>
        """.trimIndent()))
        assertEquals("Instructor A", table.on(monday, Term()).single().teacher)
        val history = PortalHtml.history(PortalHtml.document("""
            <table><tr><th>Date</th><th>Period</th><th>Subject</th><th>Status</th><th>Topic</th></tr>
            <tr><td>2026-12-07</td><td>1</td><td>Algorithms</td><td>Absent</td><td>Trees</td></tr>
            <tr><td>2026-12-07</td><td>2</td><td>Algorithms</td><td></td><td></td></tr></table>
        """.trimIndent()))
        assertEquals("Trees", history.periods.single().topic)
        assertFalse(history.periods.single().present)
    }

    @Test fun onlyLatestGenuineRegularResults() {
        val rows = listOf("Regular|2026-05-02|older", "R|2026-05-03|newer", "R/S|2026-05-04|mixed",
            "Supplementary|2026-05-05|sup", "Honours (R)|2026-05-06|hon", "Minor (R)|2026-05-07|min")
        val html = "<h2>End Semester Results</h2><table><tr><th>Semester</th><th>Exam Type</th><th>Exam Date</th><th>Action</th></tr>" +
            rows.joinToString("") {
                val (kind, date, link) = it.split("|")
                "<tr><td>S2</td><td>$kind</td><td>$date</td><td><a href='/result/$link'>View</a></td></tr>"
            } + "</table>"
        assertTrue(PortalHtml.resultLinks(PortalHtml.document(html)).single().href.endsWith("/newer"))
        val detail = PortalHtml.result(PortalHtml.document("""
            <table><tr><th>Course</th><th>Grade</th></tr><tr><td>Algorithms</td><td>A</td></tr></table>
            <table><tr><td>SGPA</td><td>8.5</td></tr><tr><td>CGPA</td><td>8.25</td></tr>
            <tr><td>Semester Credits</td><td>20</td></tr><tr><td>Cumulative Grade Points</td><td>330</td></tr></table>
        """.trimIndent()), 2)
        assertEquals(20.0, detail.credits!!, 0.00001)
        assertEquals("A", detail.grades.single().grade)
    }

    @Test fun weightedProjectionAndImpossibleGoals() {
        val base = creditBase(listOf(Semester(1, 8.0, 8.0, 20.0, 160.0, emptyList())))!!
        assertFalse(base.estimated)
        val result = project(base, listOf(10.0, 30.0), listOf(10.0, 6.0), 9.0)!!
        assertEquals(8.666666, result.running[0], 0.000001)
        assertEquals(7.333333, result.running[1], 0.000001)
        assertEquals(11.0, result.immediate.required, 0.00001)
        assertEquals(9.5, result.average.required, 0.00001)
        assertEquals(20.0, result.next.required, 0.00001)
        assertEquals(7.333333, result.next.maximum, 0.000001)
        assertNull(project(base, listOf(0.0), listOf(8.0), 8.0))
    }
}
