package com.docworkspace.app

import com.docworkspace.app.ui.DocIconKind
import com.docworkspace.app.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {

    @Test
    fun theWorkspaceIsTheFirstVisibleDestination() {
        // A-98: the workspace is the home. There is no dashboard tab; the app
        // opens into the files and attention is event-driven.
        val visible = Tab.values().filter { it.visible }
        assertEquals(Tab.BROWSE, visible.first())
        assertEquals(
            listOf(Tab.BROWSE, Tab.OFFLINE, Tab.CONFLICTS, Tab.SETTINGS),
            visible,
        )
    }

    @Test
    fun storageIsReachedFromSettingsNotTheTabBar() {
        assertTrue(Tab.STORAGE in Tab.values())
        assertEquals(false, Tab.STORAGE.visible)
    }

    @Test
    fun reviewIsAPeerBecauseAndroidHasNoSeparateActivityScreen() {
        assertTrue(Tab.CONFLICTS.visible)
    }

    @Test
    fun everyVisibleDestinationHasAReadableLabel() {
        Tab.values().filter { it.visible }.forEach { tab ->
            assertTrue(tab.label.isNotBlank())
            assertTrue(tab.label.length <= 8)
        }
    }

    @Test
    fun reviewNavigationIsCalmUntilThereIsWork() {
        assertEquals(DocIconKind.Review, Tab.CONFLICTS.navigationIcon(0))
        assertEquals(DocIconKind.Alert, Tab.CONFLICTS.navigationIcon(1))
        assertEquals(DocIconKind.Alert, Tab.CONFLICTS.navigationIcon(9))
    }

    @Test
    fun otherNavigationIconsDoNotChangeWithBadgeCount() {
        assertEquals(DocIconKind.Cloud, Tab.OFFLINE.navigationIcon(0))
        assertEquals(DocIconKind.Cloud, Tab.OFFLINE.navigationIcon(4))
    }

}
