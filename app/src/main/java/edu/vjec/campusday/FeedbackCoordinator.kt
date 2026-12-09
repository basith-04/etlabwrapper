package edu.vjec.campusday

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class EtlabFeedbackPortal(private val client: PortalClient) {
    fun list() = FeedbackHtml.surveys(client.surveyPage(surveysUrl))
    fun teacherDetail(row: SurveyListing): TeacherSurvey? = surveyForms(row)?.survey

    fun surveyForms(row: SurveyListing): SurveyForms? {
        val navigation = mutableMapOf<String, FeedbackQuestionNavigation>()
        val survey = FeedbackHtml.teacherDetail(client.surveyPage(row.survey.id), row) { id, action ->
            navigation[id] = action
        } ?: return null
        return SurveyForms(survey.copy(checkedAt = System.currentTimeMillis()), navigation)
    }

    fun detail(survey: TeacherSurvey): TeacherSurvey =
        FeedbackHtml.detail(client.surveyPage(survey.id), survey).copy(checkedAt = System.currentTimeMillis())

    fun form(forms: SurveyForms, entry: FeedbackEntry): PreparedFeedback? {
        val navigation = forms.navigation[entry.id]
        if (navigation != null) return FeedbackHtml.questionPage(client.surveyQuestions(navigation), navigation, entry)
        val link = entry.link ?: return null
        return FeedbackHtml.form(client.surveyPage(link))?.takeIf { it.referrer == link }
    }

    fun submit(form: PreparedFeedback, answers: Map<String, String>) = client.submitFeedback(form, answers)
}

// Navigation fields can contain a session token. Keep them with the current read, outside the snapshot.
internal data class SurveyForms(val survey: TeacherSurvey, val navigation: Map<String, FeedbackQuestionNavigation> = emptyMap())

internal data class OpenFeedback(
    val survey: String,
    val entry: FeedbackEntry,
    val form: FeedbackForm?,
    val epoch: Long,
    val reason: String? = null
)

internal data class FeedbackUi(
    val loading: Boolean = false,
    val submitting: Boolean = false,
    val stopping: Boolean = false,
    val review: SurveyReview? = null,
    val openForm: OpenFeedback? = null,
    val message: String? = null
)

internal class FeedbackCoordinator(
    private val repository: CampusRepository,
    private val portal: EtlabFeedbackPortal,
    private val scope: CoroutineScope,
    private val updateAllowed: () -> Boolean
) {
    private val busy = AtomicBoolean()
    private val foreground = AtomicBoolean()
    private val interrupted = AtomicBoolean()
    private val draftSequence = AtomicLong()
    private val newestDraft = ConcurrentHashMap<String, Long>()
    private val current = MutableStateFlow(FeedbackUi())
    val ui = current.asStateFlow()

    fun foreground(visible: Boolean) {
        foreground.set(visible)
        if (!visible) stop()
    }

    fun stop() {
        interrupted.set(true)
        current.update { if (it.submitting) it.copy(stopping = true) else it }
    }

    fun accountChanging() {
        stop()
        newestDraft.clear()
        current.value = FeedbackUi()
    }

    private fun maySend(epoch: Long) = foreground.get() && !interrupted.get() &&
        updateAllowed() && repository.feedbackEpoch() == epoch

    private fun publish(epoch: Long, update: (FeedbackUi) -> FeedbackUi) {
        current.update { if (repository.feedbackEpoch() == epoch) update(it) else it }
    }

    private fun run(submit: Boolean = false, epoch: Long = repository.feedbackEpoch(), block: suspend (Long) -> Unit) {
        if (repository.feedbackEpoch() != epoch || !busy.compareAndSet(false, true)) return
        if (submit) interrupted.set(false)
        publish(epoch) { it.copy(loading = !submit, submitting = submit, stopping = false, message = null) }
        scope.launch {
            try {
                block(epoch)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: FeedbackAccountChanged) {
                // The next account has its own state.
            } catch (_: ExpiredSession) {
                publish(epoch) { it.copy(message = expiredMessage, review = null) }
            } catch (_: FeedbackStorageFailure) {
                publish(epoch) { it.copy(message = "Campus Day couldn’t save feedback privately.", review = null) }
            } catch (_: IOException) {
                publish(epoch) { it.copy(message = offlineMessage, review = null) }
            } catch (_: Exception) {
                publish(epoch) { it.copy(message = formatMessage, review = null) }
            } finally {
                publish(epoch) { it.copy(loading = false, submitting = false, stopping = false) }
                busy.set(false)
            }
        }
    }

    fun refresh() = run { epoch ->
        repository.withFeedbackAccount(epoch) {
            val previous = data
            val verified = mutableSetOf<String>()
            val latest = discoverTeacherSurveys(portal.list(), previous.surveys, now()) { row ->
                ensureCurrent()
                portal.teacherDetail(row)?.also { verified += it.id }
            }
            val checked = now()
            val next = latest.fold(previous.copy(surveys = latest, checkedAt = checked)) { store, survey ->
                if (survey.id in verified) store.reconcile(survey) else store
            }
            save(next)
            publish(epoch) { it.copy(review = null) }
        }
    }

    fun rating(value: Int?) {
        if (value != null && value !in 1..5) return
        val epoch = repository.feedbackEpoch()
        scope.launch {
            try {
                repository.withFeedbackAccount(epoch, online = false) { save(data.copy(rating = value)) }
            } catch (_: FeedbackStorageFailure) {
                publish(epoch) { it.copy(message = "Campus Day couldn’t save the rating.") }
            } catch (_: FeedbackAccountChanged) {
                // The pending change belonged to the previous session.
            } catch (_: ExpiredSession) {
                publish(epoch) { it.copy(message = expiredMessage) }
            }
        }
    }

    fun check(surveyId: String) = run { epoch ->
        val review = inspect(epoch, surveyId)
        publish(epoch) { it.copy(review = review, message = if (review == null) unavailableMessage else null) }
    }

    fun open(surveyId: String, entry: FeedbackEntry) {
        if (busy.get()) return
        val epoch = repository.feedbackEpoch()
        publish(epoch) { it.copy(openForm = OpenFeedback(surveyId, entry, null, epoch)) }
        run(epoch = epoch) { requestEpoch ->
            val form = repository.withFeedbackAccount(requestEpoch) {
                val previous = data.surveys.singleOrNull { it.id == surveyId }
                val forms = freshSurvey(surveyId)
                val latest = forms?.survey
                val matched = previous?.let { latest?.replacement(it, entry) }
                if (latest == null || matched == null || !latest.open(now()) || !matched.open(now())) {
                    OpenFeedback(surveyId, matched ?: entry, null, requestEpoch, "This form is no longer open for a new submission.")
                } else if (data.hasUnconfirmed(surveyId, matched)) {
                    OpenFeedback(surveyId, matched, null, requestEpoch, reviewMessage)
                } else {
                    val prepared = try { portal.form(forms, matched) } catch (_: ChangedMarkup) { null }
                    OpenFeedback(surveyId, matched, prepared?.form, requestEpoch,
                        if (prepared == null) unsupportedFormMessage else null)
                }
            }
            publish(requestEpoch) { it.copy(openForm = form) }
        }
    }

    fun saveDraft(open: OpenFeedback, answers: Map<String, String>) {
        val form = open.form ?: return
        val epoch = open.epoch
        if (repository.feedbackEpoch() != epoch) return
        val key = feedbackKey(open.survey, open.entry.id)
        val revision = draftSequence.incrementAndGet()
        newestDraft[key] = revision
        scope.launch {
            try {
                repository.withFeedbackAccount(epoch, online = false) {
                    val entry = data.surveys.singleOrNull { it.id == open.survey }?.entries?.singleOrNull { it.id == open.entry.id }
                    if (newestDraft[key] == revision && entry?.status == FeedbackStatus.PENDING && !data.hasUnconfirmed(open.survey, entry)) {
                        save(data.copy(drafts = data.drafts + (key to FeedbackDraft(form.signature, answers))))
                    }
                }
            } catch (_: FeedbackStorageFailure) {
                publish(epoch) { it.copy(message = "Campus Day couldn’t save the draft.") }
            } catch (_: FeedbackAccountChanged) {
                // The pending change belonged to the previous session.
            } catch (_: ExpiredSession) {
                publish(epoch) { it.copy(message = expiredMessage) }
            }
        }
    }

    fun closeForm() {
        current.update { it.copy(openForm = null) }
    }

    fun sendOne(open: OpenFeedback, answers: Map<String, String>) {
        val form = open.form ?: return
        if (form.errors(answers).isNotEmpty()) return
        run(submit = true, epoch = open.epoch) { epoch ->
            val outcome = repository.withFeedbackAccount(epoch) {
                val key = feedbackKey(open.survey, open.entry.id)
                val draft = FeedbackDraft(form.signature, answers)
                val previous = data.surveys.singleOrNull { it.id == open.survey }?.entries
                    ?.singleOrNull { it.id == open.entry.id }
                if (previous?.status == FeedbackStatus.PENDING && !data.hasUnconfirmed(open.survey, previous)) {
                    save(data.copy(drafts = data.drafts + (key to draft)))
                }
                val forms = freshSurvey(open.survey)
                val latest = forms?.survey
                val entry = latest?.entries?.singleOrNull { it.id == open.entry.id }
                if (latest == null || entry == null || !latest.open(now()) || !entry.open(now()) ||
                    data.hasUnconfirmed(open.survey, entry) || !maySend(epoch)) return@withFeedbackAccount FormOutcome.PAUSED
                val actual = portal.form(forms, entry)
                if (actual == null || actual.form.signature != draft.signature) return@withFeedbackAccount FormOutcome.PAUSED
                submit(epoch, latest, entry, actual, draft.answers)
            }
            publish(epoch) { state ->
                state.copy(review = null, openForm = if (outcome == FormOutcome.CONFIRMED) null else state.openForm,
                    message = if (outcome == FormOutcome.CONFIRMED) "ETLab confirmed the feedback." else pauseMessage)
            }
        }
    }

    fun sendAll(review: SurveyReview, rating: Int) {
        val eligible = review.eligible()
        if (eligible.isEmpty() || rating !in 1..5) return
        run(submit = true, epoch = review.epoch) { epoch ->
            val fresh = inspect(epoch, review.survey.id)
            if (fresh == null || fresh.eligible() != eligible || !maySend(epoch) ||
                repository.state.value.snapshot.feedback.rating != rating) {
                publish(epoch) { it.copy(review = fresh, message = "The eligible forms changed. Review the new list before submitting.") }
                return@run
            }
            repository.withFeedbackAccount(epoch) {
                if (!maySend(epoch)) return@withFeedbackAccount
                val prior = data.progress?.takeIf { it.survey == fresh.survey.id && it.state != FeedbackBatchState.COMPLETE }
                val submitted = prior?.submitted.orEmpty()
                val targets = submitted + eligible.keys.map { feedbackKey(fresh.survey.id, it) }
                save(data.copy(progress = FeedbackProgress(fresh.survey.id, targets.size, submitted, targets)))
            }
            try {
                val count = runFeedbackSequence(eligible.keys.toList(), { maySend(epoch) }) { id ->
                    repository.withFeedbackAccount(epoch) {
                        val forms = freshSurvey(fresh.survey.id)
                        val latest = forms?.survey
                        val entry = latest?.entries?.singleOrNull { it.id == id }
                        if (latest == null || entry == null || !latest.open(now()) || !maySend(epoch))
                            return@withFeedbackAccount FormOutcome.PAUSED
                        if (entry.status == FeedbackStatus.SUBMITTED) {
                            val progress = data.progress
                            if (progress != null) save(data.copy(progress = progress.copy(
                                submitted = progress.submitted + feedbackKey(latest.id, id))))
                            return@withFeedbackAccount FormOutcome.CONFIRMED
                        }
                        val key = feedbackKey(latest.id, id)
                        if (!entry.open(now()) || data.hasUnconfirmed(latest.id, entry) ||
                            data.rating != rating) return@withFeedbackAccount FormOutcome.PAUSED
                        val form = portal.form(forms, entry)
                        if (form == null || form.form.signature != eligible[id] ||
                            form.form.quickReason(data.drafts[key]) != null) return@withFeedbackAccount FormOutcome.PAUSED
                        submit(epoch, latest, entry, form, form.form.applyRating(emptyMap(), rating))
                    }
                }
                publish(epoch) { it.copy(review = null,
                    message = if (count == eligible.size) "ETLab confirmed the batch." else pauseMessage) }
            } finally {
                try {
                    repository.withFeedbackAccount(epoch, online = false) {
                        val progress = data.progress?.takeIf { it.survey == fresh.survey.id }
                        if (progress != null) {
                            val state = if (progress.submitted.size == progress.total) FeedbackBatchState.COMPLETE
                                else FeedbackBatchState.PAUSED
                            save(data.copy(progress = progress.copy(state = state)))
                        }
                    }
                } catch (_: FeedbackAccountChanged) {
                    // An old batch must not write to the new account.
                } catch (_: ExpiredSession) {
                    // The journal remains in the previous account's encrypted snapshot.
                }
            }
        }
    }

    private suspend fun inspect(epoch: Long, surveyId: String): SurveyReview? = repository.withFeedbackAccount(epoch) {
        val fresh = freshSurvey(surveyId) ?: return@withFeedbackAccount null
        val survey = fresh.survey
        if (!survey.open(now())) return@withFeedbackAccount SurveyReview(survey, emptyList(), now(), epoch)
        val forms = survey.entries.map { entry ->
            ensureCurrent()
            val key = feedbackKey(survey.id, entry.id)
            when {
                entry.status == FeedbackStatus.NEEDS_REVIEW -> CheckedFeedback(entry, issue = "ETLab didn’t identify an open form.")
                !entry.open(now()) -> CheckedFeedback(entry)
                data.hasUnconfirmed(survey.id, entry) -> CheckedFeedback(entry, issue = reviewMessage)
                else -> {
                    val form = try { portal.form(fresh, entry) } catch (_: ChangedMarkup) { null }
                    if (form == null) CheckedFeedback(entry, issue = unsupportedFormMessage)
                    else CheckedFeedback(entry, form.form.signature, form.form.quickReason(data.drafts[key]))
                }
            }
        }
        SurveyReview(survey, forms, now(), epoch)
    }

    private fun CampusRepository.FeedbackAccount.freshSurvey(id: String): SurveyForms? {
        ensureCurrent()
        val row = portal.list().singleOrNull { it.survey.id == id } ?: return null
        val summary = row.survey
        val detail = if (surveyUri(summary.id) != null) portal.surveyForms(row) ?: return null else SurveyForms(summary)
        save(data.updateSurvey(detail.survey))
        return detail
    }

    // Both flows write the journal before starting the HTTP request. Only a refreshed status clears it.
    private fun CampusRepository.FeedbackAccount.submit(
        epoch: Long, survey: TeacherSurvey, entry: FeedbackEntry, form: PreparedFeedback, answers: Map<String, String>
    ): FormOutcome {
        val key = feedbackKey(survey.id, entry.id)
        if (!maySend(epoch) || !survey.open(now()) || !entry.open(now()) || data.hasUnconfirmed(survey.id, entry) ||
            form.form.errors(answers).isNotEmpty()) return FormOutcome.PAUSED
        val attempt = FeedbackAttempt(survey.id, entry, survey.entries.count(entry::sameAssignment) == 1)
        save(data.copy(attempts = data.attempts + (key to attempt)))
        if (!maySend(epoch) || !survey.open(now()) || !entry.open(now())) {
            save(data.copy(attempts = data.attempts - key))
            return FormOutcome.PAUSED
        }
        var problem: Exception? = null
        try { portal.submit(form, answers) }
        catch (failure: CancellationException) { throw failure }
        catch (failure: ExpiredSession) { throw failure }
        catch (failure: Exception) { problem = failure }
        ensureCurrent()
        val refreshed = portal.detail(survey)
        save(data.updateSurvey(refreshed))
        if (key !in data.attempts) return FormOutcome.CONFIRMED
        if (problem is IOException) throw problem
        return FormOutcome.PAUSED
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val offlineMessage = "ETLab is unavailable. Saved feedback stays on this device."
        const val expiredMessage = "Your ETLab session expired. Sign in to check feedback status."
        const val formatMessage = "Campus Day couldn’t read the ETLab feedback page. Open the official page to review it."
        const val unavailableMessage = "ETLab no longer lists this survey as available."
        const val pauseMessage = "Submission paused. Check ETLab’s status before continuing."
        const val reviewMessage = "The previous submission hasn’t been confirmed. Review it in ETLab."
        const val unsupportedFormMessage = "Campus Day couldn’t read the questions on this form. Open it in ETLab."
    }
}
