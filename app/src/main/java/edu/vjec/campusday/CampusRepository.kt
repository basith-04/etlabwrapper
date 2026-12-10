package edu.vjec.campusday

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.coroutines.resume

const val portalOrigin = "https://vjec.etlab.app"
const val loginUrl = "$portalOrigin/user/login"
private const val timetablePath = "/student/timetable"
private const val attendancePath = "/ktuacademics/student/attendance"
private const val resultsPath = "/universityexam/student/examresult"

fun portalUri(value: String): URI? = runCatching { URI(value) }.getOrNull()?.takeIf {
    it.scheme == "https" && it.host.equals("vjec.etlab.app", true) &&
        (it.port == -1 || it.port == 443) && it.userInfo == null
}

fun loginPath(path: String) = path.trimEnd('/').removeSuffix(".html") == "/user/login"

internal class PortalClient(private val userAgent: String) {
    fun get(route: String) = request(route)
    fun surveyPage(route: String) = request(route, surveyOnly = true).let { (html, url) -> PortalHtml.document(html, url) }

    fun surveyQuestions(navigation: FeedbackQuestionNavigation) =
        request(navigation.action, surveyOnly = true, formBody = encodeForm(navigation.fields),
            referrer = navigation.referrer).let { (html, url) -> PortalHtml.document(html, url) }

    fun submitFeedback(form: PreparedFeedback, answers: Map<String, String>) {
        if (surveyUri(form.action) == null || surveyUri(form.referrer) == null) throw ChangedMarkup()
        request(form.action, surveyOnly = true, formBody = encodeForm(form.payload(answers)), referrer = form.referrer)
    }

    private fun encodeForm(fields: List<Pair<String, String>>) =
        fields.joinToString("&") { (name, value) ->
            URLEncoder.encode(name, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8")
        }.toByteArray(Charsets.UTF_8)

    private fun request(route: String, surveyOnly: Boolean = false, formBody: ByteArray? = null,
        referrer: String? = null): Pair<String, String> {
        var uri = portalUri(if (route.startsWith('/')) portalOrigin + route else route) ?: throw ChangedMarkup()
        var posting = formBody != null
        repeat(8) {
            if (loginPath(uri.path.orEmpty())) throw ChangedMarkup()
            if (surveyOnly && surveyUri(uri.toString()) == null) throw ChangedMarkup()
            val cookies = CookieManager.getInstance()
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 12_000
                connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                connection.setRequestProperty("Cache-Control", "no-store")
                cookies.getCookie(uri.toString())?.let { connection.setRequestProperty("Cookie", it) }
                if (posting) {
                    val body = requireNotNull(formBody)
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    connection.setRequestProperty("Origin", portalOrigin)
                    connection.setRequestProperty("Referer", requireNotNull(referrer))
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val code = connection.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: throw ChangedMarkup()
                    val resolved = runCatching { uri.resolve(location) }.getOrNull() ?: throw ChangedMarkup()
                    val target = portalUri(resolved.toString()) ?: throw ChangedMarkup()
                    storeCookies(connection, cookies, uri)
                    if (loginPath(target.path.orEmpty())) throw ExpiredSession()
                    if (posting && code !in setOf(301, 302, 303)) throw ChangedMarkup()
                    posting = false
                    uri = target
                } else {
                    if (code != 200) throw PortalUnavailable()
                    if (connection.contentType?.contains("html", true) != true) throw ChangedMarkup()
                    val result = connection.inputStream.use { input ->
                        val body = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val length = input.read(buffer)
                            if (length < 0) break
                            if (body.size() + length > 4_000_000) throw ChangedMarkup()
                            body.write(buffer, 0, length)
                        }
                        body.toString(Charsets.UTF_8.name())
                    }
                    storeCookies(connection, cookies, uri)
                    if (isLoginHtml(result, uri.toString())) throw ExpiredSession()
                    return result to uri.toString()
                }
            } finally {
                connection.disconnect()
            }
        }
        throw ChangedMarkup()
    }

    private fun storeCookies(connection: HttpsURLConnection, cookies: CookieManager, uri: URI) {
        val updates = connection.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }
        if (updates.isEmpty()) return
        updates.forEach { cookies.setCookie(uri.toString(), it) }
        cookies.flush()
    }

    fun page(route: String) = get(route).let { (html, url) -> PortalHtml.document(html, url) }
}

private class PortalUnavailable : IOException()

internal enum class LoginVerification { CONFIRMED, SIGN_IN_REQUIRED, RETRY }

internal fun sessionNeedsSignIn(probe: () -> Unit): Boolean = try {
    probe()
    false
} catch (_: ExpiredSession) {
    true
} catch (_: IOException) {
    false
} catch (_: ChangedMarkup) {
    false
}

private class Vault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "student.snapshot"))
    private val alias = "campus.day.snapshot"
    private val json = Json { ignoreUnknownKeys = true }
    private val keys get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey = (keys.getKey(alias, null) as? SecretKey)
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }

    fun read(): Snapshot = try {
        val blob = file.readFully()
        require(blob.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        json.decodeFromString<Snapshot>(String(cipher.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8))
    } catch (_: Exception) { Snapshot() }

    fun write(snapshot: Snapshot) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val blob = cipher.iv + cipher.doFinal(json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
        val stream = file.startWrite()
        try {
            stream.write(blob)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    fun clear() {
        file.delete()
        keys.deleteEntry(alias)
    }
}

enum class Section { TIMETABLE, ATTENDANCE, HISTORY, RESULTS }
enum class SyncIssue { OFFLINE, PORTAL, FORMAT, STORAGE }
data class CampusState(
    val snapshot: Snapshot = Snapshot(),
    val refreshing: Boolean = false,
    val issues: Map<Section, SyncIssue> = emptyMap()
)

class CampusApp : Application() {
    lateinit var repository: CampusRepository
        private set
    internal lateinit var updates: UpdateGate
        private set

    override fun onCreate() {
        super.onCreate()
        val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val installedVersion = packageManager.getPackageInfo(packageName, 0).longVersionCode
        updates = UpdateGate(installedVersion, FirebaseUpdatePolicySource(updateScope),
            AndroidUpdatePolicyCache(this), updateScope)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = updates.startListening()
            override fun onStop(owner: LifecycleOwner) = updates.stopListening()
        })
        WebView.setWebContentsDebuggingEnabled(false)
        CookieManager.getInstance().setAcceptCookie(true)
        repository = CampusRepository(this)
    }
}

class CampusRepository(private val app: CampusApp) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vault = Vault(app)
    private val client = PortalClient(android.webkit.WebSettings.getDefaultUserAgent(app))
    private val lock = Mutex(locked = true)
    private val current = MutableStateFlow(CampusState())
    private val accountEpoch = AtomicLong()
    internal val feedback = FeedbackCoordinator(this, EtlabFeedbackPortal(client), scope) {
        app.updates.state.value.screen == UpdateScreen.ALLOWED
    }
    val state = current.asStateFlow()
    private var loginOpen = false

    init {
        scope.launch {
            try { current.value = CampusState(vault.read()) } finally { lock.unlock() }
        }
    }

    suspend fun snapshot(): Snapshot = lock.withLock { current.value.snapshot }

    private fun commit(value: Snapshot) {
        vault.write(value)
        current.value = current.value.copy(snapshot = value)
    }

    fun change(update: (Snapshot) -> Snapshot) {
        scope.launch {
            lock.withLock {
                try { commit(update(current.value.snapshot)) }
                catch (_: Exception) { flag(Section.TIMETABLE, SyncIssue.STORAGE) }
            }
            CampusWidget.renderAll(app)
        }
    }

    suspend fun beginLogin() {
        accountEpoch.incrementAndGet()
        feedback.accountChanging()
        lock.withLock {
            loginOpen = true
            try {
                val previous = current.value.snapshot
                if (previous.session == Session.ACTIVE) commit(previous.expired())
                clearBrowser()
            } catch (failure: Exception) {
                loginOpen = false
                throw failure
            }
        }
    }

    internal suspend fun finishLogin(): LoginVerification = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!loginOpen) return@withLock LoginVerification.RETRY
            val epoch = accountEpoch.get()
            try {
                CookieManager.getInstance().flush()
                val (_, finalUrl) = client.get(timetablePath)
                if (portalUri(finalUrl)?.path?.trimEnd('/') != timetablePath) return@withLock LoginVerification.RETRY
                val account = try {
                    val page = client.page(attendancePath)
                    val regular = PortalHtml.regularLink(page)?.let(client::page) ?: page
                    FeedbackHtml.accountKey(regular)
                } catch (_: ExpiredSession) {
                    return@withLock if (sessionNeedsSignIn { client.get(timetablePath) }) LoginVerification.SIGN_IN_REQUIRED
                        else LoginVerification.RETRY
                } catch (_: IOException) {
                    null
                } catch (_: ChangedMarkup) {
                    null
                }
                if (accountEpoch.get() != epoch) return@withLock LoginVerification.RETRY
                val fresh = feedbackAfterLogin(current.value.snapshot, account)
                commit(fresh)
                current.value = CampusState(fresh)
                loginOpen = false
                LoginVerification.CONFIRMED
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: ExpiredSession) {
                LoginVerification.SIGN_IN_REQUIRED
            } catch (_: Exception) {
                LoginVerification.RETRY
            }
        }.also { if (it == LoginVerification.CONFIRMED) CampusWidget.renderAll(app) }
    }

    suspend fun cancelLogin() = lock.withLock {
        if (loginOpen) {
            clearBrowser()
            loginOpen = false
        }
    }

    fun signOut() {
        accountEpoch.incrementAndGet()
        feedback.accountChanging()
        scope.launch {
            lock.withLock {
                loginOpen = false
                current.value = CampusState()
                try { vault.clear() } finally {
                    clearBrowser()
                    CampusWidget.renderAll(app)
                }
            }
        }
    }

    internal fun feedbackEpoch() = accountEpoch.get()

    internal inner class FeedbackAccount(private val epoch: Long) {
        val data get() = current.value.snapshot.feedback

        fun ensureCurrent() {
            if (epoch != accountEpoch.get()) throw FeedbackAccountChanged()
        }

        fun save(data: FeedbackData) {
            ensureCurrent()
            try {
                commit(current.value.snapshot.copy(feedback = data))
            } catch (_: Exception) {
                throw FeedbackStorageFailure()
            }
        }
    }

    internal suspend fun <T> withFeedbackAccount(
        epoch: Long, online: Boolean = true, operation: suspend FeedbackAccount.() -> T
    ): T = withContext(Dispatchers.IO) {
        lock.withLock {
            val account = FeedbackAccount(epoch)
            account.ensureCurrent()
            val session = current.value.snapshot.session
            if (loginOpen || session == Session.NEW || (online && session != Session.ACTIVE)) throw ExpiredSession()
            try {
                account.operation()
            } catch (expired: ExpiredSession) {
                account.ensureCurrent()
                if (!sessionNeedsSignIn { client.get(timetablePath) }) throw PortalUnavailable()
                expireSession()
                throw expired
            }
        }
    }

    private fun expireSession() {
        val expired = current.value.snapshot.expired()
        try { commit(expired) } catch (_: Exception) { current.value = current.value.copy(snapshot = expired) }
    }

    private suspend fun clearBrowser() = withContext(Dispatchers.Main.immediate) {
        val cookies = CookieManager.getInstance()
        suspendCancellableCoroutine<Unit> { continuation ->
            cookies.removeAllCookies { if (continuation.isActive) continuation.resume(Unit) }
        }
        WebStorage.getInstance().deleteAllData()
        withContext(Dispatchers.IO) { cookies.flush() }
    }

    private fun flag(section: Section, issue: SyncIssue?) {
        current.value = current.value.copy(issues = if (issue == null) current.value.issues - section
            else current.value.issues + (section to issue))
    }

    suspend fun refresh(waitForTurn: Boolean = false) = withContext(Dispatchers.IO) {
        if (waitForTurn) lock.lock() else if (!lock.tryLock()) return@withContext
        try {
            if (loginOpen || current.value.snapshot.session != Session.ACTIVE) return@withContext
            current.value = current.value.copy(refreshing = true)
            try {
                section(Section.TIMETABLE) {
                    val schedule = PortalHtml.timetable(client.page(timetablePath))
                    it.copy(timetable = saved(schedule))
                }
                val landing = runCatching { client.page(attendancePath) }
                var report: org.jsoup.nodes.Document? = null
                section(Section.ATTENDANCE) {
                    val page = landing.getOrThrow()
                    val regular = PortalHtml.regularLink(page)
                    report = regular?.let(client::page) ?: page
                    val pageReport = requireNotNull(report)
                    val updated = it.copy(attendance = saved(PortalHtml.attendance(pageReport, regular != null)))
                    if (it.surveyAccountKey == null) bindFeedbackAccount(updated, FeedbackHtml.accountKey(pageReport)) else updated
                }
                section(Section.HISTORY) {
                    val page = landing.getOrThrow()
                    val source = report ?: page
                    val link = PortalHtml.historyLink(source) ?: if (source != page) PortalHtml.historyLink(page) else null
                    // The landing page may have been read before the attendance totals.
                    val historyPage = link?.let(client::page) ?: if (source != page) client.page(attendancePath) else page
                    val history = PortalHtml.history(historyPage)
                    it.copy(history = saved(history))
                }
                section(Section.RESULTS) {
                    val page = client.page(resultsPath)
                    val links = PortalHtml.resultLinks(page)
                    val results = links.map { link -> PortalHtml.result(client.page(link.href), link.semester) }
                    it.copy(results = saved(results))
                }
                CookieManager.getInstance().flush()
            } catch (_: ExpiredSession) {
                expireSession()
            }
        } finally {
            current.value = current.value.copy(refreshing = false)
            lock.unlock()
            CampusWidget.renderAll(app)
        }
    }

    private fun <T> saved(value: T) = Saved(value, System.currentTimeMillis())

    private fun section(section: Section, update: (Snapshot) -> Snapshot) {
        try {
            val updated = update(current.value.snapshot)
            try { commit(updated); flag(section, null) }
            catch (_: Exception) { flag(section, SyncIssue.STORAGE) }
        } catch (failure: Exception) {
            val issue = when (failure) {
                is CancellationException -> throw failure
                is ExpiredSession -> {
                    if (sessionNeedsSignIn { client.get(timetablePath) }) throw failure
                    SyncIssue.PORTAL
                }
                is ChangedMarkup, is IllegalArgumentException -> SyncIssue.FORMAT
                is PortalUnavailable -> SyncIssue.PORTAL
                is IOException -> SyncIssue.OFFLINE
                else -> SyncIssue.FORMAT
            }
            flag(section, issue)
        }
    }
}
