package io.github.chimio.inxlocker.util

/**
 * The redirect decision for one intent, separated from Android types so every branch is
 * unit-testable. The reason is logged verbatim: a missed interception has to be distinguishable
 * from a rendering problem in the installer it lands on.
 */
object RouteDecision {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_INSTALL_PACKAGE = "android.intent.action.INSTALL_PACKAGE"
    const val ACTION_DELETE = "android.intent.action.DELETE"
    const val ACTION_UNINSTALL_PACKAGE = "android.intent.action.UNINSTALL_PACKAGE"
    const val ACTION_CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL"
    const val ACTION_CONFIRM_PERMISSIONS = "android.content.pm.action.CONFIRM_PERMISSIONS"

    private val handledActions = setOf(
        ACTION_VIEW, ACTION_INSTALL_PACKAGE, ACTION_CONFIRM_INSTALL, ACTION_CONFIRM_PERMISSIONS,
        ACTION_UNINSTALL_PACKAGE, ACTION_DELETE,
    )
    val uninstallActions = setOf(ACTION_DELETE, ACTION_UNINSTALL_PACKAGE)
    private val installActions = setOf(
        ACTION_INSTALL_PACKAGE, ACTION_CONFIRM_INSTALL, ACTION_CONFIRM_PERMISSIONS,
        ACTION_UNINSTALL_PACKAGE, ACTION_DELETE,
    )

    data class Input(
        val action: String?,
        val type: String?,
        val data: String?,
        /** Package of the explicit component, or null when the intent names none. */
        val componentPackage: String?,
        val forcedPackages: Set<String> = emptySet(),
        val selectedInstaller: String? = null,
        val strictTarget: Boolean = false,
        /** Whether the explicit component's package handles package-archive installs. */
        val componentIsInstaller: Boolean = false,
        val interceptUninstall: Boolean = false,
        val interceptSessionInstall: Boolean = false,
        /**
         * Whether the selected installer is installed and handles package archives: false keeps the
         * native route (redirecting to a missing package would fail the launch), null means unknown
         * (PackageManager unavailable) and keeps the previous behaviour.
         */
        val selectedAvailable: Boolean? = null,
        /**
         * How the selected installer receives a session confirmation (CONFIRM_* actions only); null
         * when unknown (PackageManager unavailable): the previous behaviour.
         */
        val sessionTarget: SessionTarget? = null,
        /** The user's explicit choice to send session confirmations even to an incompatible target. */
        val allowIncompatibleSessionTarget: Boolean = false,
        /**
         * Send confirmations for a [SessionTarget.NEW_TASK] installer through InxLocker's own bridge
         * activity, which stays in the caller's task, keeps its result and answers it from the session's
         * outcome. Takes precedence over [allowIncompatibleSessionTarget].
         */
        val sessionBridge: Boolean = false,
        /** The bridge's own forward to the installer ([SessionBridge.EXTRA_FORWARDED]). */
        val bridgeForwarded: Boolean = false,
    )

    /**
     * A session confirmation is started with startActivityForResult by the app that owns the session
     * (Files by Google, stores). If the receiving activity starts a new task (singleInstance,
     * singleTask, singleInstancePerTask, document modes), the platform cancels that result at launch;
     * the caller sees RESULT_CANCELED and abandons its session before anyone can confirm it.
     */
    enum class SessionTarget { RESULT_PRESERVING, NEW_TASK, NO_HANDLER }

    data class Decision(
        val redirect: Boolean,
        val reason: String,
        val format: InstallableFormat.Format?,
        /** Redirect to the session bridge activity, which forwards to the selected installer. */
        val bridge: Boolean = false,
    )

    fun decide(i: Input): Decision {
        val format = InstallableFormat.classify(i.type, i.data)
        if (i.action !in handledActions) return Decision(false, "action-not-handled", format)
        // Routing it again would send the bridge to itself (each copy forwarding to the next).
        if (i.bridgeForwarded) return Decision(false, "bridge-forward", format)
        if (format == null && i.action !in installActions) return Decision(false, "not-installable", null)
        if (i.componentPackage != null) {
            val allowed = when {
                i.componentPackage in i.forcedPackages -> true
                i.strictTarget && i.componentIsInstaller && !i.selectedInstaller.isNullOrBlank()
                    && i.componentPackage != i.selectedInstaller -> true
                else -> false
            }
            if (!allowed) {
                val why = if (i.componentPackage == i.selectedInstaller) "explicit-selected-installer"
                else if (i.componentIsInstaller) "explicit-other-installer(strict-off)"
                else "explicit-component"
                return Decision(false, why, format)
            }
        }
        val uninstall = i.action == ACTION_DELETE || i.action == ACTION_UNINSTALL_PACKAGE
        if (!uninstall) {
            if (i.selectedInstaller.isNullOrBlank()) return Decision(false, "no-selected-installer", format)
            if (i.selectedAvailable == false) return Decision(false, "selected-installer-unavailable", format)
        }
        return when (i.action) {
            ACTION_DELETE, ACTION_UNINSTALL_PACKAGE ->
                if (i.interceptUninstall) Decision(true, "uninstall", format)
                else Decision(false, "uninstall-interception-off", format)
            ACTION_CONFIRM_INSTALL, ACTION_CONFIRM_PERMISSIONS -> when {
                !i.interceptSessionInstall -> Decision(false, "session-interception-off", format)
                i.sessionTarget == SessionTarget.NO_HANDLER ->
                    Decision(false, "selected-installer-no-session-handler", format)
                i.sessionTarget == SessionTarget.NEW_TASK && i.sessionBridge ->
                    Decision(true, "session(bridge)", format, bridge = true)
                i.sessionTarget == SessionTarget.NEW_TASK && !i.allowIncompatibleSessionTarget ->
                    Decision(false, "selected-installer-session-new-task", format)
                i.sessionTarget == SessionTarget.NEW_TASK -> Decision(true, "session(new-task-allowed)", format)
                else -> Decision(true, "session", format)
            }
            else -> Decision(
                true,
                if (i.componentPackage != null && i.componentPackage !in i.forcedPackages) "strict-target"
                else "installable",
                format,
            )
        }
    }
}
