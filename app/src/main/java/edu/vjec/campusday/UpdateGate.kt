package edu.vjec.campusday

import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class UpdatePolicy private constructor(val minimum: Long, val apkUrl: String) {
    companion object {
        private val releasePath = Regex(
            """/basith-04/etlabwrapper/releases/(?:download/[A-Za-z0-9][A-Za-z0-9._+-]*|latest/download)/[A-Za-z0-9][A-Za-z0-9._+-]*\.[aA][pP][kK]"""
        )

        fun parse(minimum: String, apkUrl: String): UpdatePolicy? {
            val version = runCatching { minimum.trim().toBigDecimal().longValueExact() }.getOrNull()
                ?.takeIf { it > 0 } ?: return null
            val url = runCatching { URI(apkUrl.trim()) }.getOrNull() ?: return null
            if (!url.scheme.equals("https", ignoreCase = true) ||
                !url.host.equals("github.com", ignoreCase = true) ||
                url.rawAuthority?.lowercase(Locale.ROOT) !in setOf("github.com", "github.com:443") ||
                url.rawQuery != null || url.rawFragment != null ||
                !releasePath.matches(url.rawPath.orEmpty())
            ) return null
            return UpdatePolicy(version, url.toASCIIString())
        }
    }
}

internal interface UpdatePolicySource {
    suspend fun fetch(): UpdatePolicy?
    fun listen(onPolicy: (UpdatePolicy) -> Unit): () -> Unit
}

internal interface UpdatePolicyCache {
    fun read(): UpdatePolicy?
    fun save(policy: UpdatePolicy)
}

internal enum class UpdateScreen { CHECKING, ALLOWED, REQUIRED }

internal data class UpdateState(
    val screen: UpdateScreen,
    val policy: UpdatePolicy?,
    val checking: Boolean
)

// Called on the same dispatcher that owns scope (the main dispatcher in the app).
internal class UpdateGate(
    private val installedVersion: Long,
    private val source: UpdatePolicySource,
    private val cache: UpdatePolicyCache,
    private val scope: CoroutineScope,
    private val startupTimeoutMs: Long = 2_500
) {
    private var policy = cache.read()
    private var startupPending = true
    private var timeout: Job? = null
    private var fetch: Job? = null
    private var removeListener: (() -> Unit)? = null
    private val current = MutableStateFlow(render(checking = false))
    val state = current.asStateFlow()

    fun startListening() {
        if (removeListener == null) removeListener = runCatching {
            source.listen(::accept)
        }.getOrNull()
    }

    fun stopListening() {
        removeListener?.invoke()
        removeListener = null
    }

    fun check() {
        if (fetch?.isActive == true) return
        if (startupPending && timeout == null) {
            timeout = scope.launch {
                delay(startupTimeoutMs)
                startupPending = false
                current.value = render(current.value.checking)
            }
        }
        current.value = render(checking = true)
        fetch = scope.launch {
            try {
                source.fetch()?.let(::accept)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                // A failed request leaves the last validated pair in place.
            } finally {
                if (policy != null) finishStartup()
                current.value = render(checking = false)
            }
        }
    }

    private fun accept(next: UpdatePolicy) {
        cache.save(next)
        policy = next
        finishStartup()
        current.value = render(current.value.checking)
    }

    private fun finishStartup() {
        startupPending = false
        timeout?.cancel()
        timeout = null
    }

    private fun render(checking: Boolean): UpdateState {
        val screen = when {
            policy?.let { installedVersion < it.minimum } == true -> UpdateScreen.REQUIRED
            startupPending -> UpdateScreen.CHECKING
            else -> UpdateScreen.ALLOWED
        }
        return UpdateState(screen, policy, checking)
    }
}
