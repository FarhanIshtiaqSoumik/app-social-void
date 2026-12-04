package com.socialvoid.app

import com.socialvoid.app.core.data.Loaded
import com.socialvoid.app.core.network.Page
import com.socialvoid.app.core.ui.PagedList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PagedListTest {
    @Test fun `loads first page then more and de-duplicates`() = runTest {
        val list = PagedList<String>(
            backgroundScope, { it },
            first = { Loaded(Page(listOf("a", "b"), "c1"), fromCache = false) },
            next = { Page(listOf("b", "c"), null) },
        )
        list.load(); advanceUntilIdle()
        assertEquals(listOf("a", "b"), list.state.value.items)
        list.loadMore(); advanceUntilIdle()
        assertEquals(listOf("a", "b", "c"), list.state.value.items)
        assertTrue(list.state.value.endReached)
    }

    @Test fun `first page failure shows error, cache fallback marks stale`() = runTest {
        var fail = true
        val list = PagedList<String>(
            backgroundScope, { it },
            first = { if (fail) throw IOException("offline") else Loaded(Page(listOf("x"), null), fromCache = true) },
            next = { Page(emptyList(), null) },
        )
        list.load(); advanceUntilIdle()
        assertNotNull(list.state.value.error)
        fail = false
        list.load(); advanceUntilIdle()
        assertTrue(list.state.value.stale)
        assertEquals(listOf("x"), list.state.value.items)
    }

    @Test fun `optimistic update and rollback via replace`() = runTest {
        val list = PagedList<String>(backgroundScope, { it.substringBefore(':') }, first = { Loaded(Page(listOf("1:a"), null), false) }, next = { Page(emptyList(), null) })
        list.load(); advanceUntilIdle()
        list.replace("1:b")
        assertEquals(listOf("1:b"), list.state.value.items)
        list.replace("1:a")
        assertEquals(listOf("1:a"), list.state.value.items)
        list.remove("1")
        assertFalse(list.state.value.items.isNotEmpty())
    }
}
