package edu.vjec.campusday

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.serialization.Serializable

val campusZone: ZoneId = ZoneId.of("Asia/Kolkata")
fun campusNow(): ZonedDateTime = ZonedDateTime.now(campusZone)

data class Bell(val start: LocalTime, val end: LocalTime)
val bells = listOf("09:00/10:00", "10:00/11:00", "11:10/12:10", "13:00/14:00", "14:00/15:00", "15:10/16:10")
    .map { it.split("/").let { (start, end) -> Bell(LocalTime.parse(start), LocalTime.parse(end)) } }
    .mapIndexed { index, bell -> index + 1 to bell }.toMap()

@Serializable
data class Subject(val name: String, val code: String? = null)

@Serializable
data class Lesson(
    val period: Int,
    val subject: Subject?,
    val teacher: String? = null,
    val weekday: Int? = null,
    val date: String? = null
)

@Serializable
data class Timetable(val lessons: List<Lesson>, val days: Set<Int>)

@Serializable
data class Count(val credited: Int, val held: Int) {
    init { require(held >= 0 && credited in 0..held) }
    fun reaches(target: Int) = held > 0 && credited.toLong() * 100 >= held.toLong() * target
    fun add(attended: Int, scheduled: Int) = Count(credited + attended, held + scheduled)
    fun display() = if (held == 0) "—" else String.format(Locale.ROOT, "%.2f%%", 100.0 * credited / held)
}

@Serializable
data class SubjectCount(val subject: Subject, val count: Count)

@Serializable
data class PeriodRecord(
    val date: String, val period: Int, val subject: Subject, val present: Boolean, val topic: String? = null
)

@Serializable
data class Attendance(val subjects: List<SubjectCount>, val overall: Count? = null)

@Serializable
data class PeriodGridCoverage(val dates: Set<String>, val periods: Set<Int>)

@Serializable
data class History(val periods: List<PeriodRecord>, val through: String? = null, val grid: PeriodGridCoverage? = null)

@Serializable
data class Grade(val subject: Subject, val grade: String)

@Serializable
data class Semester(
    val number: Int, val sgpa: Double, val cgpa: Double?, val credits: Double?,
    val cumulativePoints: Double?, val grades: List<Grade>
)

@Serializable
data class DayOverride(val date: String, val template: Int? = null)

@Serializable
data class Term(
    val start: String = "2026-11-23",
    val end: String = "2027-03-03",
    val confirmed: Boolean = false,
    val overrides: List<DayOverride> = emptyList(),
    val pilotHolidays: Boolean = true
) {
    fun contains(date: LocalDate) = !date.isBefore(LocalDate.parse(start)) && !date.isAfter(LocalDate.parse(end))
    fun holiday(date: LocalDate) = pilotHolidays && (date.toString() in "2026-12-19".."2026-12-27" ||
        date.toString() in setOf("2027-01-25", "2027-01-26"))
}

@Serializable
data class Saved<T>(val value: T, val at: Long)

@Serializable
data class Snapshot(
    val timetable: Saved<Timetable>? = null,
    val attendance: Saved<Attendance>? = null,
    val history: Saved<History>? = null,
    val results: Saved<List<Semester>>? = null,
    val term: Term = Term(),
    val credits: Map<Int, Double> = emptyMap(),
    val session: Session = Session.NEW,
    val subjectNames: Map<String, String> = emptyMap(),
    val timetableSubjectMatches: Map<String, TimetableSubjectMatch> = emptyMap(),
    val surveyAccountKey: String? = null,
    val feedback: FeedbackData = FeedbackData(),
    val retainedFeedback: RetainedFeedback? = null
)

@Serializable
enum class Session { NEW, ACTIVE, EXPIRED }

fun Snapshot.expired() = copy(session = Session.EXPIRED)
fun establishedLogin() = Snapshot(session = Session.ACTIVE)

data class DatedLesson(val date: LocalDate, val lesson: Lesson)

fun Timetable.on(date: LocalDate, term: Term): List<Lesson> {
    if (!term.contains(date)) return emptyList()
    val override = term.overrides.firstOrNull { it.date == date.toString() }
    if (override != null && override.template == null) return emptyList()
    val dated = lessons.filter { it.date == date.toString() }
    if (override == null && term.holiday(date)) return dated.sortedBy { it.period }
    val day = override?.template ?: date.dayOfWeek.value
    return (lessons.filter { it.date == null && it.weekday == day } + dated)
        .associateBy { it.period }.values.sortedBy { it.period }
}

fun Timetable.next(now: ZonedDateTime, term: Term): DatedLesson? {
    val today = now.toLocalDate()
    val start = maxOf(today, LocalDate.parse(term.start))
    val end = LocalDate.parse(term.end)
    return generateSequence(start) { it.plusDays(1) }.takeWhile { it <= end }
        .flatMap { date -> on(date, term).asSequence().map { DatedLesson(date, it) } }
        .firstOrNull { (date, lesson) ->
            lesson.subject != null && (date > today || bells[lesson.period]?.start?.isAfter(now.toLocalTime()) == true)
        }
}

fun match(
    subject: Subject, counts: List<SubjectCount>, overrides: Map<String, TimetableSubjectMatch> = emptyMap()
): SubjectCount? {
    val code = subject.code?.let(::courseKey)
    fun byCode(key: String) = counts.filter { it.subject.code?.let(::courseKey) == key }
    if (code != null) {
        val exact = byCode(code)
        if (exact.isNotEmpty()) return exact.singleOrNull()
    }
    overrides[timetableSubjectKey(subject)]?.let { override ->
        byCode(override.attendanceCode).singleOrNull()?.let { return it }
    }
    if (code == null) {
        val tagged = embeddedCourseCodes(subject)
        if (tagged.isNotEmpty()) return tagged.flatMap(::byCode).singleOrNull()
    }
    val name = subjectNameKey(subject.name)
    if (name.isBlank()) return null
    return counts.singleOrNull {
        (code == null || it.subject.code == null) &&
            (subjectNameKey(it.subject.name) == name || it.subject.code?.let(::courseKey) == name)
    }
}

internal fun Snapshot.hasTodayAttendanceBaseline(today: LocalDate): Boolean {
    val totals = attendance ?: return false
    val periods = history ?: return false
    if (periods.at < totals.at) return false
    val grid = periods.value.grid ?: return periods.value.through == today.toString()
    if (today.toString() !in grid.dates) return false
    return timetable?.value?.on(today, term).orEmpty().all {
        it.subject == null || it.period !in bells || it.period in grid.periods
    }
}

internal fun Snapshot.remainingToday(now: ZonedDateTime): List<Lesson> {
    val campusTime = now.withZoneSameInstant(campusZone)
    val today = campusTime.toLocalDate()
    val recorded = history?.value?.periods.orEmpty().filter { it.date == today.toString() }.map { it.period }.toSet()
    return timetable?.value?.on(today, term).orEmpty().filter { lesson ->
        lesson.subject != null && lesson.period !in recorded &&
            bells[lesson.period]?.start?.isAfter(campusTime.toLocalTime()) == true
    }
}

fun Snapshot.future(now: ZonedDateTime, through: LocalDate): List<DatedLesson> {
    val schedule = timetable?.value ?: return emptyList()
    val today = now.withZoneSameInstant(campusZone).toLocalDate()
    val recorded = history?.value?.periods.orEmpty().map { it.date to it.period }.toSet()
    val start = maxOf(today.plusDays(1), LocalDate.parse(term.start))
    val end = minOf(through, LocalDate.parse(term.end))
    val todayLessons = if (today <= end && hasTodayAttendanceBaseline(today)) {
        remainingToday(now).map { DatedLesson(today, it) }
    } else emptyList()
    return todayLessons + generateSequence(start) { it.plusDays(1) }.takeWhile { it <= end }
        .flatMap { date -> schedule.on(date, term).asSequence().map { DatedLesson(date, it) } }
        .filter { (date, lesson) ->
            lesson.subject != null && (date.toString() to lesson.period) !in recorded
        }.toList()
}

internal fun Snapshot.defaultSimulationDate(now: ZonedDateTime): LocalDate {
    val today = now.withZoneSameInstant(campusZone).toLocalDate()
    return if (hasTodayAttendanceBaseline(today) && remainingToday(now).isNotEmpty()) today
        else nextSimulatableDay(now) ?: today.plusDays(1)
}

internal fun skipPresets(today: Boolean, periods: List<Int>): List<Pair<String, List<Int>>> {
    val full = if (today) listOf("Next class" to periods.take(1), "Remaining classes" to periods)
        else listOf("All day" to periods)
    return full + listOf("Morning" to periods.filter { it in 1..3 }, "Afternoon" to periods.filter { it in 4..6 })
}

fun recovery(count: Count, target: Int, lessons: List<DatedLesson>): DatedLesson? =
    lessons.withIndex().firstOrNull { (i, _) -> count.add(i + 1, i + 1).reaches(target) }?.value

data class Scenario(val subject: Subject, val current: Count, val attend: Count, val skip: Count)

fun scenarios(
    counts: List<SubjectCount>, future: List<DatedLesson>, day: LocalDate, periods: Set<Int>,
    overrides: Map<String, TimetableSubjectMatch> = emptyMap()
): List<Scenario> =
    future.groupBy { match(requireNotNull(it.lesson.subject), counts, overrides) }.mapNotNull { (entry, lessons) ->
        entry ?: return@mapNotNull null
        val missed = lessons.count { it.date == day && it.lesson.period in periods }
        if (missed == 0) return@mapNotNull null
        Scenario(entry.subject, entry.count, entry.count.add(lessons.size, lessons.size),
            entry.count.add(lessons.size - missed, lessons.size))
    }

data class CreditBase(val credits: Double, val points: Double, val estimated: Boolean)
fun creditBase(semesters: List<Semester>): CreditBase? {
    val latest = semesters.maxByOrNull { it.number } ?: return null
    if (semesters.map { it.number }.sorted() != (1..latest.number).toList()) return null
    val total = semesters.sumOf { it.credits ?: return null }
    if (total <= 0) return null
    val official = latest.cumulativePoints
    return CreditBase(total, official ?: (latest.cgpa ?: return null) * total, official == null)
}

data class Goal(val required: Double, val maximum: Double)
data class Projection(val running: List<Double>, val immediate: Goal, val average: Goal, val next: Goal)

fun project(base: CreditBase, credits: List<Double>, sliders: List<Double>, target: Double): Projection? {
    if (credits.isEmpty() || credits.size != sliders.size || credits.any { it <= 0 || !it.isFinite() } ||
        sliders.any { it !in 0.0..10.0 } || target !in 0.0..10.0) return null
    var points = base.points
    var weight = base.credits
    val running = credits.indices.map { i ->
        points += credits[i] * sliders[i]
        weight += credits[i]
        points / weight
    }
    val first = credits.first()
    val all = credits.sum()
    val other = credits.indices.drop(1).sumOf { credits[it] * sliders[it] }
    fun goal(future: Double, adjustable: Double, fixed: Double = 0.0) = Goal(
        ((target * (base.credits + future) - base.points - fixed) / adjustable).coerceAtLeast(0.0),
        (base.points + fixed + 10 * adjustable) / (base.credits + future)
    )
    return Projection(running, goal(first, first), goal(all, all), goal(all, first, other))
}

fun Int.weekdayName(): String = DayOfWeek.of(this).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
