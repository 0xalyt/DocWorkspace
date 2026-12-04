package com.docworkspace.app

import com.docworkspace.app.core.ConflictNaming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ConflictNamingTest {

    private val stamp = 1_700_000_000_000L

    @Test
    fun copyKeepsExtensionAndUsesTimestamp() {
        val name = ConflictNaming.copyName("notes.md", stamp)
        val expectedStamp = ConflictNaming.timestamp(stamp)
        assertEquals("notes (local copy $expectedStamp).md", name)
        assertTrue(name.endsWith(".md"))
    }

    @Test
    fun fileWithoutExtensionStillGetsName() {
        val name = ConflictNaming.copyName("README", stamp)
        assertTrue(name.startsWith("README (local copy "))
        assertTrue(!name.contains(")."))
    }

    @Test
    fun uniqueNameSkipsTakenNames() {
        val first = ConflictNaming.copyName("plan.txt", stamp, 0)
        val second = ConflictNaming.uniqueCopyName("plan.txt", stamp, setOf(first))
        assertNotEquals(first, second)
        assertTrue(second.endsWith(".txt"))
        assertEquals(ConflictNaming.copyName("plan.txt", stamp, 1), second)
    }

    @Test
    fun repeatedResolutionStaysUnique() {
        val taken = mutableSetOf<String>()
        repeat(5) { taken += ConflictNaming.uniqueCopyName("a.txt", stamp, taken) }
        assertEquals(5, taken.size)
    }

    @Test
    fun timestampIsLocaleIndependent() {
        val rendered = ConflictNaming.timestamp(stamp)
        assertEquals(rendered, ConflictNaming.timestamp(stamp))
        assertTrue(rendered.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{4}")))
        // Same format regardless of the JVM default locale.
        Locale.setDefault(Locale.GERMANY)
        assertEquals(rendered, ConflictNaming.timestamp(stamp))
    }
}
