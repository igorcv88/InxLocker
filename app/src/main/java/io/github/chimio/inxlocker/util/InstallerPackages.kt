@file:Suppress("DEPRECATION")

package io.github.chimio.inxlocker.util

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

    fun invalidate() { readAt = 0L }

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
