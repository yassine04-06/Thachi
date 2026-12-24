package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tachiyomi.domain.manga.model.Manga
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Loads the chapter counts shown on the browse covers without slowing down the rest of the app:
 * only what is on screen is requested (unless the min-chapters filter is on), requests for
 * covers scrolled past are cancelled, library manga are counted from the local database and
 * remote results are remembered for a while.
 *
 * All functions must be called from the main thread.
 *
 * [counts]: missing = not loaded, null = loading, [FAILED] = failed, otherwise the count.
 */
class ChapterCountLoader(
    private val scope: CoroutineScope,
    private val localCount: suspend (Manga) -> Int,
    private val remoteCount: suspend (Manga) -> Int,
    private val cache: Cache = sharedCache,
) {
    val counts = mutableStateMapOf<Long, Int?>()

    /** Show only manga with at least this many chapters. Null means no filter. */
    var minChapterCount by mutableStateOf<Int?>(null)
        private set

    private val jobs = mutableMapOf<Long, Job>()
    private val semaphore = Semaphore(MAX_PARALLEL_REQUESTS)

    fun setMinimum(minimum: Int?) {
        minChapterCount = minimum
        if (minimum == null) {
            jobs.keys.toList().forEach(::stop)
        }
    }

    fun request(manga: Manga) {
        val id = manga.id
        if (jobs[id]?.isActive == true || counts[id] != null) return

        cache.get(id)?.let {
            counts[id] = it
            return
        }

        jobs[id] = scope.launch {
            // Skip covers that only flash by during a fast scroll
            delay(SCROLL_SETTLE_DELAY)

            if (manga.favorite) {
                val local = localCount(manga)
                if (local > 0) {
                    counts[id] = local
                    return@launch
                }
            }

            semaphore.withPermit {
                counts[id] = null
                counts[id] = try {
                    remoteCount(manga).also { cache.put(id, it) }
                } catch (_: Throwable) {
                    // Cancelled by us: stop. Anything else, timeouts included, is a failure
                    ensureActive()
                    FAILED
                }
            }
        }
    }

    /** The cover left the screen. The filter needs every count, so nothing stops while it's on. */
    fun release(manga: Manga) {
        if (minChapterCount == null) stop(manga.id)
    }

    fun retry(manga: Manga) {
        stop(manga.id)
        counts.remove(manga.id)
        request(manga)
    }

    fun matches(mangaId: Long): Boolean {
        val minimum = minChapterCount ?: return true
        return (counts[mangaId] ?: return false) >= minimum
    }

    private fun stop(id: Long) {
        jobs.remove(id)?.cancel()
        if (counts[id] == null) counts.remove(id)
    }

    class Cache(
        private val timeToLive: Duration = 6.hours,
        private val timeSource: TimeSource = TimeSource.Monotonic,
    ) {
        private val entries = ConcurrentHashMap<Long, Pair<Int, TimeMark>>()

        fun get(id: Long): Int? {
            val (count, savedAt) = entries[id] ?: return null
            return count.takeIf { savedAt.elapsedNow() < timeToLive }
        }

        fun put(id: Long, count: Int) {
            entries[id] = count to timeSource.markNow()
        }
    }

    companion object {
        const val FAILED = -1
        private const val MAX_PARALLEL_REQUESTS = 2
        private val SCROLL_SETTLE_DELAY = 300.milliseconds
        private val sharedCache = Cache()
    }
}
