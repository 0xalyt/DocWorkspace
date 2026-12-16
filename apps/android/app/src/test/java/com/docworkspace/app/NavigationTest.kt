package com.docworkspace.app

import com.docworkspace.app.ui.DocIconKind
import com.docworkspace.app.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {

    @Test
    fun homeIsTheFirstVisibleDestination() {
        val visible = Tab.values().filter { it.visible }
        assertEquals(Tab.HOME, visible.first())
        assertEquals(
            listOf(Tab.HOME, Tab.BROWSE, Tab.OFFLINE, Tab.CONFLICTS, Tab.SETTINGS),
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
