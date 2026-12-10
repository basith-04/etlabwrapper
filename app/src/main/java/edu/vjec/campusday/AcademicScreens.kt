package edu.vjec.campusday

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZonedDateTime

private fun Count.detail() = "${display()} · $credited / $held"

@Composable
internal fun AttendanceScreen(state: CampusState, now: ZonedDateTime, openSimulator: () -> Unit,
    change: ((Snapshot) -> Snapshot) -> Unit) {
    val snapshot = state.snapshot
    val saved = snapshot.attendance
    Status(state, Section.ATTENDANCE, saved?.at, "Regular subject attendance")
    if (saved == null) {
        Panel { Body("Regular attendance is unavailable.") }
        return
    }
    val data = saved.value.copy(subjects = snapshot.attendanceSubjects())
    Panel {
        Title("Overall attendance")
        val total = data.overall
        if (total == null) Body("ETLab did not provide an overall total.")
        else {
            Metric(total.display())
            Body("${total.credited} credited / ${total.held} held")
        }
    }
    Panel(Lavender) {
        Title("Skip simulator")
        Body("See how missing a day or a few periods would affect your attendance.")
        Button(openSimulator, enabled = snapshot.timetable != null) { Text("Plan a skip") }
    }
    val future = remember(snapshot, now) { snapshot.future(now, LocalDate.parse(snapshot.term.end)) }
    val schedule = snapshot.timetable?.value
    val complete = snapshot.term.confirmed && schedule?.days?.containsAll((1..5).toList()) == true &&
        state.issues[Section.TIMETABLE] == null && future.all { match(requireNotNull(it.lesson.subject), data.subjects, snapshot.timetableSubjectMatches) != null }
    if (!complete) Body("Forecasts use the available timetable and partial calendar.")
    if (!snapshot.hasTodayAttendanceBaseline(now.withZoneSameInstant(campusZone).toLocalDate())) {
        Body("Forecasts start tomorrow when today's recorded periods cannot be confirmed.")
    }
    var linking by rememberSaveable { mutableStateOf<String?>(null) }
    for (entry in data.subjects) {
        Panel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    val codeOnly = entry.subject.code?.let { courseKey(it) == courseKey(entry.subject.name) } == true
                    Title(if (codeOnly) "Subject name unavailable" else entry.subject.name)
                    if (codeOnly) Body(entry.subject.code)
                }
                Text(entry.count.display(), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            }
            Body("${entry.count.credited} credited / ${entry.count.held} held")
            val status = when {
                entry.count.held == 0 -> "No periods held"
                entry.count.reaches(85) -> "At or above 85% · 5 attendance marks"
                entry.count.reaches(75) -> "Eligible · below 85%"
                else -> "Below 75% eligibility"
            }
            Text(status, color = if (entry.count.held != 0 && !entry.count.reaches(75)) AlertInk else Ink)
            val matching = future.filter { match(requireNotNull(it.lesson.subject), data.subjects, snapshot.timetableSubjectMatches) == entry }
            val mapped = schedule?.lessons?.any { it.subject?.let { subject -> match(subject, data.subjects, snapshot.timetableSubjectMatches) } == entry } == true
            entry.subject.code?.let { code ->
                if ((!mapped && schedule != null) || courseKey(code) in snapshot.subjectNames) {
                    TextButton({ linking = code }) { Text(if (mapped) "Edit timetable match" else "Match to timetable") }
                }
            }
            val targets = listOf(75, 85).filterNot(entry.count::reaches)
            if (targets.isNotEmpty()) Surface(color = Lavender, shape = shape, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (target in targets) {
                        val result = recovery(entry.count, target, matching)
                        Body(when {
                            result != null -> "$target% · ${result.date.format(shortDate)}, period ${result.lesson.period}"
                            schedule == null -> "$target% · timetable unavailable"
                            !mapped -> "$target% · subject could not be matched to the timetable"
                            complete -> "$target% · Cannot reach this semester on the current schedule"
                            else -> "$target% · not reached in the available schedule"
                        })
                    }
                }
            }
        }
    }
    linking?.let { code ->
        val existing = snapshot.subjectNames[courseKey(code)]
        val names = schedule?.lessons.orEmpty().mapNotNull { it.subject }.distinctBy { subjectNameKey(it.name) }
            .filter { subject ->
                val owner = match(subject, data.subjects, snapshot.timetableSubjectMatches)
                owner == null || owner.subject.code?.let(::courseKey) == courseKey(code)
            }.sortedBy { it.name }
        AlertDialog(onDismissRequest = { linking = null }, title = { Text("Match $code to a subject") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    if (names.isEmpty()) Body("No unmatched subjects are available in the timetable.")
                    for (subject in names) TextButton({
                        change { it.withSubjectName(code, subject.name) }
                        linking = null
                    }) { Text(subject.name) }
                    if (existing != null) TextButton({
                        change { it.withSubjectName(code, null) }
                        linking = null
                    }) { Text("Remove saved match") }
                }
            }, confirmButton = { TextButton({ linking = null }) { Text("Close") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SimulatorScreen(state: CampusState, now: ZonedDateTime, refresh: () -> Unit, change: ((Snapshot) -> Snapshot) -> Unit) {
    val snapshot = state.snapshot
    if (snapshot.attendance == null || snapshot.timetable == null) {
        Panel { Body("Sync your timetable and attendance to run a simulation.") }
        return
    }
    val counts = snapshot.attendanceSubjects()
    val today = now.withZoneSameInstant(campusZone).toLocalDate()
    val tomorrow = today.plusDays(1)
    val remaining = snapshot.remainingToday(now)
    val todayNeedsSync = remaining.isNotEmpty() && !snapshot.hasTodayAttendanceBaseline(today)
    val nextTeachingDay = snapshot.nextSimulatableDay(now)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val date = selected?.let(LocalDate::parse)?.takeIf { it >= today } ?: snapshot.defaultSimulationDate(now)
    LaunchedEffect(today, snapshot.session) {
        if (todayNeedsSync && snapshot.session == Session.ACTIVE && !state.refreshing) refresh()
    }
    var picker by rememberSaveable { mutableStateOf(false) }
    var skipped by rememberSaveable(date) { mutableStateOf(emptyList<Int>()) }
    val future = remember(snapshot, now, date) { snapshot.future(now, date) }
    val onDate = future.filter { it.date == date }
    val eligible = onDate.map { it.lesson.period }
    val selectedPeriods = skipped.intersect(eligible.toSet())
    LaunchedEffect(eligible, state.refreshing) {
        if (!(date == today && todayNeedsSync && state.refreshing)) {
            skipped = skipped.filter { it in eligible }
        }
    }
    val overrides = snapshot.timetableSubjectMatches
    val predictions = scenarios(counts, future, date, selectedPeriods, overrides)
    val selectedClasses = onDate.filter { it.lesson.period in selectedPeriods }
        .groupBy { timetableSubjectKey(requireNotNull(it.lesson.subject)) }
    val unmatched = selectedClasses.filterValues { periods ->
        match(requireNotNull(periods.first().lesson.subject), counts, overrides) == null
    }
    var linking by rememberSaveable(date) { mutableStateOf<String?>(null) }
    Panel {
        Title(date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMM", java.util.Locale.ENGLISH)))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (remaining.isNotEmpty()) {
                FilterChip(date == today, { selected = today.toString() }, label = { Text("Today") })
            }
            FilterChip(date == tomorrow, { selected = tomorrow.toString() }, label = { Text("Tomorrow") })
            if (nextTeachingDay != null && nextTeachingDay != tomorrow) {
                FilterChip(date == nextTeachingDay, { selected = nextTeachingDay.toString() }, label = { Text("Next class day") })
            }
            OutlinedButton({ picker = true }, enabled = snapshot.term.contains(today) ||
                snapshot.term.contains(tomorrow) || nextTeachingDay != null) {
                Text("Pick date")
            }
        }
        if (todayNeedsSync) {
            Body(if (state.refreshing) "Syncing attendance for today…" else "Sync attendance to simulate today.")
            if (snapshot.session == Session.ACTIVE && !state.refreshing) {
                TextButton(refresh) { Text("Sync attendance") }
            }
        }
    }
    Panel {
        Title("What would you skip?")
        if (eligible.isEmpty()) {
            Body(when {
                date == today && todayNeedsSync -> "Today’s estimate needs up-to-date period records. You can still simulate a later date."
                date == today -> "No remaining classes today. Choose another day."
                nextTeachingDay == null -> "No future classes in the current teaching calendar."
                else -> "No scheduled classes on this date. Choose another day."
            })
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, slots) in skipPresets(date == today, eligible)) {
                    val active = slots.isNotEmpty() && selectedPeriods == slots.toSet()
                    FilterChip(active, { skipped = if (active) emptyList() else slots }, enabled = slots.isNotEmpty(),
                        label = { Text(label) })
                }
            }
            for (dated in onDate) {
                val lesson = dated.lesson
                val subject = requireNotNull(lesson.subject)
                val checked = lesson.period in selectedPeriods
                val name = match(subject, counts, overrides)?.subject?.name ?: subject.name
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(checked, role = Role.Checkbox) { value ->
                    skipped = if (value) skipped + lesson.period else skipped - lesson.period
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                    Column {
                        Text(name, fontWeight = FontWeight.Medium)
                        Body(listOfNotNull("Period ${lesson.period}", bells[lesson.period]?.start?.display()).joinToString(" · "))
                    }
                }
            }
        }
    }
    if (selectedPeriods.isNotEmpty()) {
        Panel(Lavender) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("Projected attendance")
                    Body("${selectedPeriods.size} selected · ${date.format(shortDate)}")
                }
                TextButton({ skipped = emptyList() }) { Text("Clear") }
            }
            Body("Assumes you attend all other scheduled periods through this date.")
            if (!snapshot.term.confirmed) Body("Estimate based on the available teaching calendar.")
            if (unmatched.isNotEmpty()) {
                Body("Choose the attendance subject for each class below to include it in the estimate.")
                for ((key, periods) in unmatched) {
                    val name = requireNotNull(periods.first().lesson.subject).name
                    HorizontalDivider(color = Line)
                    Text(name, fontWeight = FontWeight.Medium)
                    Body(periods.joinToString(" · ") { "Period ${it.lesson.period}" })
                    OutlinedButton({ linking = key }) { Text("Choose attendance subject") }
                }
            }
            for ((key, periods) in selectedClasses) {
                if (key in overrides && key !in unmatched) {
                    val first = requireNotNull(periods.first().lesson.subject)
                    val label = match(first, counts, overrides)?.subject?.name ?: first.name
                    TextButton({ linking = key }) { Text("Edit match for $label") }
                }
            }
        }
        for (scenario in predictions) {
            Panel(Lavender) {
                Title(scenario.subject.name)
                Body("Current · ${scenario.current.detail()}")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Body("If you attend")
                        Text(scenario.attend.display(), fontWeight = FontWeight.Bold)
                        Body("${scenario.attend.credited} / ${scenario.attend.held}")
                    }
                    Column(Modifier.weight(1f)) {
                        Body("If you skip")
                        Text(scenario.skip.display(), fontWeight = FontWeight.Bold)
                        Body("${scenario.skip.credited} / ${scenario.skip.held}")
                    }
                }
                for (target in listOf(75, 85)) {
                    if (scenario.attend.reaches(target) && !scenario.skip.reaches(target))
                        Text("Skipping puts this subject below $target%", color = AlertInk)
                    else if (!scenario.current.reaches(target) && scenario.skip.reaches(target))
                        Body("Reaches $target% with the selected skips.")
                }
            }
        }
    } else if (eligible.isNotEmpty()) {
        Body("Select periods to compare attending and skipping.")
    }
    val pendingPeriods = linking?.let(selectedClasses::get)
    if (pendingPeriods != null) {
        val subject = requireNotNull(pendingPeriods.first().lesson.subject)
        AlertDialog(onDismissRequest = { linking = null }, title = { Text("Choose attendance subject") },
            text = {
                Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
                    Body("Which attendance subject is ${subject.name}? This choice will be remembered.")
                    if (timetableSubjectKey(subject) in overrides) TextButton({
                        change { it.withTimetableSubjectMatch(subject, null) }
                        linking = null
                    }) { Text("Remove saved match") }
                    for (entry in counts.sortedBy { it.subject.name }) {
                        val code = entry.subject.code ?: continue
                        val name = entry.subject.name
                        TextButton({
                            change { it.withTimetableSubjectMatch(subject, code) }
                            linking = null
                        }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(name)
                                if (courseKey(name) != courseKey(code)) Body(code)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ linking = null }) { Text("Cancel") } },
            dismissButton = {
                TextButton({
                    val periods = pendingPeriods.map { it.lesson.period }.toSet()
                    skipped = skipped.filterNot { it in periods }
                    linking = null
                }) { Text("Unselect periods") }
            })
    }
    if (picker) {
        DateChooser(date, { picker = false }, { selected = it.toString() }) {
            it >= today && snapshot.term.contains(it)
        }
    }
}

@Composable
internal fun ResultsScreen(state: CampusState, change: ((Snapshot) -> Snapshot) -> Unit) {
    val snapshot = state.snapshot
    val saved = snapshot.results
    Status(state, Section.RESULTS, saved?.at, "End semester results")
    val results = saved?.value.orEmpty().sortedBy { it.number }
    val latest = results.lastOrNull()
    Panel {
        Title("Published CGPA")
        if (latest?.cgpa == null) Body(if (saved == null) "Semester results are unavailable." else "No cumulative result has been published.")
        else {
            Metric(latest.cgpa.number())
            Body("Through semester ${latest.number}")
        }
    }
    for (semester in results.asReversed()) {
        var open by rememberSaveable(semester.number) { mutableStateOf(false) }
        Panel {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("Semester ${semester.number}")
                    Body("SGPA ${semester.sgpa.number()} · ${semester.credits?.number()?.plus(" credits") ?: "Credits unavailable"}")
                }
                TextButton({ open = !open }) { Text(if (open) "Hide grades" else "Grades") }
            }
            if (open) {
                semester.cgpa?.let { Body("Published CGPA ${it.number()}") }
                for (grade in semester.grades) {
                    HorizontalDivider(color = Line)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(grade.subject.name)
                            grade.subject.code?.let { Body(it) }
                        }
                        Text(grade.grade, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
    Panel(Lavender) {
        Title("CGPA planner")
        val base = creditBase(results)
        if (latest == null || base == null) Body("Complete regular results and published credits are needed to start the planner.")
        else if (latest.number == 8) Body("All eight semesters are complete.")
        else Planner(latest, base, snapshot, change)
    }
}

@Composable
private fun Planner(latest: Semester, base: CreditBase, snapshot: Snapshot, change: ((Snapshot) -> Snapshot) -> Unit) {
    val future = (latest.number + 1..8).toList()
    var targetText by rememberSaveable { mutableStateOf("8.00") }
    val target = targetText.toDoubleOrNull()?.takeIf { it in 0.0..10.0 }
    val inputs = remember(latest.number) { mutableStateMapOf<Int, String>() }
    val sliders = remember(latest.number) { mutableStateMapOf<Int, Float>() }
    if (base.estimated) Body("Estimates start from the rounded published CGPA.")
    OutlinedTextField(targetText, { targetText = it.take(6) }, label = { Text("Target CGPA") },
        singleLine = true, isError = target == null, keyboardOptions = numericKeyboard, modifier = Modifier.fillMaxWidth())
    val weights = future.map { number -> (if (number in inputs) inputs[number]?.toDoubleOrNull() else snapshot.credits[number])
        ?.takeIf { it > 0 && it <= 300 } }
    val values = future.map { (sliders[it] ?: 8f).toDouble() }
    val projected = if (target != null && weights.none { it == null }) project(base, weights.filterNotNull(), values, target) else null
    future.forEachIndexed { index, number ->
        HorizontalDivider(color = Line)
        Text("Semester $number · SGPA ${values[index].number()}", fontWeight = FontWeight.Bold)
        Slider(values[index].toFloat(), { sliders[number] = it }, valueRange = 0f..10f, steps = 99)
        val raw = inputs[number] ?: snapshot.credits[number]?.let { it.number() }.orEmpty()
        OutlinedTextField(raw, { value ->
            inputs[number] = value.take(7)
            val weight = value.toDoubleOrNull()?.takeIf { it > 0 && it <= 300 }
            if (weight != null || value.isBlank()) change {
                it.copy(credits = if (weight == null) it.credits - number else it.credits + (number to weight))
            }
        }, label = { Text("Registered credits for S$number") }, singleLine = true,
            isError = raw.isNotBlank() && raw.toDoubleOrNull()?.let { it > 0 && it <= 300 } != true,
            keyboardOptions = numericKeyboard, modifier = Modifier.fillMaxWidth())
        projected?.running?.get(index)?.let { Body("Projected cumulative CGPA ${it.number()}") }
    }
    if (weights.any { it == null }) Body("Enter registered credits for each remaining semester to calculate projections.")
    if (projected != null) {
        HorizontalDivider(color = Line)
        Text("Graduation CGPA ${projected.running.last().number()}", fontWeight = FontWeight.Bold)
        Answer("Next semester to reach the goal now", projected.immediate)
        Answer("Weighted average across remaining semesters", projected.average)
        Answer("Next semester with the other slider values", projected.next)
    }
}

private val numericKeyboard = androidx.compose.foundation.text.KeyboardOptions(
    keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)

@Composable private fun Answer(title: String, value: Goal) {
    Text(title, fontWeight = FontWeight.Bold)
    if (value.required > 10.0 + 1e-9) Text("Out of reach · maximum CGPA ${value.maximum.number()}", color = AlertInk)
    else Body("Required SGPA ${value.required.number()}")
}

@Composable
internal fun SettingsScreen(snapshot: Snapshot, login: () -> Unit, logout: () -> Unit, change: ((Snapshot) -> Snapshot) -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    Panel {
        Title("ETLab account")
        Body(when (snapshot.session) { Session.NEW -> "No account connected"; Session.ACTIVE -> "Signed in"; Session.EXPIRED -> "Session expired" })
        if (snapshot.session != Session.ACTIVE) Button(login) { Text("Sign in to ETLab") }
        if (snapshot.session != Session.NEW) OutlinedButton({ confirm = true }) { Text("Sign out and clear records") }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("Sign out?") },
        text = { Text("Campus Day will clear local records and the widget.") },
        confirmButton = { TextButton({ confirm = false; logout() }) { Text("Sign out") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
    val term = snapshot.term
    var dateKind by rememberSaveable { mutableStateOf("") }
    var overrideDate by rememberSaveable { mutableStateOf<String?>(null) }
    Panel {
        Title("Teaching calendar")
        TextButton({ dateKind = "start" }) { Text("Starts · ${LocalDate.parse(term.start).format(shortDate)}") }
        TextButton({ dateKind = "end" }) { Text("Last working day · ${LocalDate.parse(term.end).format(shortDate)}") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(term.pilotHolidays, { enabled -> change { it.copy(term = it.term.copy(pilotHolidays = enabled, confirmed = false)) } })
            Text("Include published S6 holidays")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(term.confirmed, { enabled -> change { it.copy(term = it.term.copy(confirmed = enabled)) } })
            Text("I’ve confirmed this teaching calendar")
        }
        Body(if (term.confirmed) "Confirmed calendar" else "Partial calendar")
        OutlinedButton({ dateKind = "override" }) { Text("Add one-day override") }
        for (entry in term.overrides.sortedBy { it.date }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${LocalDate.parse(entry.date).format(shortDate)} · ${entry.template?.weekdayName() ?: "Canceled"}", Modifier.weight(1f))
                TextButton({ change { it.copy(term = it.term.copy(overrides = it.term.overrides.filterNot { saved -> saved.date == entry.date })) } }) {
                    Text("Remove")
                }
            }
        }
    }
    if (dateKind.isNotBlank()) {
        val kind = dateKind
        val seed = when (kind) {
            "start" -> LocalDate.parse(term.start)
            "end" -> LocalDate.parse(term.end)
            else -> campusNow().toLocalDate().coerceIn(LocalDate.parse(term.start), LocalDate.parse(term.end))
        }
        DateChooser(seed, { dateKind = "" }, { date ->
            when (kind) {
                "start" -> change { it.copy(term = it.term.copy(start = date.toString(), confirmed = false)) }
                "end" -> change { it.copy(term = it.term.copy(end = date.toString(), confirmed = false)) }
                else -> overrideDate = date.toString()
            }
        }) {
            when (kind) {
                "start" -> it <= LocalDate.parse(term.end) && it >= LocalDate.parse(term.end).minusYears(1)
                "end" -> it >= LocalDate.parse(term.start) && it <= LocalDate.parse(term.start).plusYears(1)
                else -> term.contains(it)
            }
        }
    }
    overrideDate?.let { date ->
        fun save(day: Int?) {
            change { snapshotValue ->
                val calendar = snapshotValue.term
                snapshotValue.copy(term = calendar.copy(overrides = calendar.overrides.filterNot { it.date == date } + DayOverride(date, day)))
            }
            overrideDate = null
        }
        AlertDialog({ overrideDate = null }, title = { Text("Override ${LocalDate.parse(date).format(shortDate)}") },
            text = {
                Column {
                    TextButton({ save(null) }) { Text("Cancel classes") }
                    Text("Use the timetable for")
                    for (day in 1..7) TextButton({ save(day) }) { Text(day.weekdayName()) }
                }
            }, confirmButton = { TextButton({ overrideDate = null }) { Text("Close") } })
    }
}
