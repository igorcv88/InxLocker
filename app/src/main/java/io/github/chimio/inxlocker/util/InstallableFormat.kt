package io.github.chimio.inxlocker.util

/**
 * Recognises an installable package from an intent's MIME type and data URI, as plain strings so the
 * rule runs in system_server without touching a content provider (no binder call into the caller
 * while ActivityStarter holds its locks) and is unit-testable on the JVM.
 *
 * A bundle MIME type is accepted on its own; a generic one (or none) only with a known extension.
 */
object InstallableFormat {
    const val PACKAGE_ARCHIVE = "application/vnd.android.package-archive"

    enum class Format { APK, APKS, APKM, XAPK }

    private val bundleTypes = mapOf(
        PACKAGE_ARCHIVE to Format.APK,
        "application/vnd.apkm" to Format.APKM,
        "application/vnd.apkmirror.apkm" to Format.APKM,
        "application/xapk-package-archive" to Format.XAPK,
        "application/vnd.xapk" to Format.XAPK,
        "application/vnd.apks" to Format.APKS,
    )

    private val conflictingTopLevel = listOf("image/", "video/", "audio/", "text/", "font/", "model/", "message/")

    // Longest first: ".apk.1" must win over ".1", ".apks" over ".apk".
    private val extensions = listOf(
        ".apk.1" to Format.APK,
        ".apkm" to Format.APKM,
        ".apks" to Format.APKS,
        ".xapk" to Format.XAPK,
        ".apk" to Format.APK,
    )

    /** The format, or null when neither the type nor the URI names an installable package. */
    fun classify(type: String?, data: String?): Format? {
        val mime = type?.trim()?.lowercase()?.substringBefore(';')?.trim()
        if (!mime.isNullOrEmpty()) bundleTypes[mime]?.let { return it }
        // A MIME type that names another kind of content wins over a misleading extension;
        // generic and archive types (application/*, */*, none) still defer to the extension.
        if (mime != null && conflictingTopLevel.any { mime.startsWith(it) }) return null
        if (!schemeAllowed(data)) return null
        return extensionFormat(data)
    }

    /** Lower-case extension of the URI's last path segment, ignoring query and fragment. */
    fun extension(data: String?): String? {
        val name = lastSegment(data) ?: return null
        return extensions.firstOrNull { name.endsWith(it.first) }?.first
    }

    private fun extensionFormat(data: String?): Format? {
        val name = lastSegment(data)
        if (name != null) extensions.firstOrNull { name.endsWith(it.first) }?.let { return it.second }
        // Previous behaviour: the whole string, for providers that carry the name in the query.
        val whole = data?.lowercase() ?: return null
        return extensions.firstOrNull { whole.endsWith(it.first) }?.second
    }

    private fun schemeAllowed(data: String?): Boolean {
        val d = data?.lowercase() ?: return false
        return d.startsWith("file://") || d.startsWith("content://")
    }

    private fun lastSegment(data: String?): String? {
        if (data.isNullOrEmpty()) return null
        val path = data.substringBefore('#').substringBefore('?')
        val segment = decode(path.substringAfterLast('/')).lowercase()
        // Some providers encode the whole path into one segment ("primary%3ADownload%2Fx.apkm").
        return segment.substringAfterLast('/').substringAfterLast(':').ifEmpty { null }
    }

    private fun decode(s: String): String {
        if ('%' !in s) return s
        val out = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) { out.write(hex); i += 3; continue }
            }
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /**
     * Metadata only: scheme, authority and the recognised extension. The path, file name and query
     * are never logged.
     */
    fun redact(data: String?): String {
        if (data.isNullOrEmpty()) return "none"
        val scheme = data.substringBefore("://", "")
        if (scheme.isEmpty()) return "opaque"
        val authority = data.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringAfterLast('@')
        return "$scheme://$authority/…${extension(data) ?: ""}"
    }
}
