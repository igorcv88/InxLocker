package io.github.chimio.inxlocker.ui.activity

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import io.github.chimio.inxlocker.util.SessionBridge
import io.github.chimio.inxlocker.util.SessionBridge.Outcome
import io.github.chimio.inxlocker.util.i
import io.github.chimio.inxlocker.util.w

/**
 * Session confirmation bridge for installers whose confirmation activity starts a new task
 * (singleInstance & co.), where the platform cancels the caller's activity result at launch and
 * apps such as Files by Google abandon the session.
 *
 * Launched in the caller's task in place of the installer (IntentRedirector.throughBridge), with the
 * caller's flags, so the caller keeps waiting for a result. It starts the selected installer with
 * the same confirmation in its own task and answers the caller from the session itself:
 * RESULT_OK once the session installed, RESULT_CANCELED when it failed or was abandoned, on Back,
 * or after [SessionBridge.TIMEOUT_MS]. It draws nothing and lets touches through to the caller.
 */
class SessionConfirmBridgeActivity : Activity() {
    private companion object {
        const val TAG = "SessionBridge"
        const val STATE_LAUNCHED = "launched"
        const val STATE_DEADLINE = "deadline"
        val ACTIONS = setOf("android.content.pm.action.CONFIRM_INSTALL", "android.content.pm.action.CONFIRM_PERMISSIONS")
    }

    private val handler = Handler(Looper.getMainLooper())
    private var sessionId = -1
    private var launched = false
    private var deadline = 0L
    private var done = false
    private var callbackRegistered = false

    private val callback = object : PackageInstaller.SessionCallback() {
        override fun onCreated(id: Int) {}
        override fun onBadgingChanged(id: Int) {}
        override fun onActiveChanged(id: Int, active: Boolean) {}
        override fun onProgressChanged(id: Int, progress: Float) {}
        override fun onFinished(id: Int, success: Boolean) {
            if (id == sessionId) complete(if (success) Outcome.INSTALLED else Outcome.FAILED)
        }
    }

    private val timeout = Runnable { complete(Outcome.TIMEOUT) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val source = intent
        sessionId = source.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val targetPackage = source.getStringExtra(SessionBridge.EXTRA_TARGET_PACKAGE)
        // Only a launch for a result has a caller to answer; anything else (a stray or repeated
        // launch) closes at once instead of sitting over the screen.
        if (source.action !in ACTIONS || sessionId < 0 || targetPackage.isNullOrBlank() || callingActivity == null) {
            complete(Outcome.INVALID)
            return
        }
        val installer = packageManager.packageInstaller
        installer.registerSessionCallback(callback, handler)
        callbackRegistered = true
        if (installer.getSessionInfo(sessionId) == null) {
            complete(Outcome.NO_SESSION)
            return
        }
        launched = savedInstanceState?.getBoolean(STATE_LAUNCHED) ?: false
        deadline = savedInstanceState?.getLong(STATE_DEADLINE)?.takeIf { it > 0L }
            ?: (SystemClock.elapsedRealtime() + SessionBridge.TIMEOUT_MS)
        handler.postDelayed(timeout, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        if (!launched) forward(source, targetPackage)
    }

    private fun forward(source: Intent, targetPackage: String) {
        val caller = callingActivity?.packageName
        val targetClass = source.getStringExtra(SessionBridge.EXTRA_TARGET_CLASS)
            ?.takeIf { it.isNotBlank() } ?: resolveClass(source.action, targetPackage)
        if (targetClass == null) {
            w(TAG, "bridge session=$sessionId no confirmation activity in $targetPackage")
            complete(Outcome.LAUNCH_FAILED)
            return
        }
        val forward = Intent(source).apply {
            removeExtra(SessionBridge.EXTRA_TARGET_PACKAGE)
            removeExtra(SessionBridge.EXTRA_TARGET_CLASS)
            // Explicit, and marked: the router leaves it alone (no bridge-to-bridge loop).
            component = ComponentName(targetPackage, targetClass)
            `package` = null
            putExtra(SessionBridge.EXTRA_FORWARDED, true)
            // The installer opens in its own task; the caller's result stays with this activity.
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            // Activity.getReferrer() in the installer names the app that asked, not InxLocker.
            caller?.let { putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://$it")) }
        }
        try {
            startActivity(forward)
            launched = true
            i(TAG, "bridge session=$sessionId forwarded to=$targetPackage/$targetClass caller=${caller ?: "unknown"}")
        } catch (t: Throwable) {
            w(TAG, "bridge session=$sessionId forward failed: ${t.javaClass.simpleName}")
            complete(Outcome.LAUNCH_FAILED)
        }
    }

    /** The installer's activity for the confirmation action (the first match, as the resolver would). */
    private fun resolveClass(action: String?, targetPackage: String): String? = runCatching {
        packageManager.queryIntentActivities(Intent(action).setPackage(targetPackage), 0)
            .firstOrNull()?.activityInfo?.name
    }.getOrNull()

    override fun onResume() {
        super.onResume()
        // Back from the installer with the session gone and no callback seen (process restarted).
        if (launched && !done && packageManager.packageInstaller.getSessionInfo(sessionId) == null) {
            complete(Outcome.GONE)
        }
    }

    @Deprecated("Back before the session ends: the caller's request is cancelled, as the platform installer does.")
    override fun onBackPressed() {
        complete(Outcome.BACK)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCHED, launched)
        outState.putLong(STATE_DEADLINE, deadline)
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        if (callbackRegistered) {
            runCatching { packageManager.packageInstaller.unregisterSessionCallback(callback) }
            callbackRegistered = false
        }
        super.onDestroy()
    }

    private fun complete(outcome: Outcome) {
        if (done) return
        done = true
        handler.removeCallbacks(timeout)
        setResult(SessionBridge.resultCode(outcome))
        i(TAG, "bridge session=$sessionId outcome=${outcome.name.lowercase()}")
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
