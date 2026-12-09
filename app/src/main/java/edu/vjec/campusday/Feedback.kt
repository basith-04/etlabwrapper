package edu.vjec.campusday

import java.security.MessageDigest
import kotlinx.serialization.Serializable

@Serializable
enum class SurveyAvailability { OPEN, COMPLETED, EXPIRED, UNKNOWN }

@Serializable
enum class FeedbackStatus { PENDING, SUBMITTED, EXPIRED, NEEDS_REVIEW }

@Serializable
data class FeedbackEntry(
    val id: String,
    val teacher: String,
    val subject: String,
    val semester: String?,
    val link: String?,
    val status: FeedbackStatus,
    val deadline: Long? = null
) {
    fun open(now: Long) = status == FeedbackStatus.PENDING && (deadline == null || now < deadline)

    internal fun sameAssignment(other: FeedbackEntry) =
        teacher == other.teacher && subject == other.subject && semester == other.semester
}

@Serializable
data class TeacherSurvey(
    val id: String,
    val name: String,
    val deadline: Long?,
    val availability: SurveyAvailability,
    val entries: List<FeedbackEntry> = emptyList(),
    val detailsKnown: Boolean = false,
    val checkedAt: Long? = null
) {
    fun open(now: Long) = availability == SurveyAvailability.OPEN && (deadline == null || now < deadline)
    fun pending(now: Long) = entries.count { it.open(now) }
    fun completed() = availability == SurveyAvailability.COMPLETED ||
        (detailsKnown && entries.isNotEmpty() && entries.all { it.status == FeedbackStatus.SUBMITTED })
    fun actionable(now: Long) = open(now) && !completed() &&
        (!detailsKnown || entries.any { it.open(now) || (it.status == FeedbackStatus.NEEDS_REVIEW && (it.deadline == null || now < it.deadline)) })

    internal fun replacement(previous: TeacherSurvey, entry: FeedbackEntry): FeedbackEntry? =
        entries.singleOrNull { it.id == entry.id }
            ?: entries.singleOrNull { entry.sameAssignment(it) }
                ?.takeIf { previous.entries.count(entry::sameAssignment) == 1 }
}

@Serializable
data class FeedbackDraft(val signature: String, val answers: Map<String, String>)

@Serializable
data class FeedbackAttempt(val survey: String, val entry: FeedbackEntry, val uniqueAssignment: Boolean)

@Serializable
enum class FeedbackBatchState { RUNNING, PAUSED, COMPLETE }

@Serializable
data class FeedbackProgress(
    val survey: String,
    val total: Int,
    val submitted: Set<String> = emptySet(),
    val targets: Set<String> = emptySet(),
    val state: FeedbackBatchState = FeedbackBatchState.RUNNING
)

@Serializable
data class FeedbackData(
    val rating: Int? = null,
    val surveys: List<TeacherSurvey> = emptyList(),
    val checkedAt: Long? = null,
    val drafts: Map<String, FeedbackDraft> = emptyMap(),
    val attempts: Map<String, FeedbackAttempt> = emptyMap(),
    val progress: FeedbackProgress? = null
) {
    fun shortcut(now: Long) = surveys.filter { it.actionable(now) }.minByOrNull { it.deadline ?: Long.MAX_VALUE }

    internal fun hasUnconfirmed(survey: String, entry: FeedbackEntry) =
        attempts.values.any { attempt -> attempt.survey == survey &&
            (attempt.entry.id == entry.id || attempt.entry.sameAssignment(entry)) }

    internal fun updateSurvey(survey: TeacherSurvey): FeedbackData {
        val updated = if (surveys.any { it.id == survey.id }) surveys.map { if (it.id == survey.id) survey else it }
            else surveys + survey
        return copy(surveys = updated).reconcile(survey)
    }

    internal fun reconcile(survey: TeacherSurvey): FeedbackData {
        val confirmed = attempts.filterValues { attempt ->
            if (attempt.survey != survey.id) false else {
                val updated = survey.entries.singleOrNull { it.id == attempt.entry.id }
                    ?: survey.entries.filter { attempt.entry.sameAssignment(it) }.singleOrNull()
                        ?.takeIf { attempt.uniqueAssignment }
                updated?.status == FeedbackStatus.SUBMITTED
            }
        }.keys
        if (confirmed.isEmpty()) return this
        val batch = progress?.takeIf { it.survey == survey.id }
        return copy(attempts = attempts - confirmed, drafts = drafts - confirmed,
            progress = batch?.let {
                val done = it.submitted + confirmed.intersect(it.targets)
                it.copy(submitted = done, state = if (done.size == it.total) FeedbackBatchState.COMPLETE else it.state)
            } ?: progress)
    }
}

@Serializable
data class RetainedFeedback(val accountKey: String, val data: FeedbackData)

internal fun feedbackKey(survey: String, entry: String): String = feedbackDigest(survey, entry)

internal fun feedbackDigest(vararg values: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (value in values) {
        hash.update(value.length.toString().toByteArray(Charsets.UTF_8))
        hash.update(0)
        hash.update(value.toByteArray(Charsets.UTF_8))
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

internal enum class FeedbackQuestionType { CHOICE, TEXT }

internal data class FeedbackOption(val label: String, val value: String, val rating: Int?)

internal data class FeedbackQuestion(
    val name: String,
    val label: String,
    val type: FeedbackQuestionType,
    val required: Boolean,
    val options: List<FeedbackOption> = emptyList(),
    val initial: String = "",
    val minLength: Int = 0,
    val maxLength: Int = 4000
) {
    fun ratingValue(rating: Int): String? {
        if (options.size != 5 || options.map { it.rating }.toSet() != (1..5).toSet()) return null
        return options.singleOrNull { it.rating == rating }?.value
    }

    fun error(answer: String?): String? {
        if (answer.isNullOrBlank()) return if (required) "Required" else null
        if (type == FeedbackQuestionType.CHOICE) return if (options.none { it.value == answer }) "Choose an answer" else null
        return if (answer.length !in minLength..maxLength) "Check the answer length" else null
    }
}

internal data class FeedbackForm(
    val questions: List<FeedbackQuestion>,
    val signature: String
) {
    fun defaults() = questions.filter { it.initial.isNotEmpty() }.associate { it.name to it.initial }

    fun errors(answers: Map<String, String>) = questions.mapNotNull { question ->
        question.error(answers[question.name])?.let { question.name to it }
    }.toMap()

    fun applyRating(answers: Map<String, String>, rating: Int) = answers + questions.mapNotNull { question ->
        question.ratingValue(rating)?.let { question.name to it }
    }

    fun quickReason(draft: FeedbackDraft?): String? {
        if (draft != null) return "Has an edited draft"
        if (questions.any { it.initial.isNotBlank() }) return "ETLab already filled some answers"
        if (questions.any { it.type == FeedbackQuestionType.TEXT && it.required }) return "Requires a written answer"
        val choices = questions.filter { it.type == FeedbackQuestionType.CHOICE }
        if (choices.isEmpty() || choices.any { it.ratingValue(1) == null }) return "Uses a different rating scale"
        return null
    }
}

internal data class CheckedFeedback(
    val entry: FeedbackEntry,
    val signature: String? = null,
    val issue: String? = null
)

internal data class SurveyReview(val survey: TeacherSurvey, val forms: List<CheckedFeedback>, val at: Long, val epoch: Long) {
    fun eligible() = forms.filter { it.issue == null && it.signature != null }
        .associate { it.entry.id to requireNotNull(it.signature) }
}

internal enum class FormOutcome { CONFIRMED, PAUSED }

internal suspend fun runFeedbackSequence(
    entries: List<String>,
    canStart: () -> Boolean,
    submit: suspend (String) -> FormOutcome
): Int {
    var confirmed = 0
    for (entry in entries) {
        if (!canStart() || submit(entry) != FormOutcome.CONFIRMED) break
        confirmed++
    }
    return confirmed
}

internal class FeedbackAccountChanged : Exception()
internal class FeedbackStorageFailure : Exception()

internal fun feedbackAfterLogin(previous: Snapshot, account: String?): Snapshot {
    val retained = previous.surveyAccountKey?.let { RetainedFeedback(it, previous.feedback) } ?: previous.retainedFeedback
    return bindFeedbackAccount(establishedLogin().copy(retainedFeedback = retained), account)
}

internal fun bindFeedbackAccount(snapshot: Snapshot, account: String?): Snapshot {
    if (account == null) return snapshot
    val retained = snapshot.retainedFeedback?.takeIf { it.accountKey == account }?.data
    return snapshot.copy(surveyAccountKey = account, retainedFeedback = null,
        feedback = retained?.copy(
            rating = snapshot.feedback.rating ?: retained.rating,
            surveys = snapshot.feedback.surveys.ifEmpty { retained.surveys },
            checkedAt = snapshot.feedback.checkedAt ?: retained.checkedAt,
            drafts = retained.drafts + snapshot.feedback.drafts,
            attempts = retained.attempts + snapshot.feedback.attempts,
            progress = snapshot.feedback.progress ?: retained.progress
        ) ?: snapshot.feedback)
}
