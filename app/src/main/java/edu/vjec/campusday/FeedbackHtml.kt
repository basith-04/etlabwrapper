package edu.vjec.campusday

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.FormElement
import org.jsoup.nodes.TextNode

internal const val surveysUrl = "$portalOrigin/survey/user/viewall"

internal fun surveyUri(raw: String): URI? = portalUri(raw)?.takeIf {
    val path = it.rawPath.orEmpty()
    path.startsWith("/survey/") && it.normalize().rawPath == path &&
        '%' !in path && '\\' !in path && it.rawFragment == null
}

private fun label(value: String) = value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()

private val surveyNames = setOf("survey", "survey name", "survey title", "name of survey", "title", "name")
private val categoryNames = setOf("type", "survey type", "category", "survey category")
private val stateNames = setOf("status", "survey status", "completion status", "feedback status")
private val deadlineNames = setOf("deadline", "end date", "closing date", "last date", "due date", "available until", "ends on")
private val teacherNames = setOf("teacher", "faculty", "staff", "teacher name", "faculty name", "name of teacher")
private val subjectNames = setOf("subject", "subject name", "course", "course name", "subject course")
private val semesterNames = setOf("semester", "sem")
private val detailActions = setOf("do the survey", "view survey", "survey details", "view details", "start survey")
private val formActions = setOf("answer questions", "answer the questions", "answer survey questions", "give feedback")
private val submitActions = setOf("submit answers", "submit feedback", "submit survey")
private val emptySurveyLabels = setOf("no surveys", "no surveys available", "no surveys found", "no active surveys",
    "no surveys assigned", "no teacher feedback surveys", "no teacher evaluation surveys")
private val emptyFormsLabels = setOf("no forms", "no forms available", "no teachers assigned", "no feedback forms assigned")
private val missing = setOf("", "-", "–", "—")
private val inlineSurveyType = Regex("(?i)^survey\\s+type\\s*[:–→-]\\s*(.+)$")

private data class FeedbackTable(val headings: List<String>, val rows: List<List<Element>>) {
    fun has(keys: Set<String>) = headings.any { it in keys }
    fun value(row: List<Element>, keys: Set<String>) = row.getOrNull(headings.indexOfFirst { it in keys })?.text().orEmpty()
}

private fun Document.feedbackTables(): List<FeedbackTable> = select("table").mapNotNull { table ->
    val rows = table.select("tr").filter { it.closest("table") === table }
        .map { row -> row.children().filter { it.tagName() in setOf("th", "td") } }
        .filter { it.isNotEmpty() }
    val header = rows.indexOfFirst { row -> row.count { it.tagName() == "th" } >= 2 }
    if (header < 0) return@mapNotNull null
    FeedbackTable(rows[header].map { label(it.text()) }, rows.drop(header + 1))
}

private fun teacherEvaluation(value: String): Boolean {
    val text = label(value)
    return Regex("\\b(teacher|faculty|staff|teaching)\\b").containsMatchIn(text) &&
        Regex("\\b(feedback|evaluation|assessment|appraisal|survey|performance)\\b").containsMatchIn(text)
}

private fun surveyLink(anchors: List<Element>, labels: Set<String>): String? {
    val links = anchors.filter { label(it.text()) in labels }
        .map { surveyUri(it.absUrl("href"))?.toASCIIString() ?: throw ChangedMarkup() }.distinct()
    if (links.size > 1) throw ChangedMarkup()
    return links.singleOrNull()
}

internal data class FeedbackQuestionNavigation(val action: String, val referrer: String, val fields: List<Pair<String, String>>)

private fun questionNavigation(
    button: Element, forms: List<FormElement>, referrer: String
): FeedbackQuestionNavigation? {
    // ETLab places the form outside the table row. Jsoup retains the HTML form ownership.
    val form = forms.singleOrNull { candidate -> candidate.elements().any { it === button } } ?: return null
    if (label(button.text()) != "answer questions" || !form.attr("method").equals("post", true) ||
        form.attr("enctype").lowercase(Locale.ROOT) !in setOf("", "application/x-www-form-urlencoded") ||
        form.hasAttr("onsubmit") || form.hasAttr("target") || button.hasAttr("onclick") ||
        listOf("form", "formaction", "formmethod", "formenctype", "formtarget").any(button::hasAttr) ||
        button.hasAttr("disabled") || button.closest("fieldset[disabled]") != null) return null
    val action = surveyUri(form.absUrl("action"))?.takeIf {
        it.path == "/survey/user/answer" || it.path.startsWith("/survey/user/answer/")
    } ?: return null
    if (form.id().isNotEmpty() && form.ownerDocument()?.select("[form]")?.any { it.attr("form") == form.id() } == true) return null
    val fields = form.elements().map { control ->
        if (control !== button && (!control.normalName().equals("input") || !control.attr("type").equals("hidden", true) ||
                control.hasAttr("disabled") || control.hasAttr("form") || control.closest("fieldset[disabled]") != null)) return null
        val name = control.attr("name").takeIf { it.isNotBlank() } ?: return null
        name to control.attr("value")
    }
    if (fields.size < 2 || fields.map { it.first }.distinct().size != fields.size) return null
    return FeedbackQuestionNavigation(action.toASCIIString(), referrer, fields)
}

private fun availability(status: String, link: String?, deadlineUnknown: Boolean): SurveyAvailability = when (label(status)) {
    "completed", "submitted", "finished", "done", "survey completed" -> SurveyAvailability.COMPLETED
    "expired", "closed", "inactive", "not active" -> SurveyAvailability.EXPIRED
    "", "open", "active", "pending", "in progress", "ongoing", "not completed" ->
        if (link != null && !deadlineUnknown) SurveyAvailability.OPEN else SurveyAvailability.UNKNOWN
    else -> SurveyAvailability.UNKNOWN
}

private val dateStyles = listOf("uuuu-M-d", "d/M/uuuu", "d-M-uuuu", "d.M.uuuu", "d MMM uuuu", "d-MMM-uuuu",
    "d MMMM uuuu", "MMM d, uuuu")
private val dateFormats = dateStyles.map {
    DateTimeFormatter.ofPattern(it, Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
}
private val dateTimes = dateStyles.flatMap { date ->
    listOf(" H:mm", " H:mm:ss", " h:mm a", " 'at' h:mm a").map {
        DateTimeFormatter.ofPattern(date + it, Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
    }
}

internal fun feedbackDeadline(raw: String): Long? {
    val value = raw.trim().replace(Regex("(?i)^(?:deadline|closing date|last date|end date|due date|ends on)\\s*[:–-]\\s*"), "")
    return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).atZone(campusZone).toInstant().toEpochMilli() }.getOrNull()
        ?: dateTimes.firstNotNullOfOrNull {
            runCatching { LocalDateTime.parse(value, it).atZone(campusZone).toInstant().toEpochMilli() }.getOrNull()
        } ?: dateFormats.firstNotNullOfOrNull {
            runCatching { LocalDate.parse(value, it).plusDays(1).atStartOfDay(campusZone).toInstant().toEpochMilli() - 1 }.getOrNull()
        }
}

private fun makeSurvey(name: String, rawDeadline: String, state: String, link: String?, knownLink: String? = link): TeacherSurvey {
    if (name.isBlank()) throw ChangedMarkup()
    val deadline = feedbackDeadline(rawDeadline)
    return TeacherSurvey(knownLink ?: "closed:" + feedbackDigest(name, rawDeadline), name, deadline,
        availability(state, link, rawDeadline.trim() !in missing && deadline == null))
}

internal data class SurveyListing(val survey: TeacherSurvey, val needsDetailType: Boolean)

private fun listing(name: String, category: String, rawDeadline: String, status: String,
    anchors: List<Element>): SurveyListing? {
    val explicitType = category.trim() !in missing
    val knownTeacher = if (explicitType) teacherEvaluation(category) else teacherEvaluation(name)
    if (explicitType && !knownTeacher) return null
    val actions = if (knownTeacher) detailActions else setOf("do the survey")
    val link = surveyLink(anchors, actions)
    if (!knownTeacher && link == null) return null
    return SurveyListing(makeSurvey(name, rawDeadline, status, link), needsDetailType = !knownTeacher)
}

// The portal catalog is replaced only after all the applicable detail reads succeed.
internal fun discoverTeacherSurveys(
    listings: List<SurveyListing>, cached: List<TeacherSurvey>, now: Long,
    readDetail: (SurveyListing) -> TeacherSurvey?
): List<TeacherSurvey> = listings.mapNotNull { row ->
    val survey = row.survey
    if (survey.open(now)) readDetail(row)
    else if (!row.needsDetailType) survey
    else cached.singleOrNull { it.id == survey.id }?.copy(name = survey.name,
        deadline = survey.deadline, availability = survey.availability)
}

internal object FeedbackHtml {
    fun surveys(doc: Document): List<SurveyListing> {
        val tables = doc.feedbackTables().filter { it.has(surveyNames) && (it.has(categoryNames) || it.has(stateNames) ||
            it.has(deadlineNames) || it.has(setOf("action", "actions"))) }
        val surveys = mutableListOf<SurveyListing>()
        if (tables.isNotEmpty()) {
            for (table in tables) for (row in table.rows) {
                if (row.size == 1 && label(row.single().text()) in emptySurveyLabels) continue
                if (row.size != table.headings.size) throw ChangedMarkup()
                val name = table.value(row, surveyNames)
                if (name.isBlank()) throw ChangedMarkup()
                val category = table.value(row, categoryNames)
                val anchors = row.flatMap { it.select("a[href]") }
                listing(name, category, table.value(row, deadlineNames), table.value(row, stateNames), anchors)
                    ?.let(surveys::add)
            }
        } else {
            val rows = doc.select("a[href]").filter { label(it.text()) in detailActions }
            for (anchor in rows) {
                val container = anchor.closest(".card,.panel,.well,li,tr") ?: continue
                val title = container.selectFirst(".card-title,.panel-title,h2,h3,h4,h5,[data-survey-title]")?.text().orEmpty()
                val category = container.selectFirst(".category,[data-survey-category]")?.text().orEmpty()
                if (title.isBlank()) continue
                val deadline = container.selectFirst("time[datetime]")?.attr("datetime")
                    ?: container.selectFirst(".deadline,[data-deadline]")?.let { it.attr("data-deadline").ifBlank { it.text() } }.orEmpty()
                listing(title, category, deadline, container.selectFirst(".status")?.text().orEmpty(), listOf(anchor))
                    ?.let(surveys::add)
            }
            if (surveys.isEmpty() && doc.select("p,.empty,.alert,td").none { label(it.text()) in emptySurveyLabels }) {
                throw ChangedMarkup()
            }
        }
        if (surveys.map { it.survey.id }.distinct().size != surveys.size) throw ChangedMarkup()
        return surveys
    }

    fun teacherDetail(doc: Document, listing: SurveyListing,
        onNavigation: (String, FeedbackQuestionNavigation) -> Unit = { _, _ -> }): TeacherSurvey? {
        val types = doc.select("th,td,dt,label,b,strong,div,span,p").mapNotNull { element ->
            val inline = inlineSurveyType.matchEntire(element.ownText().trim())
            if (inline != null) return@mapNotNull inline.groupValues[1].trim()
            if (label(element.ownText()) != "survey type") return@mapNotNull null
            val container = element.parent()?.takeIf { label(it.text()) == "survey type" }
            val value = element.nextElementSibling() ?: container?.nextElementSibling()
            value?.text()?.trim()?.takeUnless { it in missing }
        }.distinctBy(::label)
        if (types.size > 1) throw ChangedMarkup()
        val type = types.singleOrNull()
        if (type == null && listing.needsDetailType) throw ChangedMarkup()
        if (type != null && !teacherEvaluation(type)) return null
        return detail(doc, listing.survey, onNavigation)
    }

    fun detail(doc: Document, survey: TeacherSurvey,
        onNavigation: (String, FeedbackQuestionNavigation) -> Unit = { _, _ -> }): TeacherSurvey {
        val tables = doc.feedbackTables().filter { it.has(teacherNames) && it.has(subjectNames) }
        if (tables.isEmpty()) {
            if (doc.select("p,.empty,.alert,td").any { label(it.text()) in emptyFormsLabels }) {
                return survey.copy(entries = emptyList(), detailsKnown = true)
            }
            throw ChangedMarkup()
        }
        val semester = doc.selectFirst(".semester,[data-semester]")?.let { it.attr("data-semester").ifBlank { it.text() } }
        val forms = doc.select("form").filterIsInstance<FormElement>()
        val referrer = surveyUri(doc.location())?.toASCIIString()
        val entries = tables.flatMap { table ->
            table.rows.mapNotNull { row ->
                if (row.size == 1 && label(row.single().text()) in emptyFormsLabels) return@mapNotNull null
                if (row.size != table.headings.size) throw ChangedMarkup()
                val teacher = table.value(row, teacherNames)
                val subject = table.value(row, subjectNames)
                if (teacher.isBlank() || subject.isBlank()) throw ChangedMarkup()
                val term = table.value(row, semesterNames).ifBlank { semester.orEmpty() }.ifBlank { null }
                val anchors = row.flatMap { it.select("a[href]") }
                val hasAnswerLink = anchors.any { label(it.text()) in formActions }
                val buttons = row.flatMap { it.select("button[type=submit]") }.filter { label(it.text()) in formActions }
                val answer = if (buttons.isEmpty()) {
                    try { surveyLink(anchors, formActions) } catch (_: ChangedMarkup) { null }
                } else null
                val navigation = if (referrer != null && !hasAnswerLink) {
                    buttons.singleOrNull()?.let { questionNavigation(it, forms, referrer) }
                } else null
                val view = surveyLink(anchors, setOf("view answers", "view feedback"))
                val state = label(table.value(row, stateNames).ifBlank {
                    row.lastOrNull()?.text().orEmpty()
                })
                val rawDeadline = table.value(row, deadlineNames).trim()
                val deadline = feedbackDeadline(rawDeadline)
                val status = when (state) {
                    "submitted", "completed", "answered", "done", "feedback submitted", "survey completed" -> FeedbackStatus.SUBMITTED
                    "closed", "expired" -> FeedbackStatus.EXPIRED
                    "", "pending", "open", "active", "not answered", "not submitted", "not completed",
                    "incomplete", "answer questions", "answer the questions", "answer survey questions", "give feedback" ->
                        if ((answer == null && navigation == null) || (rawDeadline !in missing && deadline == null)) FeedbackStatus.NEEDS_REVIEW
                        else FeedbackStatus.PENDING
                    else -> FeedbackStatus.NEEDS_REVIEW
                }
                val rowId = row.first().parent()?.let { it.attr("data-form-id").ifBlank { it.attr("data-id") } }
                    ?.takeIf { it.isNotBlank() }
                val id = rowId?.let { "id:$it" } ?: answer ?: view ?: "row:" + feedbackDigest(teacher, subject, term.orEmpty())
                if (navigation != null && status == FeedbackStatus.PENDING) onNavigation(id, navigation)
                FeedbackEntry(id, teacher, subject, term, answer, status, deadline)
            }
        }
        if (entries.isEmpty() && doc.select("td,.empty,.alert").none { label(it.text()) in emptyFormsLabels }) throw ChangedMarkup()
        if (entries.map { it.id }.distinct().size != entries.size) throw ChangedMarkup()
        val deadlineElement = doc.selectFirst("time.deadline[datetime],.deadline,[data-deadline]")
        val text = deadlineElement?.let { it.attr("datetime").ifBlank { it.attr("data-deadline").ifBlank { it.text() } } }
        val deadline = text?.let(::feedbackDeadline) ?: survey.deadline
        val state = if (text != null && feedbackDeadline(text) == null) SurveyAvailability.UNKNOWN else survey.availability
        return survey.copy(deadline = deadline, availability = state, entries = entries, detailsKnown = true)
    }

    fun accountKey(doc: Document): String? {
        val admission = setOf("admission no", "admission number", "admission reg no", "admission register no",
            "admission registration no", "admission no number", "adm reg no", "admn reg no", "adm no", "admn no")
        val candidates = doc.feedbackTables().filter { it.has(admission) && it.has(setOf("roll no", "roll number")) &&
            it.has(setOf("name", "student name")) && it.has(setOf("percentage")) }
        val table = candidates.singleOrNull() ?: return null
        val row = table.rows.singleOrNull()?.takeIf { it.size == table.headings.size } ?: return null
        val value = table.value(row, admission).trim().uppercase(Locale.ROOT)
        if (!value.matches(Regex("[A-Z0-9][A-Z0-9 /_-]{2,40}")) || value.none(Char::isDigit)) return null
        return feedbackDigest("vjec.etlab.app/admission", value)
    }

    fun questionPage(doc: Document, navigation: FeedbackQuestionNavigation, entry: FeedbackEntry): PreparedFeedback? {
        if (surveyUri(doc.location())?.toASCIIString() != navigation.action) return null
        val teacher = label(entry.teacher)
        val subject = label(entry.subject)
        if (teacher.isEmpty() || subject.isEmpty() || doc.select("h3").none {
                val heading = " ${label(it.text())} "
                " $teacher " in heading && " $subject " in heading
            }) return null
        return parseForm(doc, etlabQuestionList = true)
    }

    fun form(doc: Document): PreparedFeedback? = parseForm(doc, etlabQuestionList = false)

    private fun parseForm(doc: Document, etlabQuestionList: Boolean): PreparedFeedback? {
        val candidates = doc.select("form").mapNotNull { form ->
            val submits = form.select("button,input[type=submit],input[type=image]").filter {
                enabled(it) && it.attr("type").lowercase(Locale.ROOT) in setOf("", "submit") &&
                    label(it.text().ifBlank { it.attr("value") }) in submitActions
            }
            if (submits.size == 1) form to submits.single() else null
        }
        val (form, submit) = candidates.singleOrNull() ?: return null
        if (!form.attr("method").equals("post", true) ||
            form.attr("enctype").lowercase(Locale.ROOT) !in setOf("", "application/x-www-form-urlencoded") ||
            form.hasAttr("onsubmit") || submit.hasAttr("onclick") ||
            listOf("formaction", "formmethod", "formenctype", "formnovalidate", "formtarget").any(submit::hasAttr)
        ) return null
        val referrer = surveyUri(doc.location())?.toASCIIString() ?: return null
        val rawAction = form.attr("action").substringBefore('?')
        if (rawAction.split('/').any { it == "." || it == ".." }) return null
        val action = surveyUri(form.absUrl("action").ifBlank { referrer })?.toASCIIString() ?: return null
        if (form.id().isNotEmpty() && doc.select("[form]").any { it.attr("form") == form.id() && it.closest("form") !== form }) return null
        val questions = linkedMapOf<String, FeedbackQuestion>()
        val slots = mutableListOf<FeedbackSlot>()
        val processedRadios = mutableSetOf<String>()
        val controls = form.select("input,textarea,select,button,object").filter(::enabled)
        for (control in controls) {
            val name = control.attr("name")
            val tag = control.tagName()
            val type = control.attr("type").lowercase(Locale.ROOT).ifBlank { "text" }
            if (control === submit) {
                if (name.isNotEmpty()) slots += FeedbackSlot.Static(name, control.attr("value"))
                continue
            }
            if (tag == "button" || (tag == "input" && type in setOf("submit", "reset", "button"))) continue
            if (name.isBlank() || control.hasAttr("form") || control.hasAttr("pattern") || tag == "object") return null
            if (tag == "input" && type == "hidden") {
                slots += FeedbackSlot.Static(name, control.attr("value"))
                continue
            }
            if (tag == "input" && type == "radio") {
                val value = control.attr("value").ifBlank { if (control.hasAttr("value")) "" else "on" }
                if (value.isEmpty()) return null
                slots += FeedbackSlot.Radio(name, value)
                if (!processedRadios.add(name)) continue
                if (name in questions) return null
                val group = controls.filter {
                    it.tagName() == "input" && it.attr("type").equals("radio", true) && it.attr("name") == name
                }
                val question = radioQuestion(form, name, group, etlabQuestionList) ?: return null
                questions[name] = question
            } else if (tag == "select" && !control.hasAttr("multiple")) {
                if (name in questions) return null
                val question = selectQuestion(form, control, name) ?: return null
                questions[name] = question
                slots += FeedbackSlot.Answer(name, omitBlank = question.options.none { it.value.isEmpty() } &&
                    control.select("option").none { !it.hasAttr("disabled") && it.attr("value").isEmpty() })
            } else if (tag == "textarea" || tag == "input" && type == "text") {
                if (name in questions || control.hasAttr("readonly")) return null
                val listLabel = if (etlabQuestionList) etlabCommentLabel(form, control) else null
                val title = questionLabel(form, listOf(control), choice = false) ?: listLabel?.text() ?: return null
                val maxLength = lengthAttribute(control, "maxlength", 4000) ?: return null
                val minLength = lengthAttribute(control, "minlength", 0) ?: return null
                if (maxLength < minLength) return null
                val isRequired = required(control) || listLabel?.let { it.hasClass("required") || it.text().endsWith("*") } == true
                questions[name] = FeedbackQuestion(name, title, FeedbackQuestionType.TEXT, isRequired,
                    initial = if (tag == "textarea") control.wholeText() else control.attr("value"),
                    minLength = minLength, maxLength = maxLength)
                slots += FeedbackSlot.Answer(name)
            } else return null
        }
        val fields = questions.values.toList()
        if (fields.isEmpty()) return null
        val signature = feedbackDigest(action, submit.attr("name"), submit.attr("value"), *fields.flatMap { question ->
            listOf(question.name, question.label, question.type.name, question.required.toString(),
                question.minLength.toString(), question.maxLength.toString()) +
                question.options.flatMap { listOf(it.label, it.value) }
        }.toTypedArray())
        return PreparedFeedback(FeedbackForm(fields, signature), action, referrer, slots)
    }

    private fun enabled(control: Element) = !control.hasAttr("disabled") && control.closest("fieldset[disabled]") == null

    private fun lengthAttribute(control: Element, attribute: String, default: Int): Int? =
        if (!control.hasAttr(attribute)) default else control.attr(attribute).toIntOrNull()?.takeIf { it in 0..4000 }

    private fun required(control: Element): Boolean = control.hasAttr("required") ||
        control.attr("aria-required").equals("true", true) ||
        control.id().takeIf { it.isNotBlank() }?.let { id ->
            control.closest("form")?.select("label[for]")?.any { heading ->
                heading.attr("for") == id && (heading.hasClass("required") || heading.text().trim().endsWith("*"))
            }
        } == true ||
        control.closest("fieldset,.question,.form-group")?.let {
            it.hasClass("required") || it.attr("aria-required").equals("true", true) ||
                it.selectFirst("legend .required,.question-text .required,label .required,legend.required") != null
        } == true

    private fun inputLabel(form: Element, control: Element): String? {
        val id = control.id().takeIf { it.isNotEmpty() }
        return form.select("label[for]").singleOrNull { id != null && it.attr("for") == id }?.text()?.takeIf { it.isNotBlank() }
            ?: control.closest("label")?.text()?.takeIf { it.isNotBlank() }
            ?: control.attr("aria-label").takeIf { it.isNotBlank() }
    }

    private fun questionLabel(form: Element, controls: List<Element>, choice: Boolean): String? {
        val first = controls.first()
        val referenced = first.attr("aria-labelledby").split(Regex("\\s+")).filter { it.isNotBlank() }
            .mapNotNull { form.ownerDocument()?.getElementById(it)?.text() }.joinToString(" ")
        if (referenced.isNotBlank()) return referenced
        if (!choice || first.tagName() == "select") inputLabel(form, first)?.let { return it }
        val group = first.parents().firstOrNull { parent ->
            parent !== form && controls.all { it.parents().any { ancestor -> ancestor === parent } } &&
                (parent.tagName() in setOf("fieldset", "tr") || parent.hasClass("question") || parent.hasClass("form-group") ||
                    parent.hasClass("row") || parent.attr("role") == "radiogroup")
        } ?: return null
        group.attr("aria-label").takeIf { it.isNotBlank() }?.let { return it }
        val title = group.selectFirst("legend,.question-text,.question-label,.control-label,th")?.text()
            ?: group.children().firstOrNull { it.tagName() == "td" && it.select("input,select,textarea").isEmpty() }?.text()
        return title?.takeIf { it.isNotBlank() }
    }

    private fun rating(text: String): Int? {
        val normalized = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val words = mapOf("poor" to 1, "very poor" to 1, "fair" to 2, "below average" to 2,
            "average" to 3, "satisfactory" to 3, "good" to 4, "very good" to 4,
            "excellent" to 5, "outstanding" to 5)
        val numeric = Regex("^([1-5])(?:\\s*[-–—.:]\\s*([^0-9]+)|\\s*\\(([^0-9]+)\\)|\\s+([^0-9]+))?$")
            .matchEntire(normalized)
        if (numeric != null) {
            val number = numeric.groupValues[1].toInt()
            val descriptor = numeric.groupValues.drop(2).firstOrNull { it.isNotBlank() }?.trim()
            return number.takeIf { descriptor == null || words[descriptor] == number }
        }
        return words[normalized]
    }

    private fun radioQuestion(form: Element, name: String, group: List<Element>, etlabQuestionList: Boolean): FeedbackQuestion? {
        val etlabLabels = if (etlabQuestionList) etlabRadioLabels(form, group) else null
        val title = etlabLabels?.first ?: questionLabel(form, group, choice = true) ?: return null
        val optionLabels = etlabLabels?.second ?: group.map { inputLabel(form, it) ?: return null }
        val etlabScale = etlabLabels != null && optionLabels.map(::label).toSet() == etlabRatingScale.keys
        val options = group.map { radio ->
            if (radio.hasAttr("value")) radio.attr("value") else "on"
        }.zip(optionLabels) { value, text ->
            FeedbackOption(text, value, if (etlabScale) etlabRatingScale[label(text)] else rating(text))
        }
        if (options.size < 2 || options.map { it.value }.distinct().size != options.size ||
            group.count { it.hasAttr("checked") } > 1) return null
        return FeedbackQuestion(name, title, FeedbackQuestionType.CHOICE, required = true, options = options,
            initial = group.singleOrNull { it.hasAttr("checked") }?.let {
                if (it.hasAttr("value")) it.attr("value") else "on"
            }.orEmpty())
    }

    private val etlabRatingScale = mapOf(
        "1 poor" to 1, "2 average" to 2, "3 good" to 3, "4 very good" to 4, "5 excellent" to 5
    )

    private fun etlabListItem(form: Element, control: Element): Element? = control.closest("li")?.takeIf { item ->
        item.parent()?.normalName() == "ul" && item.parent()?.parent() === form
    }

    private fun etlabRadioLabels(form: Element, group: List<Element>): Pair<String, List<String>>? {
        val first = group.first()
        val item = etlabListItem(form, first) ?: return null
        val title = item.children().firstOrNull()?.takeIf { it.normalName() == "div" } ?: return null
        val choices = item.children().getOrNull(1)?.takeIf { it.normalName() == "div" } ?: return null
        if (item.childrenSize() != 2 || title.text().isBlank() || group.any { it.parent() !== choices }) return null
        val labels = group.map { radio ->
            if (radio.nextElementSibling()?.normalName() != "br") return null
            (radio.nextSibling() as? TextNode)?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        }
        return title.text() to labels
    }

    private fun etlabCommentLabel(form: Element, control: Element): Element? {
        val item = etlabListItem(form, control) ?: return null
        if (item.select("textarea,input:not([type=hidden]),select").singleOrNull() !== control) return null
        return item.children().singleOrNull { it.normalName() == "label" && it.text().isNotBlank() }
    }

    private fun selectQuestion(form: Element, select: Element, name: String): FeedbackQuestion? {
        val title = questionLabel(form, listOf(select), choice = true) ?: return null
        val enabledOptions = select.select("option").filter {
            !it.hasAttr("disabled") && it.closest("optgroup[disabled]") == null
        }
        val options = enabledOptions.mapNotNull {
            val value = if (it.hasAttr("value")) it.attr("value") else it.text()
            value.takeIf(String::isNotBlank)?.let { value -> FeedbackOption(it.text(), value, rating(it.text())) }
        }
        val explicit = select.select("option[selected]").singleOrNull()
        if (options.size < 2 || options.any { it.label.isBlank() } || options.map { it.value }.distinct().size != options.size ||
            select.select("option[selected]").size > 1) return null
        val first = explicit ?: enabledOptions.firstOrNull()
        val initial = first?.let { if (it.hasAttr("value")) it.attr("value") else it.text() }.orEmpty()
            .takeIf { value -> options.any { it.value == value } }.orEmpty()
        return FeedbackQuestion(name, title, FeedbackQuestionType.CHOICE, required = true, options = options, initial = initial)
    }
}

internal sealed interface FeedbackSlot {
    data class Static(val name: String, val value: String) : FeedbackSlot
    data class Answer(val name: String, val omitBlank: Boolean = false) : FeedbackSlot
    data class Radio(val name: String, val value: String) : FeedbackSlot
}

internal data class PreparedFeedback(
    val form: FeedbackForm,
    val action: String,
    val referrer: String,
    private val slots: List<FeedbackSlot>
) {
    fun payload(answers: Map<String, String>): List<Pair<String, String>> {
        if (form.errors(answers).isNotEmpty() || answers.keys.any { key -> form.questions.none { it.name == key } }) throw ChangedMarkup()
        return slots.mapNotNull { slot ->
            when (slot) {
                is FeedbackSlot.Static -> slot.name to slot.value
                is FeedbackSlot.Answer -> {
                    val value = answers[slot.name].orEmpty()
                    if (slot.omitBlank && value.isEmpty()) null else slot.name to value
                }
                is FeedbackSlot.Radio -> (slot.name to slot.value).takeIf { answers[slot.name] == slot.value }
            }
        }
    }
}
