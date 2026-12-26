package com.example

import com.example.ui.welcome.WelcomeWizardPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeWizardPolicyTest {

    @Test
    fun shouldShowFirstRunWizard_hidesWhilePreferencesAreLoading() {
        assertFalse(
            WelcomeWizardPolicy.shouldShowFirstRunWizard(
                welcomeSeen = null,
                launchedWithExternalPhoto = false
            )
        )
        assertFalse(
            WelcomeWizardPolicy.shouldShowFirstRunWizard(
                welcomeSeen = null,
                launchedWithExternalPhoto = true
            )
        )
    }

    @Test
    fun shouldShowFirstRunWizard_showsOnFirstNormalLaunchOnly() {
        assertTrue(
            WelcomeWizardPolicy.shouldShowFirstRunWizard(
                welcomeSeen = false,
                launchedWithExternalPhoto = false,
                dismissedThisSession = false
            )
        )
    }

    @Test
    fun shouldShowFirstRunWizard_hidesAfterWelcomeSeen() {
        assertFalse(
            WelcomeWizardPolicy.shouldShowFirstRunWizard(
                welcomeSeen = true,
                launchedWithExternalPhoto = false
            )
        )
    }

    @Test
    fun shouldShowFirstRunWizard_skipsWhenOpenedWithExternalPhoto() {
        assertFalse(
            WelcomeWizardPolicy.shouldShowFirstRunWizard(
                welcomeSeen = false,
                launchedWithExternalPhoto = true
            )
        )
    }

    @Test
    fun shouldShowFirstRunWizard_hidesWhenDismissedThisSession() {
        assertFalse(
            WelcomeWizardPolicy.shouldShowFirstRunWizard(
                welcomeSeen = false,
                launchedWithExternalPhoto = false,
                dismissedThisSession = true
            )
        )
    }

    @Test
    fun pageNavigationHelpers_moveBackAndClampAtLastPage() {
        assertNull(WelcomeWizardPolicy.previousPageOrNull(0))
        assertEquals(0, WelcomeWizardPolicy.previousPageOrNull(1))
        assertEquals(1, WelcomeWizardPolicy.previousPageOrNull(2))

        assertEquals(1, WelcomeWizardPolicy.nextPageIndex(0))
        assertEquals(2, WelcomeWizardPolicy.nextPageIndex(1))
        assertEquals(2, WelcomeWizardPolicy.nextPageIndex(2))

        assertFalse(WelcomeWizardPolicy.isLastPage(0))
        assertFalse(WelcomeWizardPolicy.isLastPage(1))
        assertTrue(WelcomeWizardPolicy.isLastPage(2))
    }
}
