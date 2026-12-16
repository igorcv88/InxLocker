package io.github.chimio.inxlocker.util

/**
 * Names shared by the redirector (system_server) and the bridge activity (module process). Kept
 * free of Android types so the routing tests can use them.
 */
object SessionBridge {
    const val PACKAGE = "io.github.chimio.inxlocker"
    const val ACTIVITY = "io.github.chimio.inxlocker.ui.activity.SessionConfirmBridgeActivity"
    const val EXTRA_TARGET_PACKAGE = "io.github.chimio.inxlocker.extra.BRIDGE_TARGET_PACKAGE"
    const val EXTRA_TARGET_CLASS = "io.github.chimio.inxlocker.extra.BRIDGE_TARGET_CLASS"
    /** Set on the bridge's own launch of the installer: the router must leave that intent alone. */
    const val EXTRA_FORWARDED = "io.github.chimio.inxlocker.extra.BRIDGE_FORWARDED"

    /** Longest wait for the session's outcome; the caller then gets RESULT_CANCELED. */
    const val TIMEOUT_MS = 10 * 60 * 1000L

    enum class Outcome { INSTALLED, FAILED, NO_SESSION, INVALID, LAUNCH_FAILED, BACK, GONE, TIMEOUT }

    /** The activity result the caller receives: RESULT_OK (-1) only for a session that installed. */
    fun resultCode(outcome: Outcome): Int = if (outcome == Outcome.INSTALLED) -1 else 0
}
