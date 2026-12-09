package edu.vjec.campusday

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal val Canvas = Color(0xFFF8F8F3)
internal val Ink = Color(0xFF171A15)
internal val Muted = Color(0xFF52574C)
internal val Line = Color(0xFFD8DBD1)
internal val Lime = Color(0xFFDCFA73)
internal val Lavender = Color(0xFFEEE6FF)
internal val AlertInk = Color(0xFF9C302A)
private val campusColors = lightColorScheme(primary = Color(0xFF4F6316), onPrimary = Color.White,
    primaryContainer = Lime, onPrimaryContainer = Ink, background = Canvas, onBackground = Ink,
    surface = Color.White, onSurface = Ink, onSurfaceVariant = Muted, outline = Line, error = AlertInk)
internal val shape = RoundedCornerShape(20.dp)
internal val shortDate = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)
private val fullDate = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)
private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
internal fun LocalTime.display() = format(clock)
internal fun Double.number() = String.format(Locale.ROOT, "%.2f", this)
internal fun Long.fresh() = Instant.ofEpochMilli(this).atZone(campusZone).format(
    DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH))

class MainActivity : ComponentActivity() {
    private val repository get() = (application as CampusApp).repository
    private val updates get() = (application as CampusApp).updates
    private val destination = mutableStateOf("Today")
    private var signInOpen = false
    private val signIn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        signInOpen = false
        if (result.resultCode == RESULT_OK && updates.state.value.screen == UpdateScreen.ALLOWED) {
            repository.feedback.refresh()
            repository.scope.launch { repository.refresh() }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        openDestination(intent)
        CampusJobs.ensure(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                updates.state.map { it.screen }.distinctUntilChanged().collectLatest { screen ->
                    if (screen == UpdateScreen.ALLOWED) {
                        if (repository.snapshot().session == Session.ACTIVE) repository.refresh()
                        CampusWidget.renderAll(this@MainActivity)
                    }
                }
            }
        }
        setContent {
            MaterialTheme(colorScheme = campusColors, typography = Typography(
                headlineLarge = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold),
                titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
            )) {
                val update by updates.state.collectAsState()
                if (update.screen == UpdateScreen.ALLOWED) {
                    val state by repository.state.collectAsState()
                    CampusScreen(state, destination.value, { destination.value = it },
                        refresh = { repository.scope.launch { repository.refresh() } },
                        login = {
                            if (!signInOpen && updates.state.value.screen == UpdateScreen.ALLOWED) {
                                signInOpen = true
                                signIn.launch(Intent(this, SignInActivity::class.java))
                            }
                        },
                        logout = repository::signOut, change = repository::change,
                        feedback = repository.feedback, officialSurvey = ::openOfficialSurvey)
                } else {
                    UpdateGateScreen(update, ::openUpdateInBrowser, updates::check, ::finishAffinity)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updates.check()
        repository.feedback.foreground(true)
        if (updates.state.value.screen == UpdateScreen.ALLOWED &&
            repository.state.value.snapshot.session == Session.ACTIVE) {
            repository.feedback.refresh()
        }
    }

    override fun onPause() {
        repository.feedback.foreground(false)
        super.onPause()
    }

    private fun openOfficialSurvey(link: String) {
        if (surveyUri(link) == null || updates.state.value.screen != UpdateScreen.ALLOWED ||
            repository.state.value.snapshot.session != Session.ACTIVE) return
        startActivity(Intent(this, OfficialSurveyActivity::class.java).putExtra("survey_link", link))
    }

    private fun openUpdateInBrowser(): Boolean {
        val update = updates.state.value
        val policy = update.policy ?: return false
        if (update.screen != UpdateScreen.REQUIRED) return false
        val browser = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
        val download = Intent(Intent.ACTION_VIEW, policy.apkUrl.toUri().normalizeScheme())
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .apply { selector = browser }
        return try {
            startActivity(download)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openDestination(intent)
    }
    private fun openDestination(intent: Intent) {
        destination.value = if (intent.getStringExtra("destination") == "Attendance") "Attendance" else "Today"
    }
}

@Composable
private fun CampusScreen(state: CampusState, destination: String, navigate: (String) -> Unit, refresh: () -> Unit,
    login: () -> Unit, logout: () -> Unit, change: ((Snapshot) -> Snapshot) -> Unit,
    feedback: FeedbackCoordinator, officialSurvey: (String) -> Unit) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var route by remember(state.snapshot.surveyAccountKey, state.snapshot.session == Session.NEW) {
        mutableStateOf<FeedbackRoute?>(null)
    }
    val feedbackUi by feedback.ui.collectAsState()
    val feedbackData = state.snapshot.feedback
    fun back() {
        val screen = route
        when {
            settings -> settings = false
            screen is FeedbackRoute.Form -> {
                feedback.stop()
                feedback.closeForm()
                route = FeedbackRoute.Survey(screen.survey)
            }
            screen is FeedbackRoute.Survey -> {
                feedback.stop()
                route = FeedbackRoute.List
            }
            screen != null -> route = null
            else -> navigate(if (destination == "Skip simulator") "Attendance" else "Today")
        }
    }
    BackHandler(settings || route != null || destination != "Today", onBack = ::back)
    LaunchedEffect(state.snapshot.session) {
        if (state.snapshot.session == Session.ACTIVE) feedback.refresh()
    }
    var now by remember { mutableStateOf(campusNow()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = campusNow()
            delay(15_000)
        }
    }
    Scaffold(containerColor = Canvas, bottomBar = {
        if (!settings) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)
                .background(Ink, RoundedCornerShape(25.dp)).padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Today" to Icons.Default.DateRange, "Attendance" to Icons.AutoMirrored.Filled.List, "Results" to Icons.Default.Star)
                    .forEach { (label, icon) ->
                        val selected = route == null && (destination == label || (label == "Attendance" && destination == "Skip simulator"))
                        Column(Modifier.weight(1f).heightIn(min = 56.dp)
                            .background(if (selected) Lime else Color.Transparent, RoundedCornerShape(20.dp))
                            .clickable(role = Role.Tab) {
                                feedback.stop()
                                feedback.closeForm()
                                route = null
                                navigate(label)
                            }.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            val tint = if (selected) Ink else Color.White
                            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
                            Text(label, color = tint, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
            }
        }
    }) { padding ->
        key(settings, destination, route) {
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (!settings && route != null) {
                        TextButton(::back, Modifier.weight(1f)) {
                            Text(if (route is FeedbackRoute.Form) "‹ Survey" else if (route is FeedbackRoute.Survey) "‹ Surveys" else "‹ Campus Day")
                        }
                    } else if (!settings && destination == "Skip simulator") {
                        TextButton({ navigate("Attendance") }, Modifier.weight(1f)) { Text("‹ Attendance") }
                    } else Text("Campus Day", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    if (settings) TextButton({ settings = false }) { Text("Done") }
                    else {
                        IconButton({
                            if (route == null) refresh()
                            feedback.refresh()
                        }, enabled = !state.refreshing && !feedbackUi.submitting && !feedbackUi.loading &&
                            state.snapshot.session == Session.ACTIVE) {
                            Icon(Icons.Default.Refresh, "Refresh ETLab")
                        }
                        Box {
                            IconButton({ more = true }) { Icon(Icons.Default.MoreVert, "More") }
                            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                                DropdownMenuItem(text = { Text("Surveys & feedback") }, onClick = {
                                    more = false
                                    feedback.stop()
                                    feedback.closeForm()
                                    route = FeedbackRoute.List
                                    if (state.snapshot.session == Session.ACTIVE) feedback.refresh()
                                })
                                DropdownMenuItem(text = { Text("Settings") }, onClick = {
                                    more = false
                                    feedback.stop()
                                    settings = true
                                })
                            }
                        }
                    }
                }
                val feedbackRoute = route
                val heading = when {
                    settings -> "Settings"
                    feedbackRoute == FeedbackRoute.List -> "Surveys & feedback"
                    feedbackRoute is FeedbackRoute.Survey -> "Teacher feedback"
                    feedbackRoute is FeedbackRoute.Form -> "Rate a teacher"
                    else -> destination
                }
                Text(heading, style = MaterialTheme.typography.headlineLarge)
                if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!settings && state.snapshot.session != Session.ACTIVE) Panel {
                    Title(if (state.snapshot.session == Session.EXPIRED) "ETLab session expired" else "Connect ETLab")
                    Body(if (state.snapshot.session == Session.EXPIRED) "Previously synced records are still available."
                        else "Sign in to load your timetable, attendance and results.")
                    Button(login) { Text("Sign in to ETLab") }
                }
                when {
                    settings -> SettingsScreen(state.snapshot, login, logout, change)
                    feedbackRoute == FeedbackRoute.List -> FeedbackListScreen(
                        feedbackData, feedbackUi, now.toInstant().toEpochMilli(), state.snapshot.session,
                        feedback::refresh, officialSurvey
                    ) { survey ->
                        route = FeedbackRoute.Survey(survey.id)
                        if (state.snapshot.session == Session.ACTIVE) feedback.check(survey.id)
                    }
                    feedbackRoute is FeedbackRoute.Survey -> FeedbackSurveyScreen(
                        feedbackRoute.id, feedbackData, feedbackUi, now.toInstant().toEpochMilli(), state.snapshot.session,
                        feedback, officialSurvey
                    ) { entry ->
                        route = FeedbackRoute.Form(feedbackRoute.id, entry)
                        feedback.open(feedbackRoute.id, entry)
                    }
                    feedbackRoute is FeedbackRoute.Form -> FeedbackFormScreen(
                        feedbackRoute, feedbackData, feedbackUi, state.snapshot.session,
                        now.toInstant().toEpochMilli(), feedback, officialSurvey
                    )
                    destination == "Today" -> {
                        val survey = feedbackData.shortcut(now.toInstant().toEpochMilli())
                        if (survey != null) TodayFeedbackCard(survey, feedbackData.checkedAt, now.toInstant().toEpochMilli()) {
                            route = FeedbackRoute.Survey(survey.id)
                            if (state.snapshot.session == Session.ACTIVE) feedback.check(survey.id)
                        }
                        TodayScreen(state, now)
                    }
                    destination == "Attendance" -> AttendanceScreen(state, now, { navigate("Skip simulator") }, change)
                    destination == "Skip simulator" -> SimulatorScreen(state.snapshot, now, change)
                    else -> ResultsScreen(state, change)
                }
            }
        }
    }
}

@Composable internal fun Panel(color: Color = Color.White, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = shape, color = color, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp), content = content)
    }
}

@Composable internal fun Title(text: String) = Text(text, style = MaterialTheme.typography.titleLarge)
@Composable internal fun Body(text: String) = Text(text, color = Muted, style = MaterialTheme.typography.bodyMedium)
@Composable internal fun Metric(text: String) = Text(text, fontSize = 36.sp, lineHeight = 41.sp,
    fontWeight = FontWeight.Bold, style = TextStyle(fontFeatureSettings = "tnum"))

@Composable
internal fun Status(state: CampusState, section: Section, at: Long?, label: String) {
    val issue = when (state.issues[section]) {
        SyncIssue.OFFLINE -> "Could not connect to ETLab"
        SyncIssue.PORTAL -> "ETLab returned an error"
        SyncIssue.FORMAT -> "ETLab format could not be read"
        SyncIssue.STORAGE -> "Could not save privately"
        null -> null
    }
    if (issue != null || at != null) Body(listOfNotNull(label, issue, at?.let { "Synced ${it.fresh()}" }).joinToString(" · "))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateChooser(date: LocalDate, dismiss: () -> Unit, change: (LocalDate) -> Unit,
    enabled: (LocalDate) -> Boolean = { true }) {
    fun millis(value: LocalDate) = value.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun day(value: Long) = Instant.ofEpochMilli(value).atZone(ZoneOffset.UTC).toLocalDate()
    val picker = rememberDatePickerState(initialSelectedDateMillis = millis(date), selectableDates = object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long) = enabled(day(utcTimeMillis))
    })
    DatePickerDialog(dismiss, confirmButton = {
        TextButton({
            picker.selectedDateMillis?.let { change(day(it)) }
            dismiss()
        }, enabled = picker.selectedDateMillis?.let { enabled(day(it)) } == true) { Text("Choose") }
    }, dismissButton = { TextButton(dismiss) { Text("Cancel") } }) {
        DatePicker(picker, showModeToggle = false)
    }
}

@Composable
private fun TodayScreen(state: CampusState, now: ZonedDateTime) {
    val snapshot = state.snapshot
    val today = now.toLocalDate()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val date = selected?.let(LocalDate::parse) ?: today
    val timetable = snapshot.timetable
    val next = timetable?.value?.next(now, snapshot.term)
    Panel(if (next != null) Lime else Color.White) {
        Body("Next class")
        if (next == null) Title(if (timetable == null) "Timetable unavailable" else "No upcoming class on this calendar")
        else {
            val lesson = next.lesson
            bells[lesson.period]?.let { Metric(it.start.display()) }
            Title(requireNotNull(lesson.subject).name)
            Body(listOfNotNull("Period ${lesson.period}", next.date.takeIf { it != today }?.format(shortDate), lesson.teacher)
                .joinToString(" · "))
        }
    }
    Status(state, Section.TIMETABLE, timetable?.at, "Timetable")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ selected = date.minusDays(1).toString() }) { Text("‹", fontSize = 24.sp) }
        TextButton({ picking = true }, Modifier.weight(1f)) { Text(date.format(fullDate)) }
        TextButton({ selected = date.plusDays(1).toString() }) { Text("›", fontSize = 24.sp) }
    }
    if (date != today) TextButton({ selected = null }) { Text("Return to today") }
    if (picking) DateChooser(date, { picking = false }, { selected = it.toString() })

    val records = snapshot.history?.value?.periods.orEmpty().filter { it.date == date.toString() }.associateBy { it.period }
    val planned = timetable?.value?.on(date, snapshot.term).orEmpty().associateBy { it.period }
    if (date <= today) Status(state, Section.HISTORY, snapshot.history?.at, "Recorded periods")
    val periods = (planned.keys + records.keys).sorted()
    if (periods.isEmpty()) Body(if (date < today) "No recorded periods available for this date."
        else "No scheduled periods available for this date.")
    for (number in periods) {
        if (number in setOf(3, 4, 6) && planned.keys.any { it < number } && date >= today) {
            Body(when (number) { 3 -> "Break · 11:00–11:10 AM"; 4 -> "Lunch · 12:10–1:00 PM"; else -> "Break · 3:00–3:10 PM" })
        }
        val record = records[number]
        val lesson = planned[number]
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.width(67.dp).padding(top = 13.dp, end = 8.dp)) {
                Text("P$number", fontWeight = FontWeight.Bold)
                bells[number]?.let { Body(it.start.display()) }
            }
            Panel {
                Title(record?.subject?.name ?: lesson?.subject?.name ?: "Free period")
                bells[number]?.let { Body("${it.start.display()}–${it.end.display()}") }
                if (record == null && date < today) Body("Unrecorded · weekly timetable")
                if (record != null) Text(if (record.present) "Present" else "Absent",
                    color = if (record.present) Ink else AlertInk, fontWeight = FontWeight.Bold)
                record?.topic?.let { Body(it) }
                lesson?.teacher?.takeIf { record == null || lesson.subject == record.subject }?.let { Body(it) }
            }
        }
    }
}
