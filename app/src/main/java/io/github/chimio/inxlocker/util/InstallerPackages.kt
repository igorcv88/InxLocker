@file:Suppress("DEPRECATION")

package io.github.chimio.inxlocker.util

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock

/**
 * Packages that handle a package-archive install, read from PackageManager (no package names are
 * hard-coded). Used only by the strict-target mode, to tell "another installer was named
 * explicitly" apart from an unrelated explicit component.
 */
internal object InstallerPackages {
    private const val TAG = "InstallerPackages"
    private const val TTL_MS = 60_000L

    @Volatile private var cached: Set<String> = emptySet()
    @Volatile private var readAt = 0L

    fun isInstaller(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName in installers()
    }

    /** True/false when PackageManager answered, null when it could not be asked. */
    fun isAvailableInstaller(packageName: String?): Boolean? {
        if (packageName.isNullOrBlank()) return false
        if (ComponentResolver.obtainPackageManager() == null) return null
        return packageName in installers()
    }

    fun invalidate() { readAt = 0L; sessionTargets.clear() }

    private val sessionTargets = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, RouteDecision.SessionTarget>>()

    /**
     * How the package's activities for this session action would be launched, from their declared
     * launch modes (PackageManager only, no content provider). Null when PackageManager is unavailable.
     *
     * When [forcedClass] is set, IntentRedirector launches that component explicitly, so only its
     * own launch mode matters and it needs no intent filter for the action.
     */
    fun sessionTarget(packageName: String?, action: String?, forcedClass: String? = null): RouteDecision.SessionTarget? {
        if (packageName.isNullOrBlank() || action.isNullOrBlank()) return null
        val key = "$packageName $action ${forcedClass.orEmpty()}"
        val now = SystemClock.elapsedRealtime()
        sessionTargets[key]?.let { (at, value) -> if (now - at < TTL_MS) return value }
        val pm = ComponentResolver.obtainPackageManager() ?: return null
        val infos = if (forcedClass.isNullOrBlank()) {
            runCatching {
                pm.queryIntentActivities(Intent(action).setPackage(packageName), PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { it.activityInfo }
            }.onFailure { w(TAG, "session query failed: ${it.javaClass.simpleName}") }.getOrNull() ?: return null
        } else {
            try {
                listOf(pm.getActivityInfo(ComponentName(packageName, forcedClass), 0))
            } catch (_: PackageManager.NameNotFoundException) {
                emptyList()
            } catch (t: Throwable) {
                w(TAG, "session component query failed: ${t.javaClass.simpleName}")
                return null
            }
        }
        val modes = infos.map { it.launchMode to it.documentLaunchMode }
        val value = classifySession(modes)
        sessionTargets[key] = now to value
        i(
            TAG,
            "session target package=$packageName action=$action forced=${!forcedClass.isNullOrBlank()} " +
                "activities=${modes.size} target=$value"
        )
        return value
    }

    /** launchMode/documentLaunchMode pairs of every activity that would receive the action. */
    internal fun classifySession(modes: List<Pair<Int, Int>>): RouteDecision.SessionTarget {
        if (modes.isEmpty()) return RouteDecision.SessionTarget.NO_HANDLER
        // ActivityInfo.LAUNCH_SINGLE_TASK = 2, LAUNCH_SINGLE_INSTANCE = 3, LAUNCH_SINGLE_INSTANCE_PER_TASK = 4;
        // DOCUMENT_LAUNCH_INTO_EXISTING = 1, DOCUMENT_LAUNCH_ALWAYS = 2.
        val newTask = modes.any { (launch, document) -> launch in 2..4 || document == 1 || document == 2 }
        return if (newTask) RouteDecision.SessionTarget.NEW_TASK else RouteDecision.SessionTarget.RESULT_PRESERVING
    }

    private fun installers(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        if (readAt != 0L && now - readAt < TTL_MS) return cached
        val pm = ComponentResolver.obtainPackageManager() ?: return cached
        val probes = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(
                Uri.parse("content://inxlocker.probe/p.apk"), InstallableFormat.PACKAGE_ARCHIVE
            ),
            Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(
                Uri.parse("content://inxlocker.probe/p.apk"), InstallableFormat.PACKAGE_ARCHIVE
            ),
        )
        val found = HashSet<String>()
        for (probe in probes) {
            runCatching { pm.queryIntentActivities(probe, PackageManager.MATCH_ALL) }
                .onFailure { w(TAG, "query failed: ${it.javaClass.simpleName}") }
                .getOrNull()
                ?.forEach { info -> info.activityInfo?.packageName?.let(found::add) }
        }
        cached = found
        readAt = now
        i(TAG, "installer packages=${found.sorted()}")
        return found
    }
}
