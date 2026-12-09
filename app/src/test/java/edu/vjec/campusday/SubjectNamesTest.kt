package edu.vjec.campusday

import java.time.LocalDate
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class SubjectNamesTest {
    private val now = ZonedDateTime.parse("2026-12-18T18:00:00+05:30[Asia/Kolkata]")
    private val next = LocalDate.parse("2026-12-28")
    private val code = "PCCST601"

    @Test fun codeOnlyPortalRowJoinsTimetableAndProducesAnIndividualSkipComparison() {
        val count = SubjectCount(Subject(code, code), Count(11, 15))
        val schedule = Timetable(listOf(
            Lesson(1, Subject("Compiler Design (Theory)"), weekday = 1),
            Lesson(2, Subject("Compiler Design"), weekday = 1),
            Lesson(3, null, weekday = 1)
        ), setOf(1))
        val snapshot = Snapshot(timetable = Saved(schedule, 1), attendance = Saved(Attendance(listOf(count)), 2))
        assertEquals(next, snapshot.nextSimulatableDay(now))
        val named = snapshot.attendanceSubjects()
        assertEquals("Compiler Design", named.single().subject.name)
        val impact = scenarios(named, snapshot.future(now, next), next, setOf(2)).single()
        assertEquals(Count(13, 17), impact.attend)
        assertEquals(Count(12, 17), impact.skip)
        assertTrue(impact.attend.reaches(75))
        assertFalse(impact.skip.reaches(75))
    }

    @Test fun unknownCodeCanBeLinkedLocallyAndConflictingCodesStaySeparate() {
        val baseline = Attendance(listOf(
            SubjectCount(Subject(code, code), Count(11, 15)),
            SubjectCount(Subject("XYZ602", "XYZ602"), Count(9, 10))
        ))
        val snapshot = Snapshot(attendance = Saved(baseline, 1))
        assertNull(match(Subject("My Elective"), snapshot.attendanceSubjects()))
        val named = snapshot.withSubjectName("xyz 602", "My Elective")
        assertEquals("XYZ602", match(Subject("My Elective"), named.attendanceSubjects())?.subject?.code)
        assertNull(match(Subject("My Elective", "XYZ603"), named.attendanceSubjects()))
        assertEquals(named, named.withSubjectName(code, "My Elective"))
        assertTrue(establishedLogin().subjectNames.isEmpty())
    }

    @Test fun portalDeliveryDecorationsAndEmbeddedCodesResolveWithoutGuessing() {
        val compilers = SubjectCount(Subject("Compiler Design", code), Count(11, 15))
        val lab = SubjectCount(Subject("Systems Lab", "PCCSL607"), Count(9, 10))
        val counts = listOf(compilers, lab)
        assertEquals(compilers, match(Subject("Compiler Design [Theory] - Instructor A"), counts))
        assertEquals(compilers, match(Subject("Compiler Design – Theory: Instructor A"), counts))
        assertEquals(lab, match(Subject("Abbreviated course name [PCCSL607]"), counts))
        assertNull(match(Subject("Compiler Design Lab [Unlisted999]"), counts))
        assertNull(match(Subject("Compiler Design [PCCST601] [PCCSL607]"), counts))
    }

    @Test fun manualMatchKeepsSelectionsAndUseOfPublishedName() {
        val raw = Subject("CD Lecture")
        val count = SubjectCount(Subject(code, code), Count(11, 15))
        val original = Snapshot(attendance = Saved(Attendance(listOf(count)), 1))
        val updated = original.withTimetableSubjectMatch(raw, code)
        val counts = updated.attendanceSubjects()
        assertEquals("Compiler Design", counts.single().subject.name)
        assertEquals(original.attendance, updated.attendance)
        val lessons = listOf(DatedLesson(next, Lesson(1, raw)), DatedLesson(next, Lesson(2, raw)))
        val periods = setOf(1)
        assertTrue(scenarios(counts, lessons, next, periods).isEmpty())
        val scenario = scenarios(counts, lessons, next, periods, updated.timetableSubjectMatches).single()
        assertEquals(Count(13, 17), scenario.attend)
        assertEquals(Count(12, 17), scenario.skip)
        assertTrue(establishedLogin().timetableSubjectMatches.isEmpty())
    }

}
