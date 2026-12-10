package edu.vjec.campusday

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class LiveLayoutTest {
    @Test fun timetableUsesWeekdayOutsidePlaceholderDateAndSkipsEmptySpecials() {
        val table = PortalHtml.timetable(PortalHtml.document("""
            <table id="timetable">
              <tr><th>Day</th><th>Period 1</th><th>Period 2</th><th>Period 7</th></tr>
              <tr><td>Monday<br><small>05 Jan 1970</small></td>
                <td><div class="subject-name">Algorithms</div></td>
                <td><div class="subject-name">Systems</div></td>
                <td><div class="subject-name">Free Period</div></td></tr>
            </table>
            <h3>Special Classes</h3>
            <table><tr><th>Date</th><th>Subject</th><th>Teacher</th><th>Period</th></tr>
                <tr><td colspan="4">No special classes</td></tr></table>
            <h3>Substitution in Timetable</h3>
            <table><tr><th>Substitution Date</th><th>Teacher</th><th>In Place Of</th><th>Period</th></tr>
                <tr><td>08/02/2027</td><td>Instructor B</td><td>Instructor A</td><td>2</td></tr></table>
        """.trimIndent()))
        val lessons = table.on(LocalDate.parse("2027-02-08"), Term())
        assertEquals("Algorithms", lessons.first().subject?.name)
        assertEquals("Instructor B", lessons[1].teacher)
        assertNull(lessons.last().subject)
    }

    @Test fun regularReportHasCourseCodeColumnsAndExactRatios() {
        val hub = PortalHtml.document("""
            <a href="/regular/placeholder">Attendance By Subject</a>
            <a href="/other/placeholder">Attendance By Subject With Duty Leave</a>
        """.trimIndent())
        assertTrue(PortalHtml.regularLink(hub)!!.endsWith("/regular/placeholder"))
        val example = """
            <h3>View Subjectwise Attendance</h3>
            <table>
                <tr><th>Admission No</th><th>Roll No</th><th>Name</th><th>CST101</th><th>CST102</th>
                    <th>Total</th><th>Percentage</th></tr>
                <tr><td>Example</td><td>0</td><td>Synthetic</td><td>3/4 (75%)</td><td>17/20 (85%)</td>
                    <td>20/24</td><td>83.33%</td></tr>
            </table>
        """.trimIndent()
        val attendance = PortalHtml.attendance(PortalHtml.document(example), true)
        assertEquals(listOf("CST101", "CST102"), attendance.subjects.map { it.subject.code })
        assertEquals(Count(20, 24), attendance.overall)
        assertThrows(ChangedMarkup::class.java) {
            PortalHtml.attendance(PortalHtml.document(example.replace("3/4 (75%)", "")), true)
        }
    }

    @Test fun dateGridReadsStatusAndTopicWithoutTurningBlanksIntoAbsences() {
        val history = PortalHtml.history(PortalHtml.document("""
            <select name="month"><option selected value="2">February</option></select>
            <select name="year"><option selected value="2027">2027</option></select>
            <table>
                <tr><th>Date</th><th>Period 1</th><th>Period 2</th><th>Period 7</th></tr>
                <tr><th>8<small>th</small></th>
                    <td class="cell-present"><a>Algorithms<span>Sorting</span></a></td>
                    <td class="cell-absent"><a>Systems<span>Processes</span></a></td>
                    <td class="cell-na"><a></a></td></tr>
                <tr><th>7<small>th</small></th><td colspan="3">Holiday</td></tr>
                <tr><th>9<small>th</small></th><td></td><td></td><td></td></tr>
                <tfoot><tr><td colspan="4">Attendance legend</td></tr></tfoot>
            </table>
        """.trimIndent()))
        assertEquals("2027-02-09", history.through)
        assertEquals(PeriodGridCoverage(setOf("2027-02-08", "2027-02-09"), setOf(1, 2, 7)), history.grid)
        assertEquals(listOf(true, false), history.periods.map { it.present })
        assertEquals("Processes", history.periods.last().topic)
    }

    @Test fun resultCardsAndCreditFooterUseRegularOfficialEdition() {
        val examLabels = listOf("S2 (R) Examination January 2027", "S2 (R) Examination November 2026",
            "S2 (R/S) Examination March 2027", "S2 Minor Examination March 2027")
        val cards = examLabels.mapIndexed { index, title ->
            """<div class="row"><div><div>$title</div></div>
               <div><a href="/universityexam/student/viewresult/fixture-$index">View Result</a></div></div>"""
        }.joinToString("")
        val selected = PortalHtml.resultLinks(PortalHtml.document(cards)).single()
        assertEquals(2, selected.semester)
        assertTrue(selected.href.endsWith("fixture-0"))
        val result = PortalHtml.result(PortalHtml.document("""
            <table>
                <tr><th>No</th><th>Slot</th><th>Course Code</th><th>Course Name</th>
                    <th>Grade</th><th>Credit</th><th>Pass Status</th></tr>
                <tr><td>1</td><td>A</td><td>CST101</td><td>Algorithms</td><td>A</td><td>4</td><td>Passed</td></tr>
                <tr><td colspan="5"><b>Total Credit</b></td><td>4</td></tr>
                <tr><td colspan="5"><b>SGPA</b></td><td>9</td></tr>
                <tr><td colspan="5"><b>CGPA</b></td><td>8.5</td></tr>
            </table>
        """.trimIndent()), selected.semester)
        assertEquals(4.0, result.credits!!, 0.001)
        assertEquals("A", result.grades.single().grade)
    }
}
