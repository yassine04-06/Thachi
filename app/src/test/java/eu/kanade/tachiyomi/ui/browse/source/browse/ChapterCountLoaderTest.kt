package eu.kanade.tachiyomi.ui.browse.source.browse

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Duration.Companion.seconds

class ChapterCountLoaderTest {

    private val manga = Manga.create().copy(id = 1)

    private var remoteCalls = 0

    private fun TestScope.loader(
        local: Int = 0,
        cache: ChapterCountLoader.Cache = ChapterCountLoader.Cache(),
        remote: suspend () -> Int = { 42 },
    ) = ChapterCountLoader(
        scope = this,
        localCount = { local },
        remoteCount = {
            remoteCalls++
            remote()
        },
        cache = cache,
    )

    @Test
    fun `covers scrolled past quickly are never requested`() = runTest {
        val loader = loader()

        loader.request(manga)
        loader.release(manga)
        advanceUntilIdle()

        assertEquals(0, remoteCalls)
        assertFalse(loader.counts.containsKey(manga.id))
    }

    @Test
    fun `leaving the screen cancels a running request`() = runTest {
        val loader = loader(remote = { awaitCancellation() })

        loader.request(manga)
        advanceUntilIdle()
        loader.release(manga)
        advanceUntilIdle()

        assertEquals(1, remoteCalls)
        assertFalse(loader.counts.containsKey(manga.id))
    }

    @Test
    fun `library manga are counted locally`() = runTest {
        val loader = loader(local = 7)

        loader.request(manga.copy(favorite = true))
        advanceUntilIdle()

        assertEquals(7, loader.counts[manga.id])
        assertEquals(0, remoteCalls)
    }

    @Test
    fun `results are reused by the next screen`() = runTest {
        val cache = ChapterCountLoader.Cache()
        loader(cache = cache).request(manga)
        advanceUntilIdle()

        val next = loader(cache = cache)
        next.request(manga)

        assertEquals(42, next.counts[manga.id])
        assertEquals(1, remoteCalls)
    }

    @Test
    fun `failures are retried only on demand`() = runTest {
        val loader = loader(remote = { if (remoteCalls == 1) error("offline") else 3 })

        loader.request(manga)
        advanceUntilIdle()
        loader.request(manga)
        advanceUntilIdle()
        assertEquals(ChapterCountLoader.FAILED, loader.counts[manga.id])

        loader.retry(manga)
        advanceUntilIdle()
        assertEquals(3, loader.counts[manga.id])
    }

    @Test
    fun `a timeout counts as a failure`() = runTest {
        val loader = loader(remote = { withTimeout(1.seconds) { awaitCancellation() } })

        loader.request(manga)
        advanceUntilIdle()

        assertEquals(ChapterCountLoader.FAILED, loader.counts[manga.id])
    }

    @Test
    fun `filter matches only known counts above the minimum`() = runTest {
        val loader = loader()
        loader.setMinimum(40)
        assertFalse(loader.matches(manga.id))

        loader.request(manga)
        advanceUntilIdle()

        assertTrue(loader.matches(manga.id))
        loader.setMinimum(50)
        assertFalse(loader.matches(manga.id))
    }
}
