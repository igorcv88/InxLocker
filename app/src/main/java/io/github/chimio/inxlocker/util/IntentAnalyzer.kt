@file:Suppress("DEPRECATION")

package io.github.chimio.inxlocker.util

import android.content.Intent

object IntentAnalyzer {
    private const val TAG = "IntentAnalyzer"

    sealed class Result {
        /** [bridge]: through the session bridge activity (RouteDecision.Decision.bridge). */
        data class ShouldRedirect(val bridge: Boolean = false) : Result()
        object ShouldNotRedirect : Result()
    }

    fun analyze(intent: Intent): Result = runCatching {
        val component = intent.component
        val strict = PrefsProvider.getBoolean(PrefsProvider.KEY_STRICT_INSTALLER_TARGET, false)
        val selected = PrefsProvider.getString(PrefsProvider.KEY_SELECTED_INSTALLER_PACKAGE, "")
        val forcedComponents = PrefsProvider.getStringSet(PrefsProvider.KEY_FORCED_INSTALLER_COMPONENTS)
        val forcedComponentPackages = forcedComponents
            .mapNotNull { it.substringBefore('/', missingDelimiterValue = "").takeIf { pkg -> pkg.isNotBlank() } }
            .toSet()
        val data = intent.data?.toString()
        val decision = RouteDecision.decide(
            RouteDecision.Input(
                action = intent.action,
                type = intent.type,
                data = data,
                componentPackage = component?.packageName,
                forcedPackages = forcedComponentPackages,
                selectedInstaller = selected,
                strictTarget = strict,
                // PackageManager is only asked when the answer can change the decision.
                componentIsInstaller = component != null && strict &&
                    InstallerPackages.isInstaller(component.packageName),
                interceptUninstall = PrefsProvider.getBoolean(PrefsProvider.KEY_INTERCEPT_UNINSTALL, false),
                interceptSessionInstall = PrefsProvider.getBoolean(PrefsProvider.KEY_INTERCEPT_SESSION_INSTALL, false),
                selectedAvailable = if (intent.action in RouteDecision.uninstallActions) null
                else InstallerPackages.isAvailableInstaller(selected),
                sessionTarget = if (intent.action == RouteDecision.ACTION_CONFIRM_INSTALL ||
                    intent.action == RouteDecision.ACTION_CONFIRM_PERMISSIONS
                ) InstallerPackages.sessionTarget(
                    selected,
                    intent.action,
                    // Same lookup as IntentRedirector: a forced component is launched explicitly.
                    forcedClass = forcedComponents.firstOrNull { !selected.isNullOrBlank() && it.startsWith("$selected/") }
                        ?.substringAfter('/', ""),
                ) else null,
                allowIncompatibleSessionTarget =
                    PrefsProvider.getBoolean(PrefsProvider.KEY_ALLOW_INCOMPATIBLE_SESSION_TARGET, false),
                sessionBridge = PrefsProvider.getBoolean(PrefsProvider.KEY_SESSION_BRIDGE, true),
                bridgeForwarded = runCatching { intent.getBooleanExtra(SessionBridge.EXTRA_FORWARDED, false) }
                    .getOrDefault(false),
            )
        )
        // One line per intent, metadata only: no file name, path, query or extras.
        if (decision.reason != "action-not-handled") {
            i(
                TAG,
                "route decision=${if (decision.redirect) "redirect" else "keep"} reason=${decision.reason} " +
                    "action=${intent.action} type=${intent.type ?: "none"} data=${InstallableFormat.redact(data)} " +
                    "format=${decision.format ?: "none"} component=${component?.flattenToShortString() ?: "none"} " +
                    "package=${intent.`package` ?: "none"} selected=${selected?.ifBlank { null } ?: "none"} strict=$strict"
            )
        }
        if (decision.redirect) Result.ShouldRedirect(decision.bridge) else Result.ShouldNotRedirect
    }.getOrElse {
        e(TAG, "route decision=keep reason=error:${it.javaClass.simpleName}")
        Result.ShouldNotRedirect
    }

    /** Extras by key only: values can carry file names or caller data. */
    fun formatExtras(intent: Intent): String =
        intent.extras?.keySet()?.sorted()?.joinToString(", ", "{", "}") ?: "null"
}
