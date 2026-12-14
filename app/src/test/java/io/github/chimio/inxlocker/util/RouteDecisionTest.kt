package io.github.chimio.inxlocker.util

import io.github.chimio.inxlocker.util.InstallableFormat.Format
import io.github.chimio.inxlocker.util.RouteDecision.Input
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallableFormatTest {
    @Test fun packageArchiveMimeIsApkWhateverTheUri() {
        assertEquals(Format.APK, InstallableFormat.classify(InstallableFormat.PACKAGE_ARCHIVE, "content://a/b/123"))
        assertEquals(Format.APK, InstallableFormat.classify("Application/Vnd.Android.Package-Archive; x=1", null))
    }

    @Test fun bundleMimesAreRecognisedWithoutExtension() {
        assertEquals(Format.APKM, InstallableFormat.classify("application/vnd.apkm", "content://p/doc/42"))
        assertEquals(Format.XAPK, InstallableFormat.classify("application/xapk-package-archive", "content://p/doc/42"))
    }

    @Test fun genericMimeNeedsAnInstallableExtension() {
        assertEquals(Format.APKM, InstallableFormat.classify("application/octet-stream", "content://com.mixplorer.file/root/x/App.apkm"))
        assertEquals(Format.XAPK, InstallableFormat.classify("*/*", "file:///sdcard/Download/a.XAPK"))
        assertEquals(Format.APKS, InstallableFormat.classify(null, "content://p/a.apks?x=1#f"))
        assertEquals(Format.APK, InstallableFormat.classify(null, "file:///sdcard/a.apk.1"))
        assertNull(InstallableFormat.classify("application/octet-stream", "content://p/a.zip"))
        assertNull(InstallableFormat.classify("application/zip", "content://p/document/42"))
    }

    @Test fun encodedDocumentIdsAreDecoded() {
        assertEquals(Format.APKM, InstallableFormat.classify(null,
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FApp.apkm"))
    }

    @Test fun onlyFileAndContentSchemesCountForExtensions() {
        assertNull(InstallableFormat.classify(null, "https://example.invalid/a.apk"))
    }

    @Test fun apkmIsNotMistakenForApk() {
        assertEquals(".apkm", InstallableFormat.extension("content://p/a.apkm"))
        assertEquals(".apk", InstallableFormat.extension("content://p/a.apk"))
        assertNull(InstallableFormat.extension("content://p/a.apkx"))
    }

    @Test fun redactKeepsOnlySchemeAuthorityAndExtension() {
        val r = InstallableFormat.redact("content://user@com.mixplorer.file/root/Private Name/App.apkm?sig=1")
        assertEquals("content://com.mixplorer.file/….apkm", r)
        assertFalse(r.contains("Private"))
        assertEquals("none", InstallableFormat.redact(null))
    }
}

class RouteDecisionTest {
    private val selected = "com.example.installer.test"
    private val other = "com.example.installer"

    private fun view(type: String?, data: String?, component: String? = null, strict: Boolean = false,
                     installer: Boolean = false) = RouteDecision.decide(
        Input(RouteDecision.ACTION_VIEW, type, data, component, selectedInstaller = selected,
            strictTarget = strict, componentIsInstaller = installer)
    )

    @Test fun apkmViewWithGenericMimeIsRedirected() {
        val d = view("application/octet-stream", "content://p/x.apkm")
        assertTrue(d.redirect)
        assertEquals(Format.APKM, d.format)
        assertEquals("installable", d.reason)
    }

    @Test fun xapkAndApksAreRedirected() {
        assertTrue(view(null, "content://p/x.xapk").redirect)
        assertTrue(view(null, "file:///x.apks").redirect)
    }

    @Test fun nonInstallableViewIsKeptWithReason() {
        val d = view("image/png", "content://p/x.png")
        assertFalse(d.redirect)
        assertEquals("not-installable", d.reason)
    }

    @Test fun explicitOtherInstallerIsKeptUnlessStrict() {
        val off = view("application/vnd.apkm", "content://p/x", component = other, installer = true)
        assertFalse(off.redirect)
        assertEquals("explicit-other-installer(strict-off)", off.reason)
        val on = view("application/vnd.apkm", "content://p/x", component = other, strict = true, installer = true)
        assertTrue(on.redirect)
        assertEquals("strict-target", on.reason)
    }

    @Test fun strictNeverTakesOverNonInstallerOrSelectedComponents() {
        val app = view(null, "content://p/x.apk", component = "com.example.viewer", strict = true, installer = false)
        assertFalse(app.redirect)
        assertEquals("explicit-component", app.reason)
        val self = view(null, "content://p/x.apk", component = selected, strict = true, installer = true)
        assertFalse(self.redirect)
        assertEquals("explicit-selected-installer", self.reason)
    }

    @Test fun strictWithoutSelectionKeepsThePreviousBehaviour() {
        val d = RouteDecision.decide(Input(RouteDecision.ACTION_VIEW, null, "content://p/x.apkm", other,
            selectedInstaller = "", strictTarget = true, componentIsInstaller = true))
        assertFalse(d.redirect)
    }

    @Test fun forcedComponentPackagesStillRedirect() {
        val d = RouteDecision.decide(Input(RouteDecision.ACTION_VIEW, null, "content://p/x.apk", other,
            forcedPackages = setOf(other), selectedInstaller = selected))
        assertTrue(d.redirect)
        assertEquals("installable", d.reason)
    }

    @Test fun installActionsNeedNoFormatAndKeepTheirSwitches() {
        assertTrue(RouteDecision.decide(Input(RouteDecision.ACTION_INSTALL_PACKAGE, null, null, null,
            selectedInstaller = selected)).redirect)
        val del = RouteDecision.decide(Input(RouteDecision.ACTION_DELETE, null, "package:x", null))
        assertFalse(del.redirect)
        assertEquals("uninstall-interception-off", del.reason)
        assertTrue(RouteDecision.decide(Input(RouteDecision.ACTION_DELETE, null, "package:x", null,
            interceptUninstall = true)).redirect)
        val confirm = RouteDecision.decide(Input(RouteDecision.ACTION_CONFIRM_INSTALL, null, null, null,
            selectedInstaller = selected))
        assertEquals("session-interception-off", confirm.reason)
        assertTrue(RouteDecision.decide(Input(RouteDecision.ACTION_CONFIRM_INSTALL, null, null, null,
            interceptSessionInstall = true, selectedInstaller = selected)).redirect)
    }

    @Test fun unrelatedActionsAreNotHandled() {
        val d = RouteDecision.decide(Input("android.intent.action.SEND", "application/vnd.apkm", null, null))
        assertFalse(d.redirect)
        assertEquals("action-not-handled", d.reason)
    }

    @Test fun unavailableOrMissingSelectionKeepsTheNativeRoute() {
        val gone = RouteDecision.decide(Input(RouteDecision.ACTION_VIEW, null, "content://p/x.apkm", null,
            selectedInstaller = selected, selectedAvailable = false))
        assertFalse(gone.redirect)
        assertEquals("selected-installer-unavailable", gone.reason)
        val unknown = RouteDecision.decide(Input(RouteDecision.ACTION_VIEW, null, "content://p/x.apkm", null,
            selectedInstaller = selected, selectedAvailable = null))
        assertTrue(unknown.redirect)
        val none = RouteDecision.decide(Input(RouteDecision.ACTION_INSTALL_PACKAGE, null, null, null,
            selectedInstaller = ""))
        assertFalse(none.redirect)
        assertEquals("no-selected-installer", none.reason)
        // Uninstall routes follow their own target setting and are not gated by the install selection.
        assertTrue(RouteDecision.decide(Input(RouteDecision.ACTION_DELETE, null, "package:x", null,
            selectedInstaller = "", interceptUninstall = true, selectedAvailable = false)).redirect)
    }

    @Test fun aConflictingSpecificMimeWinsOverTheExtension() {
        assertEquals(null, InstallableFormat.classify("image/png", "content://p/x.apk"))
        assertEquals(null, InstallableFormat.classify("text/plain", "file:///x.apkm"))
        assertEquals(Format.APKM, InstallableFormat.classify("application/zip", "content://p/x.apkm"))
        assertEquals(Format.XAPK, InstallableFormat.classify("*/*", "content://p/x.xapk"))
    }
}
