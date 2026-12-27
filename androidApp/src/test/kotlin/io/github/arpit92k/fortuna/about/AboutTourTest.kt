package io.github.arpit92k.fortuna.about

import io.github.arpit92k.fortuna.R
import io.github.arpit92k.fortuna.navigation.Destination
import io.github.arpit92k.fortuna.navigation.Navigator
import io.github.arpit92k.fortuna.platform.DisplayPreferences
import io.github.arpit92k.fortuna.ui.FortunaIcon
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Step 37 (UF-20): About Fortuna 6-card tour order and empty-dashboard shortcut navigation. */
class AboutTourTest {
    @Test
    fun aboutTourHasSixCardsWithAiAssistantAtCardThree() {
        assertEquals(6, aboutPages.size)
        assertEquals(
            listOf(
                FortunaIcon.NoCloud to R.string.about_private_title,
                FortunaIcon.Investments to R.string.about_accounts_title,
                FortunaIcon.Assistant to R.string.about_agent_title,
                FortunaIcon.Update to R.string.about_update_title,
                FortunaIcon.Expand to R.string.about_insights_title,
                FortunaIcon.Backup to R.string.about_backup_title,
            ),
            aboutPages.map { it.icon to it.title },
        )
        assertEquals(R.string.about_agent_body, aboutPages[2].body)
        assertEquals(R.string.about_insights_body, aboutPages[4].body)
    }

    @Test
    fun aboutTourMarksSeenAfterFirstRun() {
        val prefs = object : DisplayPreferences {
            override var amountsHidden: Boolean = false
            override var aboutSeen: Boolean = false
        }
        val vm = AboutViewModel(prefs)
        assertFalse(vm.seen)
        vm.markSeen()
        assertTrue(vm.seen)
        assertTrue(prefs.aboutSeen)
    }

    @Test
    fun emptyDashboardShortcutsNavigateToAgentHandoffAndImport() {
        val navigator = Navigator()
        assertEquals(Destination.Dashboard, navigator.current)

        navigator.open(Destination.AgentHandoff)
        assertEquals(Destination.AgentHandoff, navigator.current)
        assertTrue(navigator.back())
        assertEquals(Destination.Dashboard, navigator.current)

        navigator.open(Destination.Import)
        assertEquals(Destination.Import, navigator.current)
        assertTrue(navigator.back())
        assertEquals(Destination.Dashboard, navigator.current)
    }
}
