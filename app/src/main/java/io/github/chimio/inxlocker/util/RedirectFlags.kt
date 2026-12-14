package io.github.chimio.inxlocker.util

import android.content.Intent

/**
 * Decides which launch flags the redirector may add to an intercepted intent.
 *
 * Session confirmation intents (CONFIRM_INSTALL / CONFIRM_PERMISSIONS) are started by the
 * installing app with startActivityForResult and the installer's answer is delivered as the
 * activity result. Adding FLAG_ACTIVITY_NEW_TASK makes ActivityStarter cancel that result
 * ("Activity is launching as a new task, so cancelling activity result"), the caller receives
 * RESULT_CANCELED immediately and abandons the session before the user can confirm it.
 * For these actions the caller's original flags are kept untouched.
 */
internal object RedirectFlags {

    const val ACTION_CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL"
    const val ACTION_CONFIRM_PERMISSIONS = "android.content.pm.action.CONFIRM_PERMISSIONS"

    private val sessionConfirmationActions = setOf(
        ACTION_CONFIRM_INSTALL,
        ACTION_CONFIRM_PERMISSIONS
    )

    /** Flags added to every other redirected intent; unchanged from the previous behavior. */
    const val DEFAULT_REDIRECT_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or
        Intent.FLAG_ACTIVITY_CLEAR_TOP or
        Intent.FLAG_GRANT_READ_URI_PERMISSION

    fun isSessionConfirmation(action: String?): Boolean = action in sessionConfirmationActions

    /** Flags to OR into the redirected intent; 0 means the original flags are kept as they are. */
    fun flagsToAdd(action: String?): Int =
        if (isSessionConfirmation(action)) 0 else DEFAULT_REDIRECT_FLAGS
}
