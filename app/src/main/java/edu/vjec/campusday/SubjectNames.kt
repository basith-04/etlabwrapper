package edu.vjec.campusday

import java.util.Locale
import kotlinx.serialization.Serializable

// VJEC Semester VI CSE curriculum and open electives, 2024 scheme. ETLab determines enrollment.
private val curriculumNames = mapOf(
    "PCCST601" to "Compiler Design",
    "PCCST602" to "Advanced Computing Systems",
    "PBCST604" to "Fundamentals of Cyber Security",
    "GAEST605" to "Design Thinking and Product Development",
    "PCCSL607" to "Systems Lab",
    "PCCSP608" to "Mini Project",
    "PECST631" to "Software Testing",
    "PECST632" to "Deep Learning",
    "PECST633" to "Wireless and Mobile Computing",
    "PECST634" to "Advanced Database Systems",
    "PECST635" to "Cloud Computing",
    "PECST636" to "Digital Image Processing",
    "PECST637" to "Fundamentals of Cryptography",
    "PECST638" to "Quantum Computing",
    "PECST639" to "Randomized Algorithms",
    "PECST695" to "Mobile Application Development",
    "OECST611" to "Data Structures",
    "OECST612" to "Data Communication",
    "OECST613" to "Foundations of Cryptography",
    "OECST614" to "Machine Learning for Engineers",
    "OECST615" to "Object Oriented Programming",
    "OECET611" to "Introduction to Construction Engineering",
    "OECET612" to "Environmental Laws and Policy",
    "OECET613" to "Disaster Management",
    "OECET614" to "Environmental Impact Assessment",
    "OECET615" to "Structural Geology",
    "OEECT611" to "Entertainment Electronics",
    "OEECT612" to "Computer Networks",
    "OEECT613" to "Biomedical Engineering",
    "OEEET611" to "Introduction to Control Systems",
    "OEEET612" to "Energy Management",
    "OEEET613" to "Renewable Energy Systems",
    "OEMET611" to "Introduction to Business Analytics",
    "OEMET612" to "Quantitative Techniques for Engineers",
    "OEMET613" to "Automotive Technology",
    "OEMET614" to "Renewable Energy Engineering",
    "OEMET615" to "Quality Engineering and Management",
    "OEMET616" to "Additive Manufacturing",
    "OEMET617" to "Solar Energy Conservation Systems",
)

internal fun courseKey(value: String) = value.uppercase(Locale.ROOT).filter(Char::isLetterOrDigit)

private const val deliveryTypes = """theory|practical|practice|tutorial|theory\s*(?:[/+&]|and)\s*practical|t\s*[/+]\s*p|t|p"""
private val delivery = Regex(
    """(?i)\s*(?:[(\[]\s*(?:$deliveryTypes)(?=\s*[/+&:–—-]|\s*[)\]])|[-–—:]\s*(?:$deliveryTypes)(?=\s*[-–—:(\[]|\s*$)).*$"""
)
private val labLabel = Regex("""(?i)\blaboratory\b""")
private val taggedCode = Regex("""(?i)(?:[\[(]\s*([a-z]{3,10}\s*[0-9]{2,5}[a-z]?)\s*[\])])""")

internal fun subjectNameKey(value: String): String {
    val clean = value.replace(delivery, "").replace(taggedCode, "").replace(labLabel, "lab").replace("&", " and ")
    val normalized = courseKey(clean)
    return when (normalized) {
        "MINIPROJECTSOCIALLYRELEVANTPROJECT" -> "MINIPROJECT"
        "DESIGNTHINKINGANDPRODUCTDEVELOPMENTGROUPSPECIFICSYLLABUS" -> "DESIGNTHINKINGANDPRODUCTDEVELOPMENT"
        else -> normalized
    }
}

@Serializable
data class TimetableSubjectMatch(val name: String, val attendanceCode: String)

internal fun timetableSubjectKey(subject: Subject): String =
    "${subject.code?.let(::courseKey).orEmpty()}:${subjectNameKey(subject.name)}"

internal fun embeddedCourseCodes(subject: Subject): Set<String> =
    taggedCode.findAll(subject.name).map { courseKey(it.groupValues[1]) }.toSet()

internal fun Snapshot.withTimetableSubjectMatch(subject: Subject, code: String?): Snapshot {
    val key = timetableSubjectKey(subject)
    if (code == null) return copy(timetableSubjectMatches = timetableSubjectMatches - key)
    val normalizedCode = courseKey(code)
    if (attendance?.value?.subjects.orEmpty().none { it.subject.code?.let(::courseKey) == normalizedCode }) return this
    return copy(timetableSubjectMatches = timetableSubjectMatches +
        (key to TimetableSubjectMatch(subject.name, normalizedCode)))
}

internal fun Snapshot.attendanceSubjects(): List<SubjectCount> {
    val known = results?.value.orEmpty().flatMap { it.grades }.map { it.subject } +
        timetable?.value?.lessons.orEmpty().mapNotNull { it.subject }
    val byCode = known.filter { it.code != null && courseKey(it.name) != courseKey(requireNotNull(it.code)) }
        .groupBy { courseKey(requireNotNull(it.code)) }
    return attendance?.value?.subjects.orEmpty().map { entry ->
        val code = entry.subject.code?.let(::courseKey) ?: return@map entry
        val portalName = entry.subject.name.takeUnless { courseKey(it) == code }
        val otherName = byCode[code]?.distinctBy { subjectNameKey(it.name) }?.singleOrNull()?.name
        val confirmedName = timetableSubjectMatches.values.firstOrNull { it.attendanceCode == code }?.name
        val name = subjectNames[code] ?: portalName ?: otherName ?: curriculumNames[code] ?: confirmedName ?: entry.subject.name
        entry.copy(subject = entry.subject.copy(name = name))
    }
}

internal fun Snapshot.withSubjectName(code: String, name: String?): Snapshot {
    val key = courseKey(code)
    if (name == null) return copy(subjectNames = subjectNames - key)
    if (attendanceSubjects().any {
        it.subject.code?.let(::courseKey) != key && subjectNameKey(it.subject.name) == subjectNameKey(name)
    }) return this
    return copy(subjectNames = subjectNames + (key to name))
}

internal fun Snapshot.nextSimulatableDay(now: java.time.ZonedDateTime): java.time.LocalDate? =
    future(now, java.time.LocalDate.parse(term.end))
        .firstOrNull { it.date > now.withZoneSameInstant(campusZone).toLocalDate() }?.date
