package com.docworkspace.app.core

import com.docworkspace.app.net.RootDto
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRootResolverTest {
    private fun root(name: String) = RootDto(rootId = "id-$name", name = name)

    @Test
    fun live_empty_list_is_a_real_empty_workspace_not_unknown() {
        val resolved = HomeRootResolver.resolve(live = emptyList(), cached = listOf(root("old")))
        assertEquals(HomeRootsState.LIVE, resolved.state)
        assertEquals(emptyList<RootDto>(), resolved.roots)
    }

    @Test
    fun failed_read_uses_last_known_shares_without_calling_them_live() {
        val cached = listOf(root("documents"))
        val resolved = HomeRootResolver.resolve(live = null, cached = cached)
        assertEquals(HomeRootsState.CACHED, resolved.state)
        assertEquals(cached, resolved.roots)
    }

    @Test
    fun failed_read_without_a_snapshot_is_unknown_not_empty_workspace() {
        val resolved = HomeRootResolver.resolve(live = null, cached = emptyList())
        assertEquals(HomeRootsState.UNAVAILABLE, resolved.state)
        assertEquals(emptyList<RootDto>(), resolved.roots)
    }
}
