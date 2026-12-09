package edu.vjec.campusday

import android.content.Context
import androidx.core.content.edit
import com.google.android.gms.tasks.Task
import com.google.firebase.remoteconfig.ConfigUpdate
import com.google.firebase.remoteconfig.ConfigUpdateListener
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigException
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val MINIMUM = "min_supported_version_code"
private const val APK_URL = "apk_url"

internal class AndroidUpdatePolicyCache(context: Context) : UpdatePolicyCache {
    private val preferences = context.getSharedPreferences("release_policy", Context.MODE_PRIVATE)

    override fun read(): UpdatePolicy? {
        val values = preferences.all
        val minimum = values[MINIMUM] as? String ?: return null
        val url = values[APK_URL] as? String ?: return null
        return UpdatePolicy.parse(minimum, url)
    }

    override fun save(policy: UpdatePolicy) {
        preferences.edit {
            putString(MINIMUM, policy.minimum.toString())
            putString(APK_URL, policy.apkUrl)
        }
    }
}

internal class FirebaseUpdatePolicySource(private val scope: CoroutineScope) : UpdatePolicySource {
    private val remote by lazy { FirebaseRemoteConfig.getInstance() }
    private val settings by lazy {
        remote.setConfigSettingsAsync(FirebaseRemoteConfigSettings.Builder().setFetchTimeoutInSeconds(10).build())
    }
    private val activation = Mutex()

    override suspend fun fetch(): UpdatePolicy? {
        settings.awaitCompletion()
        remote.fetch(0).awaitCompletion()
        return activatePolicy()
    }

    override fun listen(onPolicy: (UpdatePolicy) -> Unit): () -> Unit {
        val config = remote
        val listenerJob = SupervisorJob(scope.coroutineContext[Job])
        val listenerScope = CoroutineScope(scope.coroutineContext + listenerJob)
        val listener = object : ConfigUpdateListener {
            override fun onUpdate(configUpdate: ConfigUpdate) {
                listenerScope.launch {
                    try {
                        activatePolicy()?.let(onPolicy)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (_: Exception) {
                        // Keep the validated policy until activation succeeds.
                    }
                }
            }

            override fun onError(error: FirebaseRemoteConfigException) = Unit
        }
        val registration = try {
            config.addOnConfigUpdateListener(listener)
        } catch (failure: Exception) {
            listenerJob.cancel()
            throw failure
        }
        return {
            registration.remove()
            listenerJob.cancel()
        }
    }

    private suspend fun activatePolicy(): UpdatePolicy? = activation.withLock {
        remote.activate().awaitCompletion()
        val values = remote.all
        val minimum = values[MINIMUM]?.takeIf { it.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE }
        val url = values[APK_URL]?.takeIf { it.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE }
        if (minimum == null || url == null) null else UpdatePolicy.parse(minimum.asString(), url.asString())
    }
}

private suspend fun Task<*>.awaitCompletion() = suspendCancellableCoroutine<Unit> { continuation ->
    addOnCompleteListener { task ->
        if (task.isSuccessful) continuation.resume(Unit)
        else continuation.resumeWithException(task.exception ?: IllegalStateException("Firebase request did not complete."))
    }
}
