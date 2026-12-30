package io.weave.client

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun lockDue(minutes: Int, left: Long?, now: Long): Boolean =
    minutes >= 0 && (left == null || now < left || now - left >= minutes * 60_000L)

/** Only the timeout is durable. A new Activity never inherits an authentication result. */
internal class DeviceLock(private val activity: MainActivity) {
    private val preferences = activity.getSharedPreferences("device_lock", Activity.MODE_PRIVATE)
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    var minutes by mutableIntStateOf(readDeviceLockMinutes { preferences.getInt("minutes", -1) })
        private set
    var locked by mutableStateOf(minutes >= 0)
        private set
    var prompting by mutableStateOf(false)
        private set
    private var left: Long? = null
    private var timeout: Job? = null
    private var signal: CancellationSignal? = null
    private var awaitingCredential = false
    private val credential = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (!awaitingCredential) return@registerForActivityResult
        awaitingCredential = false
        prompting = false
        if (it.resultCode == Activity.RESULT_OK && keyguard.isDeviceSecure) unlocked()
    }

    fun secure() = keyguard.isDeviceSecure

    suspend fun configure(value: Int): Boolean {
        if (value !in listOf(-1, 0, 1, 5, 15) || locked || (value >= 0 && !secure())) return false
        return withContext(NonCancellable) {
            val saved = withContext(Dispatchers.IO) { preferences.edit().putInt("minutes", value).commit() }
            if (saved) {
                minutes = value
                activity.refreshSecureFlag()
                if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) stop()
            }
            saved
        }
    }

    fun start() {
        timeout?.cancel()
        if (left != null && lockDue(minutes, left, SystemClock.elapsedRealtime())) locked = true
        left = null
    }

    fun stop() {
        if (locked || minutes < 0) return
        left = SystemClock.elapsedRealtime()
        timeout?.cancel()
        if (minutes == 0) locked = true
        else timeout = activity.lifecycleScope.launch {
            delay(minutes * 60_000L)
            locked = true
        }
    }

    fun destroy() {
        signal?.cancel()
        signal = null
        awaitingCredential = false
    }

    private fun unlocked() {
        left = null
        timeout?.cancel()
        locked = false
    }

    @Suppress("DEPRECATION")
    private fun password(title: String) {
        val intent = keyguard.createConfirmDeviceCredentialIntent(title, null)
        if (intent == null) { prompting = false; return }
        awaitingCredential = true
        try { credential.launch(intent) } catch (_: RuntimeException) {
            awaitingCredential = false
            prompting = false
        }
    }

    fun authenticate(title: String, passwordLabel: String) {
        if (!locked || prompting || !secure() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        prompting = true
        if (Build.VERSION.SDK_INT < 28) {
            password(title)
            return
        }
        val request = CancellationSignal()
        signal = request
        fun fallback() {
            if (signal !== request || activity.isDestroyed) return
            signal = null
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) password(title)
            else prompting = false
        }
        try {
            val builder = BiometricPrompt.Builder(activity).setTitle(title)
            when {
                Build.VERSION.SDK_INT >= 30 -> builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                Build.VERSION.SDK_INT == 29 -> {
                    @Suppress("DEPRECATION")
                    builder.setDeviceCredentialAllowed(true)
                }
                else -> builder.setNegativeButton(passwordLabel, activity.mainExecutor) { _, _ -> fallback() }
            }
            builder.build().authenticate(request, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (signal !== request || activity.isDestroyed) return
                    signal = null
                    prompting = false
                    if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && secure()) unlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (signal !== request) return
                    if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                        signal = null
                        prompting = false
                    } else fallback()
                }
            })
        } catch (_: RuntimeException) { fallback() }
    }
}
