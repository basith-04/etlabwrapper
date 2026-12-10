package edu.vjec.campusday

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class ChangedMarkup : Exception()
class ExpiredSession : Exception()

private fun need(condition: Boolean) { if (!condition) throw ChangedMarkup() }
private fun key(text: String) = text.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
private fun String.blankValue() = trim() in setOf("", "-", "–", "—")
private val subjectHeaders = setOf("subject", "subject name", "course", "course name", "subject course")
private val codeHeaders = setOf("code", "subject code", "course code")
private val periodHeaders = setOf("period", "period no", "hour", "slot", "period number")
private val dateHeaders = setOf("date", "class date", "attendance date", "substitution date")
private val staffHeaders = setOf("teacher", "faculty", "staff", "teacher name", "faculty name")
private val formats = listOf("uuuu-M-d", "d-M-uuuu", "d/M/uuuu", "d.M.uuuu", "d/M/uu", "d-M-uu", "d.M.uu",
    "uuuu/M/d", "uuuu.M.d", "d MMM uuuu", "MMM d, uuuu", "d MMMM uuuu", "d-MMM-uuuu", "d MMM, uuuu",
    "d MMMM, uuuu", "EEE, d MMM uuuu", "ddMMuuuu").map {
    DateTimeFormatter.ofPattern(it, Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
}

private fun parseDate(text: String): LocalDate? {
    val value = text.trim().replace(Regex("\\s*([/.])\\s*"), "$1")
    return formats.firstNotNullOfOrNull { format -> runCatching { LocalDate.parse(value, format) }.getOrNull() }
}

private fun weekday(text: String): Int? {
    val label = key(text)
    return DayOfWeek.entries.firstOrNull {
        val day = it.name.lowercase()
        label == day || label == day.take(3)
    }?.value
}

private fun period(text: String): Int? =
    Regex("(?i)^(?:(?:period|hour|slot)\\s*)?(\\d{1,2})$").matchEntire(text.trim())
        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..30 }

private fun int(text: String): Int = text.trim().toIntOrNull()?.takeIf { it >= 0 } ?: throw ChangedMarkup()
private fun decimal(text: String, max: Double): Double =
    text.trim().toDoubleOrNull()?.takeIf { it in 0.0..max } ?: throw ChangedMarkup()

private data class Table(val table: Element, val headers: List<String>, val rows: List<List<Element>>) {
    fun has(names: Set<String>) = names.any { it in headers }
    fun column(names: Set<String>) = headers.indexOfFirst { it in names }
    fun cell(row: List<Element>, names: Set<String>) = row.getOrNull(column(names))
    fun value(row: List<Element>, names: Set<String>) = cell(row, names)?.text().orEmpty().trim()
    fun subject(row: List<Element>): Subject {
        val name = value(row, subjectHeaders)
        need(!name.blankValue())
        return Subject(name, value(row, codeHeaders).takeUnless { it.blankValue() })
    }
}

private fun tables(doc: Document): List<Table> = doc.select("table").mapNotNull { table ->
    val rows = table.select("tr").filter { it.closest("table") == table }.map { row ->
        row.children().filter { it.tagName() in setOf("td", "th") }
    }.filter { it.isNotEmpty() }
    val header = rows.indexOfFirst { row -> row.count { it.tagName() == "th" } >= 2 }.coerceAtLeast(0)
    val cells = rows.getOrNull(header) ?: return@mapNotNull null
    Table(table, cells.map { key(it.text()) }, rows.drop(header + 1))
}

internal fun isLoginHtml(html: String, pageUrl: String): Boolean = Jsoup.parse(html, pageUrl).select("form").any { form ->
    val action = portalUri(form.absUrl("action")) ?: return@any false
    if (!loginPath(action.path) || !form.attr("method").equals("post", true)) return@any false
    form.selectFirst("input[type=password][name]") != null && form.select("input[name]").any {
        val name = it.attr("name").substringAfterLast('[').removeSuffix("]")
        it.attr("type").lowercase(Locale.ROOT) in setOf("", "text", "email") &&
            name.lowercase(Locale.ROOT) in setOf("username", "user_name", "email", "login")
    }
}

data class ResultLink(val semester: Int, val href: String, val date: LocalDate?, val publication: Long?)

object PortalHtml {
    fun document(html: String, url: String = portalOrigin): Document = Jsoup.parse(html, url)

    fun regularLink(doc: Document): String? = uniqueLink(doc) { label, href ->
        val slug = key(href.substringBefore('?').substringAfterLast('/'))
        val candidate = "$label $slug"
        !Regex("duty\\s*leave|dutyleave").containsMatchIn(candidate) &&
            (label in setOf("regular subject wise attendance", "subject wise attendance", "subjectwise attendance",
                "regular attendance report", "regular subject wise attendance report", "subject wise attendance report", "attendance by subject") ||
                ("regular" in label && ("subject" in label || "report" in label)))
    }

    fun historyLink(doc: Document): String? = uniqueLink(doc) { label, _ ->
        label in setOf("daily attendance", "date wise attendance", "datewise attendance", "period wise attendance",
            "attendance details", "attendance history", "hour wise attendance", "day wise attendance")
    }

    private fun uniqueLink(doc: Document, predicate: (String, String) -> Boolean): String? {
        val links = doc.select("a[href]").filter {
            predicate(key(it.text()), it.attr("href").lowercase(Locale.ROOT))
        }.map { it.absUrl("href") }.filter { it.isNotEmpty() }.distinct()
        need(links.size <= 1)
        return links.singleOrNull()
    }

    fun timetable(doc: Document): Timetable {
        val days = mutableSetOf<Int>()
        val lessons = mutableListOf<Lesson>()
        val calendarTables = tables(doc)
        val dayHeaders = setOf("day", "weekday", "day of week")
        for (table in calendarTables.filter { it.has(subjectHeaders) && it.has(periodHeaders) && (it.has(dayHeaders) || it.has(dateHeaders)) }) {
            for (row in table.rows.filterNot(::emptyNotice)) {
                val dateText = table.value(row, dateHeaders)
                val date = parseDate(dateText)
                need(dateText.blankValue() || date != null)
                val day = weekday(table.value(row, dayHeaders)) ?: date?.dayOfWeek?.value
                need(day != null)
                val actual = date?.takeUnless { it.year == 1970 }
                if (actual == null) days += requireNotNull(day)
                val name = table.value(row, subjectHeaders)
                val teacher = table.value(row, staffHeaders).takeUnless { it.blankValue() }
                for (number in periods(table.value(row, periodHeaders))) {
                    lessons += Lesson(number, if (free(name)) null else table.subject(row), teacher,
                        day.takeIf { actual == null }, actual?.toString())
                }
            }
        }
        for (table in calendarTables.filter { it.has(dayHeaders) && !it.has(subjectHeaders) }) {
            val numbers = table.headers.map { period(it) }
            if (numbers.count { it != null } < 2) continue
            for (row in table.rows) {
                val cell = table.cell(row, dayHeaders) ?: throw ChangedMarkup()
                val day = weekday(cell.ownText()) ?: weekday(cell.text()) ?: throw ChangedMarkup()
                days += day
                var headerIndex = 0
                for (cell in row) {
                    val span = cell.attr("colspan").toIntOrNull()?.takeIf { it in 1..30 } ?: 1
                    val covered = numbers.drop(headerIndex).take(span).filterNotNull()
                    headerIndex += span
                    for (number in covered) {
                        val teacher = cell.attr("data-teacher").ifBlank { cell.selectFirst(".teacher, .faculty, .staff")?.text().orEmpty() }
                        val name = cell.attr("data-subject").ifBlank {
                            cell.selectFirst(".subject-name")?.text() ?: cell.clone().apply {
                                select(".teacher, .faculty, .staff, .subject-code").remove()
                            }.text()
                        }
                        val code = cell.attr("data-code").ifBlank { cell.selectFirst(".subject-code")?.text().orEmpty() }
                        lessons += Lesson(number, if (free(name)) null else timetableSubject(name, code.ifBlank { null }),
                            teacher.ifBlank { null }, day)
                    }
                }
                need(headerIndex == numbers.size)
            }
        }
        need(days.isNotEmpty() && lessons.isNotEmpty())
        need(lessons.distinctBy { Triple(it.weekday, it.date, it.period) }.size == lessons.size)
        for (table in calendarTables.filter { it.has(setOf("substitution date")) && it.has(staffHeaders) && it.has(periodHeaders) }) {
            for (row in table.rows.filterNot(::emptyNotice)) {
                val date = parseDate(table.value(row, setOf("substitution date"))) ?: throw ChangedMarkup()
                val teacher = table.value(row, staffHeaders).takeUnless { it.blankValue() } ?: throw ChangedMarkup()
                for (number in periods(table.value(row, periodHeaders))) {
                    val index = lessons.indexOfFirst { it.date == date.toString() && it.period == number }
                    if (index >= 0) {
                        lessons[index] = lessons[index].copy(teacher = teacher)
                    } else {
                        val original = lessons.singleOrNull { it.weekday == date.dayOfWeek.value && it.period == number }
                        if (original?.subject != null) lessons += original.copy(teacher = teacher, weekday = null, date = date.toString())
                    }
                }
            }
        }
        return Timetable(lessons, days)
    }

    private fun emptyNotice(row: List<Element>): Boolean = row.size == 1 && key(row.single().text()).let {
        it.startsWith("no ") || it == "none"
    }

    private fun periods(text: String): List<Int> {
        period(text)?.let { return listOf(it) }
        val range = Regex("^([1-9][0-9]?)\\s*[-–]\\s*([1-9][0-9]?)$").matchEntire(text.trim())
        if (range != null) {
            val start = requireNotNull(period(range.groupValues[1]))
            val end = requireNotNull(period(range.groupValues[2]))
            need(start <= end)
            return (start..end).toList()
        }
        return text.split(',').map { period(it) ?: throw ChangedMarkup() }.distinct()
    }

    private fun free(value: String) = value.blankValue() || key(value) in setOf(
        "free", "free period", "break", "lunch", "lunch break", "cancelled", "canceled", "no class"
    )

    fun attendance(doc: Document, linkedRegular: Boolean): Attendance {
        if (linkedRegular) subjectMatrix(doc)?.let { return it }
        val credited = setOf("credited", "attended", "present", "classes attended", "hours attended", "attended hours", "total present")
        val held = setOf("held", "total", "total classes", "classes held", "total hours", "hours held", "total hours held")
        val candidates = tables(doc).filter {
            val caption = key(it.table.selectFirst("caption")?.text().orEmpty())
            val context = key(it.table.id() + " " + it.table.className() + " " + caption)
            val heading = it.table.parents().take(4).firstNotNullOfOrNull { section ->
                section.selectFirst("h1,h2,h3,h4,.panel-heading,.card-header")?.text()?.let(::key)
            }.orEmpty()
            val description = "$context $heading"
            !Regex("duty\\s*leave|dutyleave").containsMatchIn(description) &&
                (linkedRegular || "regular" in description || "subject wise attendance" in description) &&
                it.has(subjectHeaders) && it.has(credited) && it.has(held)
        }
        val table = candidates.singleOrNull() ?: throw ChangedMarkup()
        var overall: Count? = null
        val subjects = mutableListOf<SubjectCount>()
        for (row in table.rows) {
            val label = key(table.value(row, subjectHeaders))
            val total = label in setOf("total", "overall", "grand total", "overall attendance") ||
                key(row.first().text()) in setOf("overall", "grand total", "overall attendance", "total")
            val credit = int(table.value(row, credited))
            val hours = int(table.value(row, held))
            need(credit <= hours)
            val count = Count(credit, hours)
            if (total) {
                need(overall == null)
                overall = count
            } else subjects += SubjectCount(table.subject(row), count)
        }
        need(subjects.isNotEmpty() && subjects.distinctBy { key(it.subject.code ?: it.subject.name) }.size == subjects.size)
        return Attendance(subjects, overall)
    }

    private val classCode = Regex("(?i)^[A-Z]{2,10}[ -]?[0-9]{2,5}[A-Z]?$")
    private val prefixedCourse = Regex("""^([A-Z]{2,10}[0-9]{2,5}[A-Z]?)\s*[-:–]\s*(.+)$""")

    private fun timetableSubject(name: String, code: String?): Subject {
        val parts = prefixedCourse.matchEntire(name)
        return if (parts != null && (code == null || courseKey(code) == courseKey(parts.groupValues[1]))) {
            Subject(parts.groupValues[2], code ?: parts.groupValues[1])
        } else Subject(name, code)
    }

    private val attendanceRatio = Regex("^([0-9]+)\\s*/\\s*([0-9]+)(?:\\s*\\(([0-9]+(?:\\.[0-9]+)?)\\s*%\\))?$")

    private fun ratio(text: String): Count {
        val value = attendanceRatio.matchEntire(text.trim()) ?: throw ChangedMarkup()
        return Count(int(value.groupValues[1]), int(value.groupValues[2]))
    }

    private fun subjectMatrix(doc: Document): Attendance? {
        val candidates = tables(doc).filter { it.has(setOf("roll no", "roll number")) &&
            it.has(setOf("total")) && it.has(setOf("percentage")) }
        if (candidates.isEmpty()) return null
        val table = candidates.singleOrNull() ?: throw ChangedMarkup()
        need(doc.select("h1,h2,h3,h4,h5,.widget-title").none {
            Regex("duty\\s*leave|dutyleave").containsMatchIn(key(it.text()))
        })
        val headerCells = table.table.select("tr").firstOrNull()?.children()?.toList() ?: throw ChangedMarkup()
        val totalIndex = table.column(setOf("total"))
        val nameIndex = table.column(setOf("name", "student name"))
        need(nameIndex >= 0 && totalIndex > nameIndex + 1)
        val row = table.rows.singleOrNull()?.takeIf { it.size == headerCells.size } ?: throw ChangedMarkup()
        val subjects = (nameIndex + 1 until totalIndex).map { index ->
            val header = headerCells[index]
            val code = header.text()
            need(classCode.matches(code))
            val name = header.attr("title").trim().takeIf { it.isNotEmpty() && key(it) != key(code) } ?: code
            SubjectCount(Subject(name, code), ratio(row[index].text()))
        }
        need(subjects.distinctBy { key(requireNotNull(it.subject.code)) }.size == subjects.size)
        return Attendance(subjects, ratio(row[totalIndex].text()))
    }

    private fun datedMatrix(doc: Document): History? {
        val candidates = tables(doc).filter { it.headers.firstOrNull() == "date" &&
            it.headers.drop(1).size >= 2 && it.headers.drop(1).all { header -> period(header) != null } }
        if (candidates.isEmpty()) return null
        val table = candidates.singleOrNull() ?: throw ChangedMarkup()
        val slots = table.headers.drop(1).map { period(it) ?: throw ChangedMarkup() }
        need(slots.distinct().size == slots.size)
        val records = mutableListOf<PeriodRecord>()
        val dates = mutableListOf<LocalDate>()
        val coveredDates = mutableSetOf<String>()
        val month by lazy { selectedAttendanceMonth(doc) }
        for (row in table.rows.filterNot(::emptyNotice)) {
            val dateCell = row.first()
            if (dateCell.closest("tfoot") != null) continue
            val day = dateCell.ownText()
            val date = parseDate(day) ?: parseDate(dateCell.text()) ?: day.toIntOrNull()?.let { number ->
                month?.let { runCatching { it.atDay(number) }.getOrNull() }
            } ?: throw ChangedMarkup()
            dates += date
            if (row.size != slots.size + 1) {
                // ETLab groups non-teaching days into a single spanned cell.
                need(row.size == 2 && row[1].attr("colspan").toIntOrNull() == slots.size)
                continue
            }
            coveredDates += date.toString()
            for ((index, cell) in row.drop(1).withIndex()) {
                val tokens = key(cell.className()).split(' ')
                val absent = "absent" in tokens
                val present = "present" in tokens
                need(!absent || !present)
                if (!absent && !present) continue
                val label = cell.selectFirst("a") ?: throw ChangedMarkup()
                val name = label.ownText().trim().takeIf { it.isNotEmpty() } ?: throw ChangedMarkup()
                val topic = label.selectFirst("span")?.text()?.takeIf { it.isNotBlank() }
                records += PeriodRecord(date.toString(), slots[index], Subject(name), present, topic)
            }
        }
        need(dates.isNotEmpty() && dates.distinct().size == dates.size)
        return History(records, dates.maxOrNull()?.toString(), PeriodGridCoverage(coveredDates, slots.toSet()))
    }

    private fun selectedAttendanceMonth(doc: Document): YearMonth? {
        fun selected(field: String): Element? = doc.select("select").filter {
            val attributes = listOf(it.id(), it.attr("name"))
            attributes.any { attribute -> attribute.contains(field, ignoreCase = true) }
        }.mapNotNull { it.selectFirst("option[selected]") }.singleOrNull()

        val month = selected("month") ?: return null
        val year = selected("year") ?: return null
        val displayMonth = month.text().trim()
        val number = displayMonth.toIntOrNull() ?: Month.entries.singleOrNull { entry ->
            entry.name.equals(displayMonth, true) || entry.name.take(3).equals(displayMonth, true)
        }?.value ?: month.attr("value").toIntOrNull() ?: return null
        val calendarYear = year.text().trim().toIntOrNull() ?: year.attr("value").toIntOrNull() ?: return null
        if (number !in 1..12 || calendarYear !in 2000..2100) return null
        return YearMonth.of(calendarYear, number)
    }

    fun history(doc: Document): History {
        datedMatrix(doc)?.let { return it }
        val statuses = setOf("status", "attendance", "attendance status", "present absent")
        val topics = setOf("topic", "topic taught", "topics taught", "portion covered", "description")
        val table = tables(doc).singleOrNull {
            it.has(statuses) && it.has(periodHeaders) && it.has(dateHeaders) && it.has(subjectHeaders)
        } ?: throw ChangedMarkup()
        val records = table.rows.mapNotNull { row ->
            val status = key(table.value(row, statuses))
            if (status in setOf("", "unrecorded", "not marked", "not recorded")) return@mapNotNull null
            need(status in setOf("p", "a", "present", "absent"))
            val date = parseDate(table.value(row, dateHeaders)) ?: throw ChangedMarkup()
            val number = period(table.value(row, periodHeaders)) ?: throw ChangedMarkup()
            PeriodRecord(date.toString(), number, table.subject(row), status in setOf("p", "present"),
                table.value(row, topics).takeUnless { it.blankValue() })
        }
        need(records.distinctBy { it.date to it.period }.size == records.size)
        val through = doc.selectFirst("[data-records-through]")?.attr("data-records-through")
        need(through == null || parseDate(through) != null)
        return History(records, through?.let { parseDate(it).toString() })
    }

    fun resultLinks(doc: Document): List<ResultLink> {
        val semester = setOf("semester", "sem")
        val exam = setOf("exam", "examination", "exam name", "examination name")
        val type = setOf("type", "exam type", "exam category", "category")
        val dates = setOf("exam date", "publication date", "published on", "date", "result published date")
        val order = setOf("publication order", "published order")
        val cards = doc.select("a[href]").filter {
            key(it.text()) == "view result" &&
                portalUri(it.absUrl("href"))?.path?.startsWith("/universityexam/student/viewresult/") == true
        }
        if (cards.isNotEmpty()) return latestRegular(cards.mapNotNull(::resultCard))
        val tables = tables(doc).filter { it.has(semester) && (it.has(type) || it.has(exam)) }
        if (tables.isEmpty() && doc.select("h1,h2,h3,h4,.panel-heading").any { key(it.text()) == "end semester results" } &&
            doc.select("p,.empty,.alert").any { key(it.text()) in setOf("no results published", "no results found", "no published results") })
            return emptyList()
        val table = tables.singleOrNull() ?: throw ChangedMarkup()
        val links = table.rows.mapNotNull { row ->
            val kind = table.value(row, type)
            val title = table.value(row, exam)
            val combined = "$kind $title".lowercase(Locale.ROOT)
            if (Regex("supplement|minor|honou?rs|r\\s*[/&+]\\s*s").containsMatchIn(combined) ||
                Regex("\\((s|rs)\\)").containsMatchIn(combined) || key(kind) == "s") return@mapNotNull null
            need(key(kind) in setOf("r", "regular", "regular r", "r regular") ||
                (kind.isBlank() && Regex("\\(r\\)|\\bregular\\b").containsMatchIn(combined)))
            val number = Regex("(?i)^(?:S(?:emester)?\\s*)?([1-8])$").matchEntire(table.value(row, semester))
                ?.groupValues?.get(1)?.toIntOrNull() ?: throw ChangedMarkup()
            val dateText = table.value(row, dates)
            val date = parseDate(dateText)
            need(dateText.blankValue() || date != null)
            val publicationText = table.value(row, order)
            val publication = publicationText.toLongOrNull()
            need(publicationText.blankValue() || publication != null)
            val anchors = row.flatMap { it.select("a[href]") }
            val href = (anchors.singleOrNull() ?: anchors.singleOrNull {
                key(it.text()) in setOf("view", "view result", "result details", "view details")
            })?.absUrl("href")?.takeIf { it.isNotBlank() } ?: throw ChangedMarkup()
            ResultLink(number, href, date, publication)
        }
        return latestRegular(links)
    }

    private val examMonth = Regex(
        "(?i)\\b(January|February|March|April|May|June|July|August|September|October|November|December|Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[ ,/-]+(20[0-9]{2})\\b"
    )
    private val regularMarker = Regex("(?i)\\b(?:S|Semester)\\s*([1-8])\\s*\\(\\s*R\\s*\\)")
    private val excludedExam = Regex("(?i)supplement|minor|honou?rs|\\(\\s*(?:S|R\\s*/\\s*S)\\s*\\)")

    private fun resultCard(anchor: Element): ResultLink? {
        val row = anchor.closest(".row") ?: throw ChangedMarkup()
        val label = row.children().firstOrNull()?.text()?.takeIf { it.isNotBlank() } ?: throw ChangedMarkup()
        if (excludedExam.containsMatchIn(label)) return null
        val semester = regularMarker.find(label)?.groupValues?.get(1)?.toIntOrNull() ?: throw ChangedMarkup()
        val date = examMonth.find(label)?.let { match ->
            val (month, year) = match.destructured
            YearMonth.parse("${month.take(3)} $year",
                DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH)).atDay(1)
        }
        return ResultLink(semester, anchor.absUrl("href"), date, null)
    }

    private fun latestRegular(links: List<ResultLink>): List<ResultLink> {
        return links.groupBy { it.semester }.values.map { entries ->
            if (entries.size == 1) entries.single()
            else {
                val best = when {
                    entries.all { it.date != null } -> entries.filter { it.date == entries.maxOf { entry -> requireNotNull(entry.date) } }
                    entries.all { it.publication != null } -> entries.filter { it.publication == entries.maxOf { entry -> requireNotNull(entry.publication) } }
                    else -> throw ChangedMarkup()
                }
                if (best.size == 1) best.single()
                else best.filter { it.publication != null }.maxByOrNull { requireNotNull(it.publication) }
                    ?.takeIf { selected -> best.all { it == selected || it.publication != null && it.publication < requireNotNull(selected.publication) } }
                    ?: throw ChangedMarkup()
            }
        }.sortedBy { it.semester }
    }

    fun result(doc: Document, semester: Int): Semester {
        val gradeHeaders = setOf("grade", "letter grade", "final grade")
        val table = tables(doc).singleOrNull { it.has(subjectHeaders) && it.has(gradeHeaders) } ?: throw ChangedMarkup()
        val creditTotals = setOf("total credit", "total credits", "semester credit", "semester credits",
            "credits earned", "credit earned", "earned credit", "earned credits", "credits completed", "total credits earned", "total credit earned")
        val summaryLabels = creditTotals + setOf("sgpa", "cgpa", "total", "grand total",
            "semester grade point average", "cumulative grade point average", "cumulative grade points")
        val gradeRows = table.rows.filterNot { row ->
            val label = key(row.first().text())
            label in summaryLabels || (row.size < table.headers.size &&
                row.first().hasAttr("colspan") && row.none { it.text().let(classCode::matches) }) ||
                key(table.value(row, subjectHeaders)) in setOf("total", "grand total")
        }
        val grades = gradeRows.map { row ->
            val grade = table.value(row, gradeHeaders)
            need(!grade.blankValue())
            Grade(table.subject(row), grade)
        }
        need(grades.isNotEmpty())
        fun metric(labels: Set<String>, max: Double): Double? {
            for (row in doc.select("tr")) {
                val cells = row.children()
                for (index in 0 until cells.size - 1) {
                    if (key(cells[index].text()) in labels) return decimal(cells[index + 1].text(), max)
                }
            }
            for (label in doc.select("dt,label,strong,b")) {
                if (key(label.text()) in labels) {
                    val value = label.nextElementSibling()?.text() ?: label.parent()?.text()?.removePrefix(label.text())?.trim()
                    if (!value.isNullOrBlank()) return decimal(value.trimStart(':').trim(), max)
                }
            }
            return null
        }
        val sgpa = metric(setOf("sgpa", "semester grade point average"), 10.0) ?: throw ChangedMarkup()
        val cgpa = metric(setOf("cgpa", "cumulative grade point average"), 10.0)
        val credits = metric(creditTotals, 300.0)
            ?: earnedCredits(table, gradeRows)
        val points = metric(setOf("cumulative grade points", "total cumulative grade points"), 3000.0)
        return Semester(semester, sgpa, cgpa, credits, points, grades)
    }

    private fun earnedCredits(table: Table, rows: List<List<Element>>): Double? {
        val credit = setOf("credit", "credits", "course credit")
        val status = setOf("pass status", "result status")
        if (!table.has(credit) || !table.has(status)) return null
        return rows.sumOf { row ->
            when (key(table.value(row, status))) {
                "pass", "passed", "p" -> decimal(table.value(row, credit), 50.0)
                "fail", "failed", "f", "absent", "withheld" -> 0.0
                else -> return null
            }
        }
    }
}
