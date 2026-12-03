package com.detgrey.abookshelf.ui.feature.bookshelf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.detgrey.abookshelf.R
import com.detgrey.abookshelf.data.model.Book
import com.detgrey.abookshelf.data.model.BookStatus
import com.detgrey.abookshelf.ui.components.AppProgressIndicator
import com.detgrey.abookshelf.ui.components.BookCard
import com.detgrey.abookshelf.ui.components.MainScreenContainer
import com.detgrey.abookshelf.ui.components.PageHeader
import com.detgrey.abookshelf.ui.feature.bookshelf.components.BookshelfFilterSheet
import com.detgrey.abookshelf.ui.feature.bookshelf.components.PaginationRow
import com.detgrey.abookshelf.ui.feature.bookshelf.components.SearchAndFiltersBar
import com.detgrey.abookshelf.ui.feature.bookshelf.components.WaitingUpdateSection
import com.detgrey.abookshelf.ui.theme.ABookshelfTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookshelfScreen(
    uiState: BookshelfUiState,
    onEvent: (BookshelfUiEvent) -> Unit,
) {
    val eyebrow        = stringResource(R.string.bookshelf_eyebrow)
    val heading        = stringResource(R.string.bookshelf_heading)
    val subtitle       = stringResource(R.string.bookshelf_subtitle)
    val emptyLabel     = stringResource(R.string.bookshelf_empty)
    val checkUpdates   = stringResource(R.string.action_check_updates)

    // Shelf name lookup for book cards
    val shelfNameById = uiState.shelves.associate { it.id to it.name }
    val shelfIdsByBookId: Map<String, List<String>> = uiState.shelves
        .flatMap { shelf -> shelf.bookIds.map { bookId -> bookId to shelf.id } }
        .groupBy({ it.first }, { it.second })

    val listState = rememberLazyListState()
    var lastPage by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(uiState.currentPage) {
        if (lastPage != null && lastPage != uiState.currentPage) {
            listState.scrollToItem(0)
        }
        lastPage = uiState.currentPage
    }

    MainScreenContainer { contentPadding ->
        LazyColumn(
            state               = listState,
            contentPadding      = contentPadding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier            = Modifier.fillMaxSize(),
        ) {
            // ── Page header
            item {
                PageHeader(
                    eyebrow = eyebrow,
                    heading = heading,
                    subtitle = subtitle,
                )
            }

            // ── Search + Filters bar
            item {
                SearchAndFiltersBar(
                    query = uiState.filters.searchQuery,
                    onQueryChange = { onEvent(BookshelfUiEvent.SearchQueryChanged(it)) },
                    activeFilters = uiState.filters.activeFilterCount,
                    onShowFilterSheetClicked = { onEvent(BookshelfUiEvent.ShowFilterSheetClicked) }
                )
            }

            // ── Waiting shelf update section
            if (uiState.filters.statusFilter == BookStatus.WAITING) {
                item {
                    WaitingUpdateSection(
                        isChecking     = uiState.isCheckingUpdates,
                        progress       = uiState.waitingProgress,
                        summary        = uiState.waitingUpdateSummary,
                        error          = uiState.waitingUpdateError,
                        isExpanded     = uiState.isWaitingSummaryExpanded,
                        onToggleExpand = { onEvent(BookshelfUiEvent.ToggleWaitingSummaryExpandedClicked) },
                        onClear        = { onEvent(BookshelfUiEvent.ClearWaitingUpdateResultsClicked) },
                        checkLabel     = checkUpdates,
                        onCheck        = { onEvent(BookshelfUiEvent.CheckWaitingUpdatesClicked) },
                    )
                }
            }

            // ── Loading
            if (uiState.isLoading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        AppProgressIndicator(modifier = Modifier.size(32.dp), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // ── Books found count header
            if (!uiState.isLoading && uiState.displayedBooks.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.bookshelf_books_found, uiState.totalFilteredBooks),
                        style = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                    )
                }
            }

            // ── Books list
            if (!uiState.isLoading && uiState.displayedBooks.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(emptyLabel, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            } else {
                items(uiState.displayedBooks, key = { it.id }) { book ->
                    val bookShelfIds  = shelfIdsByBookId[book.id].orEmpty()
                    val bookShelfNames = bookShelfIds.mapNotNull { shelfNameById[it] }
                    BookCard(
                        book             = book,
                        shelfNames       = bookShelfNames,
                        onCardClick      = { onEvent(BookshelfUiEvent.BookClicked(book.id)) },
                        onSourceClick    = { onEvent(BookshelfUiEvent.SourceClicked(it)) },
                        onToggleShelfClick = { shelfId, currentlyInShelf ->
                            onEvent(BookshelfUiEvent.ToggleBookShelfClicked(book.id, shelfId, currentlyInShelf))
                        },
                        allShelves       = uiState.shelves,
                    )
                }
            }

            // ── Pagination
            if (uiState.totalPages > 1) {
                item {
                    PaginationRow(
                        currentPage   = uiState.currentPage,
                        totalPages    = uiState.totalPages,
                        onPrevious    = { onEvent(BookshelfUiEvent.PreviousPageClicked) },
                        onNext        = { onEvent(BookshelfUiEvent.NextPageClicked) },
                        onPageSelect  = { onEvent(BookshelfUiEvent.PageSelected(it)) },
                    )
                }
            }
        }
    }

    // ── Filter bottom sheet
    if (uiState.isFilterSheetVisible) {
        BookshelfFilterSheet(
            uiState            = uiState,
            onDismiss          = { onEvent(BookshelfUiEvent.HideFilterSheetClicked) },
            onSortFieldChange  = { onEvent(BookshelfUiEvent.SortFieldChanged(it)) },
            onToggleSortDir    = { onEvent(BookshelfUiEvent.ToggleSortDirectionClicked) },
            onLanguageChange   = { onEvent(BookshelfUiEvent.LanguageChanged(it)) },
            onToggleGenre      = { onEvent(BookshelfUiEvent.ToggleGenreClicked(it)) },
            onToggleGenreMatch = { onEvent(BookshelfUiEvent.ToggleGenreMatchAllClicked) },
            onClearGenres      = { onEvent(BookshelfUiEvent.ClearGenresClicked) },
            onChapterPreset    = { onEvent(BookshelfUiEvent.ChapterPresetClicked(it)) },
            onToggleChapterRange = { onEvent(BookshelfUiEvent.ToggleChapterRangeClicked) },
            onClearChapters    = { onEvent(BookshelfUiEvent.ClearChaptersClicked) },
            onStatusChange     = { onEvent(BookshelfUiEvent.StatusFilterChanged(it)) },
            onShelfChange      = { onEvent(BookshelfUiEvent.ShelfFilterChanged(it)) },
            onCreateShelf      = { onEvent(BookshelfUiEvent.CreateShelfClicked(it)) },
            onDeleteShelf      = { onEvent(BookshelfUiEvent.DeleteShelfClicked(it)) },
            onToggleSource     = { onEvent(BookshelfUiEvent.ToggleSourceClicked(it)) },
            onClearSources     = { onEvent(BookshelfUiEvent.ClearSourcesClicked) },
            onClearAllFilters  = { onEvent(BookshelfUiEvent.ClearAllFiltersClicked) },
        )
    }
}

@Preview
@Composable
private fun BookshelfScreenPreview() {
    val mockBook = Book(
        id = "1",
        userId = "user_1",
        title = "Mock Bookshelf Book",
        description = "Description",
        score = 9,
        status = BookStatus.READING,
        genres = listOf("Action"),
        language = "English",
        chapterCount = 100,
        latestChapter = "99",
        lastUploadedAt = null,
        lastFetchedAt = null,
        notes = null,
        timesRead = 1,
        lastRead = "50",
        originalLanguage = null,
        coverUrl = null,
        sources = emptyList(),
        createdAt = "",
        updatedAt = ""
    )
    ABookshelfTheme(dynamicColor = false) {
        BookshelfScreen(
            uiState = BookshelfUiState(
                displayedBooks = listOf(mockBook),
                totalPages = 1,
                currentPage = 1
            ),
            onEvent = {}
        )
    }
}
