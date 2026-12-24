package eu.kanade.presentation.browse.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.browse.source.browse.ChapterCountLoader
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.components.Badge

@Composable
internal fun InLibraryBadge(enabled: Boolean) {
    if (enabled) {
        Badge(
            imageVector = Icons.Outlined.CollectionsBookmark,
        )
    }
}

/**
 * Chapter count of a manga, loaded while the cover is on screen. A dash means the request
 * failed: tap it to retry. Tapping never opens the manga.
 */
@Composable
internal fun ChapterCountBadge(
    manga: Manga,
    chapterCounter: ChapterCountLoader?,
) {
    if (chapterCounter == null) return

    val filterActive = chapterCounter.minChapterCount != null
    DisposableEffect(manga.id, manga.favorite, filterActive) {
        chapterCounter.request(manga)
        onDispose { chapterCounter.release(manga) }
    }

    // Only recompose when this manga's entry changes, not on every other result
    val entry by remember(manga.id, chapterCounter) {
        derivedStateOf { chapterCounter.counts.containsKey(manga.id) to chapterCounter.counts[manga.id] }
    }
    val (isRequested, count) = entry

    when {
        !isRequested -> Unit
        count == null -> {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        count == ChapterCountLoader.FAILED -> {
            Badge(
                text = "—",
                modifier = Modifier.clickable { chapterCounter.retry(manga) },
            )
        }
        else -> {
            Badge(text = "$count cap.")
        }
    }
}
