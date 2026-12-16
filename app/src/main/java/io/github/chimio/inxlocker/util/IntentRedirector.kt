@file:Suppress("DEPRECATION")

package io.github.chimio.inxlocker.util

import android.content.ComponentName
import android.content.Intent

object IntentRedirector {

    private const val KEY_FORCED_INSTALLER_COMPONENTS = "forced_installer_components"
    private const val KEY_FOLLOW_UNINSTALL_WITH_INSTALLER = "follow_uninstall_with_installer"
    private const val KEY_SELECTED_UNINSTALLER_PACKAGE = "selected_uninstaller_package"
    private const val TAG = "InstallerRedirect"

    private fun getSelectedInstallerPackage(): String? {
        val value = PrefsProvider.getString("selected_installer_package", "")
        return if (value.isNullOrBlank()) null else value
    }

    private fun getSelectedUninstallerPackage(): String? {
        val value = PrefsProvider.getString(KEY_SELECTED_UNINSTALLER_PACKAGE, "")
        return if (value.isNullOrBlank()) null else value
    }

    private fun getFollowUninstallWithInstaller(): Boolean {
        return PrefsProvider.getBoolean(KEY_FOLLOW_UNINSTALL_WITH_INSTALLER, true)
    }

    private fun getTargetPackageForIntent(intent: Intent): String? {
        val isUninstall = intent.action == ACTION_DELETE || intent.action == ACTION_UNINSTALL_PACKAGE
        return if (isUninstall) {
            if (getFollowUninstallWithInstaller()) getSelectedInstallerPackage() else getSelectedUninstallerPackage()
        } else {
            getSelectedInstallerPackage()
        }
    }

    private fun getForcedComponentForPackage(packageName: String): ComponentName? {
        val forced = PrefsProvider.getStringSet(KEY_FORCED_INSTALLER_COMPONENTS)
        val entry = forced.firstOrNull { it.startsWith("$packageName/") } ?: return null
        val className = entry.substringAfter('/', "")
        if (className.isBlank()) return null
        return ComponentName(packageName, className)
    }

    private const val ACTION_INSTALL_PACKAGE = "android.intent.action.INSTALL_PACKAGE"
    private const val ACTION_UNINSTALL_PACKAGE = Intent.ACTION_UNINSTALL_PACKAGE
    private const val ACTION_DELETE = Intent.ACTION_DELETE

    fun redirect(intent: Intent, tag: String = TAG, bridge: Boolean = false) {
        try {
            val original = IntentSnapshot.capture(intent)
            applyRedirection(intent)
            if (bridge) throughBridge(intent)
            logRedirection(original, intent, tag)
        } catch (e: Exception) {
            e(tag, "Redirect intent error: ${e.message}", e)
        }
    }

    private fun applyRedirection(intent: Intent) {
        val isUninstall = intent.action == ACTION_DELETE || intent.action == ACTION_UNINSTALL_PACKAGE
        val targetPackage = getTargetPackageForIntent(intent)
        // 先规范化 action：INSTALL_PACKAGE 会被转成 VIEW，后面查候选组件时要按最终 action 匹配
        normalizeAction(intent)

        if (!targetPackage.isNullOrBlank()) {
            if (isUninstall) {

                intent.component = null
                intent.setPackage(targetPackage)
            } else {
                val forcedComponent = getForcedComponentForPackage(targetPackage)
                if (forcedComponent != null) {
                    intent.component = forcedComponent
                    intent.`package` = null
                } else {
                    // 先按原有行为只设 package；若系统会把它交给第三方 Resolver（HarmonyOS/EMUI 的
                    // HwResolverActivity 会无视 package 直接抢占安装类 Intent），改下发显式 component。
                    intent.component = null
                    intent.setPackage(targetPackage)
                    val explicitComponent = ComponentResolver.resolveExplicitComponent(intent, targetPackage)
                    if (explicitComponent != null) {
                        intent.component = explicitComponent
                        intent.`package` = null
                        i(TAG, "Using explicit component to bypass resolver hijack: $explicitComponent")
                    }
                }
            }
            // Session confirmations expect an activity result: NEW_TASK would cancel it and make the
            // caller abandon the session, so their original flags are kept (see RedirectFlags).
            val extraFlags = RedirectFlags.flagsToAdd(intent.action)
            if (extraFlags != 0) intent.addFlags(extraFlags)
        } else {
            if (isUninstall) {
                intent.component = null
                intent.`package` = null
            }
        }
    }

    /**
     * The installer the intent now names (component or package) moves into the bridge's extras and
     * the intent goes to SessionConfirmBridgeActivity. Flags stay the caller's (no NEW_TASK): the
     * bridge opens in the caller's task and keeps its activity result (see RouteDecision.sessionBridge).
     */
    private fun throughBridge(intent: Intent) {
        val target = intent.component
        val targetPackage = target?.packageName ?: intent.`package` ?: return
        intent.putExtra(SessionBridge.EXTRA_TARGET_PACKAGE, targetPackage)
        if (target != null) intent.putExtra(SessionBridge.EXTRA_TARGET_CLASS, target.className)
        intent.`package` = null
        intent.component = ComponentName(SessionBridge.PACKAGE, SessionBridge.ACTIVITY)
    }

    private fun normalizeAction(intent: Intent) {
        when {
            intent.action == ACTION_INSTALL_PACKAGE -> intent.action = Intent.ACTION_VIEW
            intent.action == ACTION_DELETE || intent.action == ACTION_UNINSTALL_PACKAGE -> {
                i(TAG, "Intercept uninstall intent, redirecting to specified installer")
            }

            intent.action.isNullOrEmpty() -> intent.action = Intent.ACTION_VIEW
        }
    }

    private fun logRedirection(original: IntentSnapshot, current: Intent, tag: String) {
        // One line, metadata only: extras are listed by key, never by value.
        i(
            tag,
            "routed from=${original.component?.flattenToShortString() ?: original.packageName ?: "<resolver>"} " +
                "to=${current.component?.flattenToShortString() ?: current.`package` ?: "<system default>"} " +
                "action=${original.action}->${current.action} flags=0x${Integer.toHexString(current.flags)} " +
                "extras=${current.extras?.keySet()?.sorted() ?: "none"}"
        )
        if (current.action == ACTION_DELETE || current.action == ACTION_UNINSTALL_PACKAGE) {
            i(tag, "- Intercept uninstall intent, redirecting to specified installer")
        }
    }
}
