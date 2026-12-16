package io.github.chimio.inxlocker.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBridgeTest {
    private fun decide(
        action: String? = "android.content.pm.action.CONFIRM_INSTALL",
        forwarded: Boolean = true,
        explicit: Boolean = true,
        sourcePackage: String? = SessionBridge.PACKAGE,
        sourceClass: String? = SessionBridge.ACTIVITY,
        processUid: Int = 10300,
        fromUid: Int = 10150,
        fromPackage: String? = "com.example.files",
    ) = SessionBridge.launchAsOriginalCaller(
        action, forwarded, explicit, sourcePackage, sourceClass, processUid, fromUid, fromPackage,
    )

    @Test fun bridgeForwardLaunchesAsTheAppThatLaunchedTheBridge() = assertTrue(decide())

    @Test fun permissionsConfirmationToo() =
        assertTrue(decide(action = "android.content.pm.action.CONFIRM_PERMISSIONS"))

    @Test fun unmarkedOrImplicitStartsKeepTheirIdentity() {
        assertFalse(decide(forwarded = false))
        assertFalse(decide(explicit = false))
    }

    @Test fun otherActionsKeepTheirIdentity() {
        assertFalse(decide(action = "android.intent.action.VIEW"))
        assertFalse(decide(action = "android.content.pm.action.CONFIRM_PRE_APPROVAL"))
        assertFalse(decide(action = null))
    }

    @Test fun onlyTheBridgeActivityMayAskForIt() {
        // An app that copies the extra gets nothing: the source record is not the bridge.
        assertFalse(decide(sourcePackage = "com.example.other"))
        assertFalse(decide(sourceClass = "io.github.chimio.inxlocker.ui.activity.MainActivity"))
        assertFalse(decide(sourcePackage = null, sourceClass = null))
    }

    @Test fun aBridgeLaunchedByInxLockerItselfOrUnknownKeepsItsIdentity() {
        assertFalse(decide(fromUid = 10300))
        assertFalse(decide(fromUid = -1))
        assertFalse(decide(fromPackage = null))
        assertFalse(decide(fromPackage = ""))
    }
}
