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

    /** The confirmation actions the bridge carries. */
    val ACTIONS = setOf("android.content.pm.action.CONFIRM_INSTALL", "android.content.pm.action.CONFIRM_PERMISSIONS")

    /**
     * Whether a start request is the bridge's own forward of a confirmation, so system_server may
     * launch it as the app that launched the bridge (as startActivityAsCaller does). Every input is
     * read by system_server itself: the source activity record and its launch uid, never an extra
     * alone. The installer then sees the session owner as its launcher and checks ownership itself.
     */
    fun launchAsOriginalCaller(
        action: String?,
        forwarded: Boolean,
        explicit: Boolean,
        sourcePackage: String?,
        sourceClass: String?,
        sourceProcessUid: Int,
        sourceLaunchedFromUid: Int,
        sourceLaunchedFromPackage: String?,
    ): Boolean = forwarded && explicit && action in ACTIONS &&
        sourcePackage == PACKAGE && sourceClass == ACTIVITY &&
        sourceLaunchedFromUid >= 0 && sourceLaunchedFromUid != sourceProcessUid &&
        !sourceLaunchedFromPackage.isNullOrBlank()

    enum class Outcome { INSTALLED, FAILED, NO_SESSION, INVALID, LAUNCH_FAILED, BACK, GONE, TIMEOUT }

    /** The activity result the caller receives: RESULT_OK (-1) only for a session that installed. */
    fun resultCode(outcome: Outcome): Int = if (outcome == Outcome.INSTALLED) -1 else 0
}
