package com.example.ui.welcome

/**
 * Pure, Android-UI-free decision logic controlling when the first-run Welcome wizard is shown
 * and how page navigation responds to Next/Back actions.
 */
object WelcomeWizardPolicy {
    const val PAGE_COUNT = 3
    const val LAST_PAGE_INDEX = PAGE_COUNT - 1

    /**
     * Determines whether the first-run Welcome wizard should appear on screen.
     *
     * - While preferences are still loading ([welcomeSeen] is `null`), returns `false` so
     *   returning users never see a brief flash of the wizard.
     * - When the app was opened from another app with a photo (`VIEW`/`SEND`), returns `false`
     *   without marking the wizard as seen, so it appears on the next normal launch.
     */
    fun shouldShowFirstRunWizard(
        welcomeSeen: Boolean?,
        launchedWithExternalPhoto: Boolean,
        dismissedThisSession: Boolean = false
    ): Boolean {
        if (welcomeSeen == null) return false
        if (welcomeSeen) return false
        if (launchedWithExternalPhoto) return false
        if (dismissedThisSession) return false
        return true
    }

    fun previousPageOrNull(currentPage: Int): Int? =
        if (currentPage > 0) currentPage - 1 else null

    fun nextPageIndex(currentPage: Int): Int =
        (currentPage + 1).coerceAtMost(LAST_PAGE_INDEX)

    fun isLastPage(currentPage: Int): Boolean =
        currentPage >= LAST_PAGE_INDEX
}
