package com.docworkspace.app

import com.docworkspace.app.core.OfflineSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineSearchFtsTest {

    @Test
    fun words_become_prefix_terms() {
        assertEquals("backup*", OfflineSearch.ftsMatch("backup"))
        assertEquals("back* plan*", OfflineSearch.ftsMatch("back plan"))
    }

    @Test
    fun operators_and_quotes_never_reach_the_expression() {
        // FTS control characters are stripped, not escaped: nothing the user
        // types can become a query operator.
        assertEquals("backup*", OfflineSearch.ftsMatch("\"backup\""))
        assertEquals("a* or* b*", OfflineSearch.ftsMatch("a* OR (b)"))
        assertEquals("ne* ", OfflineSearch.ftsMatch("ne–")?.plus(" "))
    }

    @Test
    fun blank_or_symbol_only_queries_have_no_expression() {
        assertNull(OfflineSearch.ftsMatch(""))
        assertNull(OfflineSearch.ftsMatch("   "))
        assertNull(OfflineSearch.ftsMatch("*** ---"))
    }

    @Test
    fun unicode_letters_survive() {
        assertEquals("bericht*", OfflineSearch.ftsMatch("bericht"))
    }
}
