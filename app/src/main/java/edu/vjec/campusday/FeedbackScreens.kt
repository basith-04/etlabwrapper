package edu.vjec.campusday

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal sealed interface FeedbackRoute {
    data object List : FeedbackRoute
    data class Survey(val id: String) : FeedbackRoute
    data class Form(val survey: String, val entry: FeedbackEntry) : FeedbackRoute
}

@Composable
internal fun TodayFeedbackCard(survey: TeacherSurvey, checkedAt: Long?, now: Long, open: () -> Unit) {
    Panel(Lavender) {
        Text("Teacher feedback", fontWeight = FontWeight.SemiBold)
        Text(survey.name, style = MaterialTheme.typography.titleMedium)
        val details = listOfNotNull(
            "${survey.pending(now)} pending".takeIf { survey.detailsKnown && survey.pending(now) > 0 },
            survey.deadline?.let { "Due ${it.fresh()}" }
        )
        if (details.isNotEmpty()) Body(details.joinToString(" · "))
        (survey.checkedAt ?: checkedAt)?.let { Body("ETLab status checked ${it.fresh()}") }
        TextButton(open) { Text("Open survey") }
    }
}

@Composable
internal fun FeedbackListScreen(
    data: FeedbackData, ui: FeedbackUi, now: Long, session: Session,
    refresh: () -> Unit, official: (String) -> Unit, open: (TeacherSurvey) -> Unit
) {
    val enabled = session == Session.ACTIVE && !ui.loading && !ui.submitting
    FeedbackNotice(ui)
    data.checkedAt?.let { Body("ETLab status checked ${it.fresh()}") }
    if (ui.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    for (survey in data.surveys.sortedBy { !it.actionable(now) }) {
        Panel {
            Title(survey.name)
            Body(surveySummary(survey, now))
            survey.deadline?.let { Body("Due ${it.fresh()}") }
            if (surveyUri(survey.id) != null || survey.detailsKnown) {
                TextButton({ open(survey) }, enabled = !ui.submitting) { Text("Open survey") }
            }
        }
    }
    if (data.surveys.isEmpty() && !ui.loading && ui.message == null) {
        Panel {
            Body(if (data.checkedAt == null) "Check ETLab for teacher feedback surveys."
                else "ETLab shows no teacher feedback surveys.")
        }
    }
    OutlinedButton(refresh, enabled = enabled) { Text("Refresh surveys") }
    TextButton({ official(surveysUrl) }, enabled = enabled) { Text("Open official ETLab surveys") }
}

@Composable
internal fun FeedbackSurveyScreen(
    id: String, data: FeedbackData, ui: FeedbackUi, now: Long, session: Session,
    coordinator: FeedbackCoordinator, official: (String) -> Unit, open: (FeedbackEntry) -> Unit
) {
    val survey = data.surveys.singleOrNull { it.id == id }
    val review = ui.review?.takeIf { it.survey.id == id }?.let { checked ->
        checked.copy(forms = checked.forms.filter { form ->
            val entry = survey?.entries?.singleOrNull { it.id == form.entry.id }
            entry?.open(now) == true && !data.hasUnconfirmed(id, entry) && feedbackKey(id, entry.id) !in data.drafts ||
                form.issue != null
        })
    }
    val btnEnabled = session == Session.ACTIVE && !ui.submitting && !ui.loading
    FeedbackNotice(ui)
    if (ui.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (survey == null) {
        Panel { Body("Survey details are unavailable.") }
        TextButton({ official(surveysUrl) }, enabled = btnEnabled) { Text("Open official ETLab surveys") }
        return
    }
    val openSurvey = survey.open(now) && !survey.completed()
    Panel {
        Title(survey.name)
        Body(surveySummary(survey, now))
        survey.deadline?.let { Body("Due ${it.fresh()}") }
        (survey.checkedAt ?: data.checkedAt)?.let { Body("ETLab status checked ${it.fresh()}") }
        if (surveyUri(id) != null) TextButton({ official(id) }, enabled = btnEnabled) { Text("Open official ETLab survey") }
    }
    data.progress?.takeIf { it.survey == id }?.let { progress ->
        Panel(Lavender) {
            Body("${progress.submitted.size} submitted · ${(progress.total - progress.submitted.size).coerceAtLeast(0)} remaining")
            if (ui.submitting) {
                if (ui.stopping) Body("Stopping after the current request…")
                OutlinedButton(coordinator::stop, enabled = !ui.stopping) { Text("Stop batch") }
            } else if (progress.state != FeedbackBatchState.COMPLETE) {
                Body("Check ETLab before starting the remaining forms.")
            }
        }
    }
    if (openSurvey) Panel(Lavender) {
        Title("Quick submit")
        Body("Choose the rating you want to use for eligible forms.")
        RatingChoices(data.rating, btnEnabled, coordinator::rating)
        if (data.rating != null) TextButton({ coordinator.rating(null) }, enabled = btnEnabled) { Text("Clear rating") }
        OutlinedButton({ coordinator.check(id) }, enabled = btnEnabled) {
            Text(if (review == null) "Check forms" else "Check forms again")
        }
        val rating = data.rating
        val count = review?.eligible()?.size ?: 0
        if (rating != null && review != null && count > 0) {
            val target = if (count == 1) "1 eligible form" else "all $count eligible forms"
            Button({ coordinator.sendAll(review, rating) }, enabled = btnEnabled) { Text("Submit $rating/5 for $target") }
        }
        if (review != null && count == 0) Body("No checked forms are eligible for Quick submit.")
    }
    val entries = survey.entries
    val issues = entries.associate { entry ->
        val key = feedbackKey(id, entry.id)
        val reason = when {
            entry.status == FeedbackStatus.SUBMITTED || entry.status == FeedbackStatus.EXPIRED -> null
            data.hasUnconfirmed(id, entry) -> "ETLab hasn’t confirmed the earlier submission."
            entry.status == FeedbackStatus.NEEDS_REVIEW -> "ETLab didn’t identify an open form."
            key in data.drafts -> "Has an edited draft"
            else -> review?.forms?.singleOrNull { it.entry.id == entry.id }?.issue
        }
        entry.id to reason
    }
    fun available(entry: FeedbackEntry) = openSurvey && entry.open(now) &&
        !data.hasUnconfirmed(id, entry)
    for (entry in entries.filter { issues[it.id] == null }) {
        FormListCard(entry, null, openSurvey && (entry.deadline == null || now < entry.deadline), btnEnabled, available(entry), open, official, id)
    }
    val reviewEntries = entries.filter { issues[it.id] != null }
    if (reviewEntries.isNotEmpty()) Title("Needs review")
    for (entry in reviewEntries) {
        FormListCard(entry, issues[entry.id], openSurvey && (entry.deadline == null || now < entry.deadline), btnEnabled, available(entry), open, official, id)
    }
}

@Composable
private fun FormListCard(entry: FeedbackEntry, issue: String?, openSurvey: Boolean, enabled: Boolean, canRate: Boolean,
    open: (FeedbackEntry) -> Unit, official: (String) -> Unit, surveyId: String) {
    Panel {
        Text(entry.teacher, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Body(listOfNotNull(entry.subject, entry.semester).joinToString(" · "))
        Text(when {
            entry.status == FeedbackStatus.SUBMITTED -> "Submitted"
            entry.status == FeedbackStatus.EXPIRED || !openSurvey -> "Closed"
            issue != null -> "Need review"
            else -> "Pending"
        })
        issue?.let { Body(it) }
        if (canRate) TextButton({ open(entry) }, enabled = enabled) { Text("Rate this teacher") }
        if (issue != null && openSurvey) {
            OfficialFeedbackForm(entry.link, surveyId, enabled, official)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedbackFormScreen(
    route: FeedbackRoute.Form, data: FeedbackData, ui: FeedbackUi, session: Session, now: Long,
    coordinator: FeedbackCoordinator, official: (String) -> Unit
) {
    val open = ui.openForm?.takeIf { it.survey == route.survey }
    val entry = open?.entry ?: route.entry
    val survey = data.surveys.singleOrNull { it.id == route.survey }
    val status = survey?.entries?.singleOrNull { it.id == entry.id }?.status ?: entry.status
    val attempt = data.hasUnconfirmed(route.survey, entry)
    val enabled = session == Session.ACTIVE && !ui.loading && !ui.submitting &&
        survey?.open(now) == true && status == FeedbackStatus.PENDING &&
        (entry.deadline == null || now < entry.deadline) && !attempt
    Panel {
        Title(entry.teacher)
        Body(listOfNotNull(entry.subject, entry.semester).joinToString(" · "))
    }
    FeedbackNotice(ui)
    if (ui.loading || ui.submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
    val form = open?.form
    if (form == null || !enabled && !ui.submitting) {
        Panel {
            when {
                status == FeedbackStatus.SUBMITTED -> Body("ETLab shows this feedback as submitted.")
                attempt -> Body("ETLab hasn’t confirmed the earlier submission. Review its status in the official form.")
                open?.reason != null -> Body(open.reason)
                ui.loading -> Body("Reading ETLab’s questions…")
                else -> Body("Review this form in ETLab.")
            }
            if (session == Session.ACTIVE && !ui.loading && !ui.submitting &&
                status != FeedbackStatus.SUBMITTED && survey?.open(now) == true) {
                OfficialFeedbackForm(entry.link, route.survey, true, official)
            }
            if (open?.form == null && enabled) {
                TextButton({ coordinator.open(route.survey, entry) }) { Text("Check form again") }
            }
        }
        return
    }
    val initialDraft = data.drafts[feedbackKey(route.survey, entry.id)]?.takeIf { it.signature == form.signature }
    val staleDraft = data.drafts[feedbackKey(route.survey, entry.id)]?.takeIf { it.signature != form.signature }
    var answers by remember(route, form.signature) { mutableStateOf(form.defaults() + initialDraft?.answers.orEmpty()) }
    var fill by remember(route, form.signature) { mutableStateOf<Int?>(null) }
    var attempted by remember(route, form.signature) { mutableStateOf(false) }
    fun edit(next: Map<String, String>) {
        answers = next
        coordinator.saveDraft(open, next)
    }
    if (staleDraft != null) {
        Panel {
            Body("ETLab changed this form. Your earlier draft is still saved. Review the official form before answering again.")
            OfficialFeedbackForm(entry.link, route.survey, enabled, official)
        }
        return
    }
    if (form.questions.any { it.ratingValue(1) != null }) Panel(Lavender) {
        Title("Apply a rating")
        RatingChoices(fill, enabled) { fill = it }
        fill?.let { rating ->
            OutlinedButton({ edit(form.applyRating(answers, rating)) }, enabled = enabled) {
                Text("Apply $rating/5 to all rating questions")
            }
        }
    }
    val errors = form.errors(answers)
    for (question in form.questions) {
        Panel {
            Text(question.label, fontWeight = FontWeight.Medium)
            Body(if (question.required) "Required" else "Optional")
            if (question.type == FeedbackQuestionType.CHOICE) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in question.options) {
                        FilterChip(selected = answers[question.name] == option.value, enabled = enabled,
                            onClick = { edit(answers + (question.name to option.value)) }, label = { Text(option.label) })
                    }
                }
            } else {
                OutlinedTextField(answers[question.name].orEmpty(), { answer ->
                    edit(answers + (question.name to answer.take(question.maxLength)))
                }, enabled = enabled, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Your answer") }, isError = attempted && question.name in errors)
            }
            if (attempted) errors[question.name]?.let { Text(it, color = AlertInk) }
        }
    }
    Button({
        attempted = true
        if (errors.isEmpty()) coordinator.sendOne(open, answers)
    }, enabled = enabled) { Text("Submit feedback") }
    if (attempted && errors.isNotEmpty()) Text("Answer the highlighted questions.", color = AlertInk)
    if (ui.message != null) TextButton({ coordinator.open(route.survey, entry) }, enabled = enabled) { Text("Check form again") }
    OfficialFeedbackForm(entry.link, route.survey, enabled, official)
}

@Composable
private fun OfficialFeedbackForm(link: String?, surveyId: String, enabled: Boolean, open: (String) -> Unit) {
    val url = link ?: surveyId.takeIf { surveyUri(it) != null } ?: return
    TextButton({ open(url) }, enabled = enabled) {
        Text(if (link == null) "Open official ETLab survey" else "Open official form")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RatingChoices(selected: Int?, enabled: Boolean, select: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..5).forEach { rating ->
            FilterChip(selected == rating, { select(rating) }, label = { Text("$rating/5") }, enabled = enabled)
        }
    }
}

@Composable
private fun FeedbackNotice(ui: FeedbackUi) {
    ui.message?.let { Panel { Body(it) } }
}

private fun surveySummary(survey: TeacherSurvey, now: Long): String = when {
    survey.completed() -> "Completed"
    survey.availability == SurveyAvailability.EXPIRED || survey.deadline?.let { now >= it } == true -> "Expired"
    !survey.open(now) -> "Status needs review"
    !survey.detailsKnown -> "Active · check progress"
    else -> "${survey.entries.count { it.status == FeedbackStatus.SUBMITTED }} submitted · ${survey.pending(now)} pending"
}
