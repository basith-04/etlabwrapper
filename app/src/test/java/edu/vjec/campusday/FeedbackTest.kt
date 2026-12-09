package edu.vjec.campusday

import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.jsoup.Jsoup

class FeedbackTest {
    private val soon = Instant.parse("2030-03-02T10:00:00Z").toEpochMilli()
    private val deadline = Instant.parse("2030-03-03T10:00:00Z").toEpochMilli()
    private val surveyId = "$portalOrigin/survey/user/synthetic-survey"
    private val formUrl = "$portalOrigin/survey/user/synthetic-answer"
    private val rawSurvey = TeacherSurvey(surveyId, "Teacher Feedback", deadline, SurveyAvailability.OPEN)
    private val first = FeedbackEntry("one", "Instructor A", "Calculus", "S6", formUrl, FeedbackStatus.PENDING)
    private val second = first.copy(id = "two", teacher = "Instructor B", link = "$formUrl/second")
    private val survey = rawSurvey.copy(entries = listOf(first, second), detailsKnown = true)

    @Test fun teacherCategoryAndAvailabilityComeFromListedLinks() {
        val items = FeedbackHtml.surveys(Jsoup.parse("""
            <table><tr><th>Survey Title</th><th>Category</th><th>Deadline</th><th>Status</th><th>Action</th></tr>
              <tr><td>End of term</td><td>Teacher Evaluation</td><td>2030-03-03T10:00:00Z</td><td>Active</td>
              <td><a href="/survey/user/synthetic-survey">Do the Survey</a></td></tr>
              <tr><td>Teacher Feedback (old)</td><td>Teacher Evaluation</td><td>01/01/2020</td><td>Completed</td><td>—</td></tr>
              <tr><td>Teacher Feedback (closed)</td><td>Teacher Evaluation</td><td></td><td>Expired</td><td>—</td></tr>
              <tr><td>Library survey</td><td>Campus services</td><td></td><td>Active</td>
              <td><a href="/survey/user/library-fixture">Do the Survey</a></td></tr>
            </table>
        """.trimIndent(), surveysUrl)).map { it.survey }
        assertEquals(3, items.size)
        assertEquals(surveyId, items.first().id)
        assertTrue(items.first().open(soon))
        assertFalse(items.first().open(deadline))
        assertTrue(items[1].completed())
        assertFalse(items[2].actionable(soon))
    }

    @Test fun liveLayoutDiscoversFeedbackForMoreAndTodayFromDetailType() {
        val rows = FeedbackHtml.surveys(plainList())
        val candidate = rows.single()
        assertEquals("FEEDBACK", candidate.survey.name)
        assertTrue(candidate.needsDetailType)
        assertTrue(candidate.survey.open(soon))
        val verified = discoverTeacherSurveys(rows, emptyList(), soon) { row ->
            FeedbackHtml.teacherDetail(detailWithType("Teacher Evaluation"), row)
        }
        val data = FeedbackData(surveys = verified, checkedAt = soon)
        assertEquals(listOf("FEEDBACK"), data.surveys.map { it.name })
        assertEquals(surveyId, data.shortcut(soon)?.id)
        assertEquals(1, data.shortcut(soon)?.pending(soon))
        assertNull(data.shortcut(deadline))
    }

    @Test fun explicitUnrelatedTypeIsNotFetchedAndDetailCanExcludeUncategorizedSurvey() {
        val rows = FeedbackHtml.surveys(Jsoup.parse("""
            <table><tr><th>Survey</th><th>Category</th><th>Status</th><th></th></tr>
                <tr><td>Teacher Feedback</td><td>Student Exit</td><td>Not Completed</td>
                <td><a href="/survey/user/exit-fixture">Do the Survey</a></td></tr></table>
        """.trimIndent(), surveysUrl))
        assertTrue(discoverTeacherSurveys(rows, emptyList(), soon) { error("Unrelated row was fetched") }.isEmpty())
        assertTrue(discoverTeacherSurveys(FeedbackHtml.surveys(plainList()), emptyList(), soon) { row ->
            FeedbackHtml.teacherDetail(detailWithType("Student Exit Survey"), row)
        }.isEmpty())
    }

    @Test fun failedOrUnrecognizedDetailDoesNotTurnDiscoveryIntoAnEmptyCatalog() {
        val rows = FeedbackHtml.surveys(plainList())
        val cached = FeedbackData(surveys = listOf(survey), checkedAt = soon - 1)
        assertThrows(java.io.IOException::class.java) {
            discoverTeacherSurveys(rows, cached.surveys, soon) { throw java.io.IOException("fixture failure") }
        }
        assertThrows(ChangedMarkup::class.java) {
            discoverTeacherSurveys(rows, cached.surveys, soon) { row ->
                FeedbackHtml.teacherDetail(Jsoup.parse("<p>Unexpected page</p>", surveyId), row)
            }
        }
        assertEquals(listOf(survey), cached.surveys)
        assertNotNull(cached.shortcut(soon))
    }

    @Test fun expiredUncategorizedListingKeepsOnlyPreviouslyVerifiedTeacherSurvey() {
        val rows = FeedbackHtml.surveys(plainList())
        val closed = discoverTeacherSurveys(rows, listOf(survey), deadline) { error("Expired row was fetched") }
        assertEquals(surveyId, closed.single().id)
        assertFalse(closed.single().open(deadline))
        assertTrue(discoverTeacherSurveys(rows, emptyList(), deadline) { error("Expired row was fetched") }.isEmpty())
    }

    private fun plainList() = Jsoup.parse("""
        <table><thead><tr><th>Survey</th><th>Session</th><th>Start Date</th><th>End Date</th>
            <th>Status</th><th></th></tr></thead>
          <tbody><tr><td>FEEDBACK</td><td>Synthetic session</td><td>01/03/2030</td><td>2030-03-03T10:00:00Z</td>
            <td>Not Completed</td><td><a href="/survey/user/synthetic-survey">Do the Survey</a></td></tr></tbody>
        </table>
    """.trimIndent(), surveysUrl)

    private fun detailWithType(type: String) = Jsoup.parse("""
        <table><tr><th>Survey Type</th><td>$type</td></tr></table>
        <table><thead><tr><th>Teacher</th><th>Subject</th><th></th></tr></thead>
          <tbody><tr><td>Instructor A</td><td>Calculus</td>
            <td><a href="/survey/user/synthetic-answer">Answer Questions</a></td></tr></tbody>
        </table>
    """.trimIndent(), surveyId)

    @Test fun sameSubjectKeepsSeparateTeacherIdentitiesAndFormStatuses() {
        val parsed = FeedbackHtml.detail(Jsoup.parse("""
            <table><tr><th>Semester</th><th>Teacher</th><th>Subject</th><th>Completion Status</th><th>Deadline</th><th>Action</th></tr>
              <tr data-form-id="a"><td>S6</td><td>Instructor A</td><td>Calculus</td><td>Pending</td><td></td>
              <td><a href="/survey/user/answer-fixture-a">Answer Questions</a></td></tr>
              <tr data-form-id="b"><td>S6</td><td>Instructor B</td><td>Calculus</td><td>Submitted</td><td></td><td>—</td></tr>
              <tr data-form-id="c"><td>S6</td><td>Instructor C</td><td>Calculus</td><td>Pending</td><td>01/01/2021</td>
              <td><a href="/survey/user/answer-fixture-c">Answer Questions</a></td></tr>
              <tr data-form-id="d"><td>S6</td><td>Instructor D</td><td>Physics</td><td>Expired</td><td></td><td>—</td></tr>
            </table>
        """.trimIndent(), surveyId), rawSurvey)
        assertEquals(listOf("id:a", "id:b", "id:c", "id:d"), parsed.entries.map { it.id })
        assertEquals(1, parsed.pending(soon))
        assertEquals(FeedbackStatus.SUBMITTED, parsed.entries[1].status)
        assertEquals(FeedbackStatus.EXPIRED, parsed.entries[3].status)
        assertFalse(parsed.entries[2].open(soon))
    }

    @Test fun answerQuestionsPostUsesOnlyTheSelectedRowsNavigationFields() {
        val actions = mutableMapOf<String, FeedbackQuestionNavigation>()
        val detail = FeedbackHtml.detail(Jsoup.parse(answerButtonTable(), surveyId), rawSurvey) { id, action ->
            actions[id] = action
        }
        val (alice, bob, chris) = detail.entries
        assertEquals(listOf(FeedbackStatus.PENDING, FeedbackStatus.PENDING, FeedbackStatus.SUBMITTED),
            detail.entries.map { it.status })
        assertEquals(alice.subject, bob.subject)
        assertNotEquals(alice.id, bob.id)
        assertTrue(alice.open(soon))
        assertFalse(detail.open(deadline))
        assertNull(alice.link)
        assertEquals(setOf(alice.id, bob.id), actions.keys)
        val aliceAction = actions.getValue(alice.id)
        assertEquals("$portalOrigin/survey/user/answer/synthetic-survey", aliceAction.action)
        assertEquals(surveyId, aliceAction.referrer)
        assertEquals(listOf("fixture-token" to "fixture-csrf", "assignment" to "synthetic-a", "open" to ""),
            aliceAction.fields)
        assertEquals("synthetic-b", actions.getValue(bob.id).fields.toMap()["assignment"])

        val aliceForm = requireNotNull(FeedbackHtml.questionPage(questionList(aliceAction, alice.teacher), aliceAction, alice))
        val bobAction = actions.getValue(bob.id)
        val bobForm = requireNotNull(FeedbackHtml.questionPage(questionList(bobAction, bob.teacher), bobAction, bob))
        assertNull(FeedbackHtml.questionPage(questionList(aliceAction, bob.teacher), aliceAction, alice))
        assertEquals(listOf("How clearly are concepts explained?", "Comments"), aliceForm.form.questions.map { it.label })
        assertEquals(listOf(true, false), aliceForm.form.questions.map { it.required })
        assertEquals(mapOf("rating" to "Required"), aliceForm.form.errors(emptyMap()))
        val question = aliceForm.form.questions.first()
        assertEquals(listOf("1 (Poor)", "2 (Average)", "3 (Good)", "4 (Very Good)", "5 (Excellent)"), question.options.map { it.label })
        assertEquals(listOf("101", "205", "309", "412", "520"), (1..5).map(question::ratingValue))
        val answers = aliceForm.form.applyRating(emptyMap(), 4)
        assertEquals(mapOf("rating" to "412"), answers)
        assertTrue(aliceForm.payload(answers).contains("rating" to "412"))
        assertTrue(aliceForm.payload(answers).contains("comment" to ""))

        val review = SurveyReview(detail, listOf(
            CheckedFeedback(alice, aliceForm.form.signature, aliceForm.form.quickReason(null)),
            CheckedFeedback(bob, bobForm.form.signature, bobForm.form.quickReason(null)),
            CheckedFeedback(chris)
        ), soon, 1)
        assertEquals(setOf(alice.id, bob.id), review.eligible().keys)
        val differentScale = requireNotNull(FeedbackHtml.questionPage(
            questionList(aliceAction, alice.teacher, "2 (Sometimes)"), aliceAction, alice))
        assertEquals("Uses a different rating scale", differentScale.form.quickReason(null))
    }

    private fun questionList(navigation: FeedbackQuestionNavigation, teacher: String, secondLabel: String = "2 (Average)") =
        Jsoup.parse("""
            <h3>Subject: Calculus<br>Teacher: $teacher</h3>
            <form method="post" action="/survey/user/answer/synthetic-survey">
              <input type="hidden" name="fixture-token" value="fixture-csrf">
              <ul>
                <li><div>How clearly are concepts explained?</div><div>
                  <input type="radio" id="rating" name="rating" value="101">1 (Poor)<br>
                  <input type="radio" name="rating" value="205">$secondLabel<br>
                  <input type="radio" name="rating" value="309">3 (Good)<br>
                  <input type="radio" name="rating" value="412">4 (Very Good)<br>
                  <input type="radio" name="rating" value="520">5 (Excellent)<br>
                </div></li>
                <li><label>Comments</label><div><div><textarea name="comment"></textarea></div></div></li>
              </ul>
              <div><button type="submit" name="submit">Submit Answers</button></div>
            </form>
        """.trimIndent(), navigation.action)

    @Test fun pendingStatusAloneOrAmbiguousNavigationCannotOpenAForm() {
        val valid = answerButtonTable()
        for (changed in listOf(
            valid.replace("Answer Questions", "Unknown action"),
            valid.replace("/survey/user/answer", "/survey/user/submit"),
            valid.replace("/survey/user/answer", "https://example.com/survey/user/answer"),
            valid.replace("type='hidden' name='assignment'", "type='radio' name='assignment'"),
            valid.replace("</button>", "</button><button type='submit'>Answer Questions</button>")
        )) {
            val parsed = FeedbackHtml.detail(Jsoup.parse(changed, surveyId), rawSurvey) { _, _ ->
                fail("Unresolved action became available")
            }
            assertEquals(listOf(FeedbackStatus.NEEDS_REVIEW, FeedbackStatus.NEEDS_REVIEW, FeedbackStatus.SUBMITTED),
                parsed.entries.map { it.status })
        }
    }

    private fun answerButtonTable(): String {
        fun pending(number: Int, teacher: String, assignment: String) = """
            <form method="post" action="/survey/user/answer/synthetic-survey">
              <input type='hidden' name='fixture-token' value='fixture-csrf'>
              <input type='hidden' name='assignment' value='$assignment'>
              <tr><td>$number</td><td>Calculus</td><td>$teacher</td><td><div>Not Completed</div></td>
                <td><button type='submit' class='btn btn-primary' name='open'>Answer Questions</button></td></tr>
            </form>
        """.trimIndent()
        return """
            <table><thead><tr><th>S.No</th><th>Subject</th><th>Teacher</th><th>Status</th><th></th></tr></thead>
              <tbody>
                ${pending(1, "Instructor A", "synthetic-a")}
                ${pending(2, "Instructor B", "synthetic-b")}
                <tr><td>3</td><td>Physics</td><td>Instructor C</td><td><div>Completed</div></td><td></td></tr>
              </tbody>
            </table>
        """.trimIndent()
    }

    @Test fun storedOptionValuesAreUsedAndOptionalCommentsStayBlank() {
        val prepared = requireNotNull(form())
        val model = prepared.form
        assertNull(model.quickReason(null))
        assertEquals("strong", model.questions.first().ratingValue(4))
        val answers = model.applyRating(emptyMap(), 4)
        assertEquals(listOf("synthetic-token" to "fixture-value", "score" to "strong", "comment" to "",
            "submit" to "yes"), prepared.payload(answers))
        val edited = answers + ("score" to "best") + ("comment" to "Student-entered text")
        assertTrue(prepared.payload(edited).contains("score" to "best"))
        assertTrue(prepared.payload(edited).contains("comment" to "Student-entered text"))
    }

    @Test fun requiredCommentsUnknownScalesAndEditedDraftsAreExcludedFromQuickSubmit() {
        val withComment = requireNotNull(form("required")).form
        assertEquals("Requires a written answer", withComment.quickReason(null))
        assertEquals(mapOf("comment" to "Required"), withComment.errors(withComment.applyRating(emptyMap(), 4)))
        val unknownScale = requireNotNull(form(goodLabel = "4 – Sometimes")).form
        assertEquals("Uses a different rating scale", unknownScale.quickReason(null))
        val base = requireNotNull(form()).form
        assertEquals("Has an edited draft", base.quickReason(FeedbackDraft(base.signature, mapOf("score" to "best"))))
        assertNull(form(extraControl = "<input type='checkbox' name='unsupported' value='x'>"))
        assertNull(form(action = "https://example.com/collect"))
        assertNull(form(action = "/survey/user/../signout"))
    }

    @Test fun uncertainPostRetainsDraftUntilPortalConfirmsThatTeacher() {
        val key = feedbackKey(surveyId, first.id)
        val otherKey = feedbackKey(surveyId, second.id)
        val draft = FeedbackDraft("fixture-form", mapOf("score" to "strong"))
        val initial = FeedbackData(surveys = listOf(survey), drafts = mapOf(key to draft), attempts = mapOf(
            key to FeedbackAttempt(surveyId, first, true)
        ), progress = FeedbackProgress(surveyId, 2, targets = setOf(key, otherKey)))
        assertTrue(initial.reconcile(survey).attempts.containsKey(key))
        val otherCompleted = survey.copy(entries = listOf(first, second.copy(status = FeedbackStatus.SUBMITTED)))
        assertTrue(initial.reconcile(otherCompleted).attempts.containsKey(key))
        val firstCompleted = survey.copy(entries = listOf(first.copy(id = "closed-row", link = null,
            status = FeedbackStatus.SUBMITTED), second))
        val reconciled = initial.updateSurvey(firstCompleted)
        assertFalse(reconciled.attempts.containsKey(key))
        assertFalse(reconciled.drafts.containsKey(key))
        assertEquals(setOf(key), reconciled.progress?.submitted)
        val duplicate = firstCompleted.copy(entries = firstCompleted.entries + first.copy(id = "duplicate"))
        assertTrue(initial.reconcile(duplicate).attempts.containsKey(key))
    }

    @Test fun interruptionStopsBatchAndUnconfirmedEntryIsHeldOnRefresh() = runTest {
        val attempted = mutableListOf<String>()
        val confirmed = runFeedbackSequence(listOf(first.id, second.id, "third"), { true }) { id ->
            attempted += id
            if (id == first.id) FormOutcome.CONFIRMED else FormOutcome.PAUSED
        }
        assertEquals(listOf(first.id, second.id), attempted)
        assertEquals(1, confirmed)
        val unresolved = feedbackKey(surveyId, second.id)
        val store = FeedbackData(attempts = mapOf(unresolved to FeedbackAttempt(surveyId, second, true)))
        val refreshed = store.reconcile(survey)
        assertTrue(refreshed.attempts.containsKey(unresolved))
        assertTrue(refreshed.hasUnconfirmed(surveyId, second.copy(id = "rotated-link")))
        assertFalse(refreshed.hasUnconfirmed(surveyId, first))
        assertEquals(0, runFeedbackSequence(listOf(second.id), { unresolved !in refreshed.attempts }) {
            fail("An unconfirmed request was retried")
            FormOutcome.CONFIRMED
        })
    }

    @Test fun stopAndAccountSwitchPreventStartingAnotherRequest() = runTest {
        for (changeAccount in listOf(false, true)) {
            var foreground = true
            var epoch = 4L
            val calls = mutableListOf<String>()
            val confirmed = runFeedbackSequence(listOf("a", "b"), { foreground && epoch == 4L }) { id ->
                calls += id
                if (changeAccount) epoch++ else foreground = false
                FormOutcome.CONFIRMED
            }
            assertEquals(listOf("a"), calls)
            assertEquals(1, confirmed)
        }
    }

    @Test fun verifiedReloginRestoresOnlyTheMatchingAccountAndSignOutStartsEmpty() {
        val data = FeedbackData(rating = 4, surveys = listOf(survey))
        val old = Snapshot(session = Session.EXPIRED, surveyAccountKey = "synthetic-proof", feedback = data)
        assertEquals(data, feedbackAfterLogin(old, "synthetic-proof").feedback)
        assertEquals(FeedbackData(), feedbackAfterLogin(old, "another-proof").feedback)
        val unverified = feedbackAfterLogin(old, null)
        assertEquals(FeedbackData(), unverified.feedback)
        assertEquals(data, bindFeedbackAccount(unverified, "synthetic-proof").feedback)
        assertEquals(FeedbackData(), Snapshot().feedback)
    }

    @Test fun todayCardDisappearsAfterCompletionOrDeadline() {
        val store = FeedbackData(surveys = listOf(survey), checkedAt = soon)
        assertEquals(surveyId, store.shortcut(soon)?.id)
        assertNull(store.shortcut(deadline))
        val submitted = survey.copy(entries = survey.entries.map { it.copy(status = FeedbackStatus.SUBMITTED) })
        assertNull(store.updateSurvey(submitted).shortcut(soon))
        assertNotNull(store.updateSurvey(survey.copy(entries = listOf(first.copy(status = FeedbackStatus.SUBMITTED), second)))
            .shortcut(soon))
    }

    private fun form(comment: String = "", goodLabel: String = "4 – Good", extraControl: String = "",
        action: String = "/survey/user/submit-fixture"): PreparedFeedback? {
        return FeedbackHtml.form(Jsoup.parse("""
            <form method="post" action="$action">
              <input type="hidden" name="synthetic-token" value="fixture-value">
              <fieldset><legend>Were lessons clear?</legend>
                <label><input type="radio" name="score" value="least" required>1 – Poor</label>
                <label><input type="radio" name="score" value="okay">2 – Fair</label>
                <label><input type="radio" name="score" value="mid">3 – Average</label>
                <label><input type="radio" name="score" value="strong">$goodLabel</label>
                <label><input type="radio" name="score" value="best">5 – Excellent</label>
              </fieldset>
              <label for="note">Comment</label><textarea id="note" name="comment" $comment></textarea>
              $extraControl
              <button type="submit" name="submit" value="yes">Submit Answers</button>
            </form>
        """.trimIndent(), formUrl))
    }
}
