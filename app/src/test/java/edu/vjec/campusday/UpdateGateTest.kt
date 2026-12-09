package edu.vjec.campusday

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateGateTest {
    private val url = "https://github.com/basith-04/etlabwrapper/releases/download/v2.0/Campus-Day.apk"

    @Test fun installedVersionMustBeStrictlyBelowMinimum() = runTest {
        val policy = policy(2)
        for ((installed, expected) in listOf(1L to UpdateScreen.REQUIRED, 2L to UpdateScreen.ALLOWED,
            3L to UpdateScreen.ALLOWED)) {
            val cache = MemoryCache()
            val gate = UpdateGate(installed, FakeSource { policy }, cache, backgroundScope)
            assertEquals(UpdateScreen.CHECKING, gate.state.value.screen)
            gate.check()
            runCurrent()
            assertEquals(expected, gate.state.value.screen)
            assertSame(policy, cache.read())
        }
    }

    @Test fun offlineColdStartWithNoValidatedPolicyOpensAtTimeout() = runTest {
        val gate = UpdateGate(1, FakeSource { throw IOException() }, MemoryCache(), backgroundScope)
        gate.check()
        runCurrent()
        advanceTimeBy(2_499)
        assertEquals(UpdateScreen.CHECKING, gate.state.value.screen)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(UpdateScreen.ALLOWED, gate.state.value.screen)
    }

    @Test fun offlineColdStartWithCachedPolicyRemainsBlockedAcrossRetries() = runTest {
        val valid = policy(2)
        val cache = MemoryCache(valid)
        val gate = UpdateGate(1, FakeSource { throw IOException() }, cache, backgroundScope)
        assertEquals(UpdateScreen.REQUIRED, gate.state.value.screen)
        gate.check()
        runCurrent()
        advanceTimeBy(2_500)
        runCurrent()
        gate.check()
        runCurrent()
        assertEquals(UpdateScreen.REQUIRED, gate.state.value.screen)
        assertSame(valid, cache.read())
    }

    @Test fun eligibleCachedPolicyAllowsOfflineStartup() = runTest {
        val cache = MemoryCache(policy(1))
        val gate = UpdateGate(1, FakeSource { throw IOException() }, cache, backgroundScope)
        gate.check()
        runCurrent()
        assertEquals(UpdateScreen.ALLOWED, gate.state.value.screen)
    }

    @Test fun latePolicyCanBlockAfterStartupTimeout() = runTest {
        val source = FakeSource {
            kotlinx.coroutines.delay(3_000)
            policy(2)
        }
        val gate = UpdateGate(1, source, MemoryCache(), backgroundScope)
        gate.check()
        advanceTimeBy(2_500)
        runCurrent()
        assertEquals(UpdateScreen.ALLOWED, gate.state.value.screen)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(UpdateScreen.REQUIRED, gate.state.value.screen)
    }

    @Test fun invalidPairCannotReplaceLastGoodPolicy() = runTest {
        val valid = policy(2)
        val cache = MemoryCache(valid)
        val source = FakeSource { UpdatePolicy.parse("1", "https://example.com/update.apk") }
        val gate = UpdateGate(1, source, cache, backgroundScope)
        gate.check()
        runCurrent()
        assertEquals(0, cache.writes)
        assertSame(valid, gate.state.value.policy)
        assertEquals(UpdateScreen.REQUIRED, gate.state.value.screen)
    }

    @Test fun onlyWholePositiveMinimumAndDirectRepositoryApkLinksAreAccepted() {
        assertEquals(2L, UpdatePolicy.parse("2.0", url)?.minimum)
        assertNotNull(UpdatePolicy.parse("2", url.replace("download/v2.0", "latest/download")))
        for (minimum in listOf("", "0", "-1", "1.25", "NaN", "9223372036854775808")) {
            assertNull(minimum, UpdatePolicy.parse(minimum, url))
        }
        val invalid = listOf(
            url.replace("https:", "http:"),
            url.replace("github.com", "github.com.example.com"),
            url.replace("github.com", "github.com:444"),
            url.replace("github.com", "example.com@github.com"),
            url.replace("basith-04", "someone-else"),
            url.replace("etlabwrapper", "another-repo"),
            url.replace("releases/download", "releases/tag"),
            url.replace("releases/download", "releases/latest/download"),
            url.replace("v2.0", ".."),
            url.replace("v2.0", "foo%2Fbar"),
            url.replace("Campus-Day.apk", "Campus-Day.zip"),
            "$url?url=https://example.com",
            "$url#fragment",
            "file:///data/local/tmp/update.apk"
        )
        invalid.forEach { assertNull(it, UpdatePolicy.parse("2", it)) }
    }

    @Test fun realtimePolicyCanRequireAnUpdateAndRollBackWhileActive() = runTest {
        val source = FakeSource { awaitCancellation() }
        val cache = MemoryCache()
        val gate = UpdateGate(1, source, cache, backgroundScope)
        gate.startListening()
        gate.startListening()
        assertEquals(1, source.registrations)
        gate.check()
        runCurrent()
        source.emit(policy(3))
        assertEquals(UpdateScreen.REQUIRED, gate.state.value.screen)
        source.emit(policy(1))
        assertEquals(UpdateScreen.ALLOWED, gate.state.value.screen)
        assertEquals(1L, cache.read()?.minimum)
        gate.stopListening()
        source.emit(policy(4))
        assertEquals(UpdateScreen.ALLOWED, gate.state.value.screen)
        gate.startListening()
        source.emit(policy(4))
        assertEquals(UpdateScreen.REQUIRED, gate.state.value.screen)
    }

    @Test fun browserReturnKeepsGateUntilAnEligibleVersionIsInstalled() = runTest {
        val valid = policy(2)
        val cache = MemoryCache(valid)
        val source = FakeSource { valid }
        val originalInstall = UpdateGate(1, source, cache, backgroundScope)
        originalInstall.check()
        runCurrent()
        assertEquals(UpdateScreen.REQUIRED, originalInstall.state.value.screen)
        assertEquals(url, originalInstall.state.value.policy?.apkUrl)
        originalInstall.stopListening()
        originalInstall.startListening()
        originalInstall.check()
        runCurrent()
        assertEquals(2, source.fetches)
        assertEquals(UpdateScreen.REQUIRED, originalInstall.state.value.screen)
        val updatedInstall = UpdateGate(2, FakeSource { throw IOException() }, cache, backgroundScope)
        updatedInstall.check()
        runCurrent()
        assertEquals(UpdateScreen.ALLOWED, updatedInstall.state.value.screen)
    }

    private fun policy(minimum: Long) = requireNotNull(UpdatePolicy.parse(minimum.toString(), url))

    private class MemoryCache(private var policy: UpdatePolicy? = null) : UpdatePolicyCache {
        var writes = 0
        override fun read() = policy
        override fun save(policy: UpdatePolicy) {
            writes++
            this.policy = policy
        }
    }

    private class FakeSource(private val reply: suspend () -> UpdatePolicy?) : UpdatePolicySource {
        private var listener: ((UpdatePolicy) -> Unit)? = null
        var fetches = 0
        var registrations = 0

        override suspend fun fetch(): UpdatePolicy? {
            fetches++
            return reply()
        }

        override fun listen(onPolicy: (UpdatePolicy) -> Unit): () -> Unit {
            registrations++
            listener = onPolicy
            return { listener = null }
        }

        fun emit(policy: UpdatePolicy) { listener?.invoke(policy) }
    }
}
