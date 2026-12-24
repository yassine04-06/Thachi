package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class HttpPageLoaderTest {

    private val chapter = ReaderChapter(mockk<Chapter>(relaxed = true))
    private val pages = List(20) { index ->
        ReaderPage(index, imageUrl = "https://example.org/$index.jpg").also { it.chapter = chapter }
    }
    private val downloaded = ConcurrentLinkedQueue<Int>()
    private var loader: HttpPageLoader? = null

    private fun loader(download: suspend (Page) -> Unit): HttpPageLoader {
        chapter.state = ReaderChapter.State.Loaded(pages)
        val cache = mockk<ChapterCache>(relaxed = true) {
            every { isImageInCache(any()) } returns false
        }
        val source = mockk<HttpSource> {
            coEvery { getImage(any(), any()) } coAnswers {
                val page = firstArg<Page>()
                download(page)
                downloaded += page.index
                mockk(relaxed = true)
            }
        }
        return HttpPageLoader(chapter, source, cache).also { loader = it }
    }

    @AfterEach
    fun close() {
        // Without a page list, recycling has nothing to save
        chapter.state = ReaderChapter.State.Wait
        loader?.recycle()
    }

    @Test
    fun `opening a page gets the next ten ready, several at a time`() = runBlocking {
        val loader = loader { delay(IMAGE_TIME) }

        val time = measureTime {
            val reading = launch(Dispatchers.Default) { loader.loadPage(pages[0]) }
            withTimeout(10.seconds) { pages.take(11).forEach { it.awaitReady() } }
            reading.cancel()
        }

        println("11 pages ready in $time, one at a time would take ${IMAGE_TIME * 11}")
        assertTrue(time < IMAGE_TIME * 11 * 0.6)
    }

    @Test
    fun `a page is never downloaded twice`() = runBlocking {
        val loader = loader { delay(20.milliseconds) }

        val reading = List(5) { launch(Dispatchers.Default) { loader.loadPage(pages[it]) } }
        withTimeout(10.seconds) { pages.take(15).forEach { it.awaitReady() } }
        reading.forEach { it.cancel() }

        assertEquals(downloaded.toSet().size, downloaded.size)
    }

    @Test
    fun `timeouts don't stop later pages from loading`() = runBlocking {
        val loader = loader { if (it.index < 6) withTimeout(20.milliseconds) { awaitCancellation() } }

        val reading = launch(Dispatchers.Default) { loader.loadPage(pages[0]) }
        withTimeout(10.seconds) { pages.subList(6, 11).forEach { it.awaitReady() } }
        reading.cancel()

        assertTrue(pages[0].status is Page.State.Error)
    }

    @Test
    fun `the next chapter starts with its first pages`() = runBlocking {
        val loader = loader { }

        loader.preloadFirstPages(chapter)
        withTimeout(10.seconds) { pages.take(3).forEach { it.awaitReady() } }

        assertEquals(setOf(0, 1, 2), downloaded.toSet())
    }

    private suspend fun ReaderPage.awaitReady() = statusFlow.first { it == Page.State.Ready }

    private companion object {
        val IMAGE_TIME = 150.milliseconds
    }
}
