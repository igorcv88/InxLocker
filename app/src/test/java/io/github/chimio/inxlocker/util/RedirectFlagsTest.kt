package io.github.chimio.inxlocker.util

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedirectFlagsTest {

    @Test
    fun confirmInstall_addsNoFlags() {
        assertEquals(0, RedirectFlags.flagsToAdd(RedirectFlags.ACTION_CONFIRM_INSTALL))
    }

    @Test
    fun confirmPermissions_addsNoFlags() {
        assertEquals(0, RedirectFlags.flagsToAdd(RedirectFlags.ACTION_CONFIRM_PERMISSIONS))
    }

    @Test
    fun sessionConfirmation_neverGetsNewTaskOrClearTop() {
        listOf(RedirectFlags.ACTION_CONFIRM_INSTALL, RedirectFlags.ACTION_CONFIRM_PERMISSIONS).forEach {
            val flags = RedirectFlags.flagsToAdd(it)
            assertEquals(0, flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            assertEquals(0, flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    @Test
    fun view_keepsPreviousFlags() {
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION,
            RedirectFlags.flagsToAdd(Intent.ACTION_VIEW)
        )
    }

    @Test
    fun uninstallAndDelete_keepPreviousFlags() {
        assertEquals(RedirectFlags.DEFAULT_REDIRECT_FLAGS, RedirectFlags.flagsToAdd(Intent.ACTION_DELETE))
        assertEquals(RedirectFlags.DEFAULT_REDIRECT_FLAGS, RedirectFlags.flagsToAdd(Intent.ACTION_UNINSTALL_PACKAGE))
    }

    @Test
    fun installPackageAndNull_keepPreviousFlags() {
        @Suppress("DEPRECATION")
        assertEquals(RedirectFlags.DEFAULT_REDIRECT_FLAGS, RedirectFlags.flagsToAdd(Intent.ACTION_INSTALL_PACKAGE))
        assertEquals(RedirectFlags.DEFAULT_REDIRECT_FLAGS, RedirectFlags.flagsToAdd(null))
    }

    @Test
    fun defaultFlags_matchTheValueObservedOnDevice() {
        // NEW_TASK | CLEAR_TOP | GRANT_READ_URI_PERMISSION == 0x14000001
        assertEquals(0x14000001, RedirectFlags.DEFAULT_REDIRECT_FLAGS)
    }

    @Test
    fun isSessionConfirmation_onlyMatchesSupportedConfirmActions() {
        assertTrue(RedirectFlags.isSessionConfirmation(RedirectFlags.ACTION_CONFIRM_INSTALL))
        assertTrue(RedirectFlags.isSessionConfirmation(RedirectFlags.ACTION_CONFIRM_PERMISSIONS))
        assertFalse(RedirectFlags.isSessionConfirmation("android.content.pm.action.CONFIRM_PRE_APPROVAL"))
        assertFalse(RedirectFlags.isSessionConfirmation(Intent.ACTION_VIEW))
        assertFalse(RedirectFlags.isSessionConfirmation(null))
        assertFalse(RedirectFlags.isSessionConfirmation(""))
    }
}
