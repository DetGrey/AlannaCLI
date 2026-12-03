package com.detgrey.abookshelf.ui.feature.bookdetail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.detgrey.abookshelf.R
import com.detgrey.abookshelf.data.model.Book
import com.detgrey.abookshelf.data.model.BookStatus
import com.detgrey.abookshelf.ui.components.AppProgressIndicator
import com.detgrey.abookshelf.ui.components.CoverImage
import com.detgrey.abookshelf.ui.components.EyebrowText
import com.detgrey.abookshelf.ui.components.FetchOverrideDialog
import com.detgrey.abookshelf.ui.components.ScoreBadge
import com.detgrey.abookshelf.ui.components.StatusBadge
import com.detgrey.abookshelf.ui.components.bookform.BookDetailsForm
import com.detgrey.abookshelf.ui.components.getScoreText
import com.detgrey.abookshelf.ui.theme.ABookshelfTheme
import com.detgrey.abookshelf.util.DateFormatter
import com.detgrey.abookshelf.util.SourceUtils.getSourceLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    uiState: BookDetailUiState,
    onEvent: (BookDetailUiEvent) -> Unit,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = uiState.isEditing) {
        onEvent(BookDetailUiEvent.BackClicked)
    }

    val book = uiState.book
    val backText = stringResource(R.string.action_back_to_library)
    val deleteConfirmTitle = stringResource(R.string.book_detail_delete_confirm_title)
    val deleteConfirmMsg = stringResource(R.string.book_detail_delete_confirm_message)
    val deleteLabel = stringResource(R.string.action_delete)
    val cancelLabel = stringResource(R.string.action_cancel)

    val editHeading = stringResource(R.string.book_detail_edit_heading)
    val saveChanges = stringResource(R.string.book_detail_save_changes)
    val fetchLatest = stringResource(R.string.book_detail_fetch_latest)
    val notesEyebrow = stringResource(R.string.book_detail_notes_eyebrow)
    val sourcesEyebrow = stringResource(R.string.book_detail_sources_eyebrow)
    val shelvesEyebrow = stringResource(R.string.book_detail_shelves_eyebrow)
    val relatedEyebrow = stringResource(R.string.book_detail_related_eyebrow)

    if (uiState.showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { onEvent(BookDetailUiEvent.HideDeleteConfirmationClicked) },
            title = { Text(deleteConfirmTitle) },
            text = { Text(deleteConfirmMsg) },
            confirmButton = {
                Button(onClick = { onEvent(BookDetailUiEvent.DeleteBookClicked) }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Text(deleteLabel)
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { onEvent(BookDetailUiEvent.HideDeleteConfirmationClicked) }) {
                    Text(cancelLabel)
                }
            }
        )
    }

    // Metadata override field-selection dialog
    uiState.pendingMetadata?.let { payload ->
        FetchOverrideDialog(
            payload = payload,
            currentForm = uiState.editForm,
            onConfirm = { selected -> onEvent(BookDetailUiEvent.ConfirmMetadataOverride(selected)) },
            onDismiss = { onEvent(BookDetailUiEvent.DismissMetadataOverride) },
        )
    }

    if (uiState.showSourcePicker) {
        AlertDialog(
            onDismissRequest = { onEvent(BookDetailUiEvent.DismissSourcePickerClicked) },
            title = { Text(stringResource(R.string.book_detail_fetch_source_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.book_detail_fetch_source_message), style = MaterialTheme.typography.bodySmall)
                    uiState.sourceOptions.forEach { source ->
                        val displayLabel = getSourceLabel(source.siteName, source.url)
                        OutlinedButton(
                            onClick = { onEvent(BookDetailUiEvent.FetchLatestSourceClicked(source.url)) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
                                Text(displayLabel, style = MaterialTheme.typography.labelLarge)
                                Text(source.url, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                OutlinedButton(onClick = { onEvent(BookDetailUiEvent.DismissSourcePickerClicked) }) {
                    Text(cancelLabel)
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(book?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { onEvent(BookDetailUiEvent.BackClicked) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backText)
                    }
                },
                actions = {
                    if (book != null) {
                        if (uiState.isEditing) {
                            TextButton(
                                onClick = { onEvent(BookDetailUiEvent.SaveChangesClicked) },
                                enabled = !uiState.isSaving
                            ) {
                                Text(
                                    stringResource(R.string.action_save),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        } else {
                            IconButton(onClick = { onEvent(BookDetailUiEvent.StartEditing) }) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = stringResource(R.string.action_edit)
                                )
                            }
                            IconButton(onClick = { onEvent(BookDetailUiEvent.ShowDeleteConfirmationClicked) }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.action_delete),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (uiState.isLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AppProgressIndicator(modifier = Modifier.size(32.dp), color = MaterialTheme.colorScheme.primary)
            }
            return@Scaffold
        }

        if (book == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.state_error_generic))
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (uiState.isEditing) {
                // Render Edit form
                Text(editHeading, style = MaterialTheme.typography.headlineLarge)

                val relatedBookPairs = uiState.editFormRelatedBooks.map { book ->
                    val relType = uiState.editForm.relatedBookDrafts.firstOrNull { it.bookId == book.id }?.relationshipType ?: "Related"
                    Pair(book, relType)
                }

                BookDetailsForm(
                    form = uiState.editForm,
                    // Wrap the generic event in the Detail-specific event
                    onFormEvent = { onEvent(BookDetailUiEvent.FormEvent(it)) },

                    existingGenres = uiState.existingGenres,
                    shelves = uiState.shelves,
                    relatedBookSearchQuery = uiState.relatedBookSearchQuery,
                    relatedBookSuggestions = uiState.relatedBookSuggestions,
                    relatedBookPairs = relatedBookPairs,

                    isFetchingMetadata = uiState.isFetchingMetadata,
                    metadataUrl = uiState.metadataUrl,
                    onMetadataUrlChanged = { onEvent(BookDetailUiEvent.EditMetadataUrlChanged(it)) },
                    metadataError = uiState.metadataError,
                    onFetchClick = {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                        onEvent(BookDetailUiEvent.EditFetchMetadataClicked)
                    },
                    onRelatedBookClick = { onEvent(BookDetailUiEvent.RelatedBookClicked(it)) }
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(onClick = { onEvent(BookDetailUiEvent.SaveChangesClicked) }, enabled = !uiState.isSaving, modifier = Modifier.weight(1f)) {
                        Text(saveChanges)
                    }
                    OutlinedButton(onClick = { onEvent(BookDetailUiEvent.CancelEditing) }, modifier = Modifier.weight(1f)) {
                        Text(cancelLabel)
                    }
                }
            } else {
                // Render Details
                val statusLabel = stringResource(id = when (book.status) {
                    BookStatus.READING -> R.string.status_reading
                    BookStatus.PLAN_TO_READ -> R.string.status_plan_to_read
                    BookStatus.WAITING -> R.string.status_waiting
                    BookStatus.COMPLETED -> R.string.status_completed
                    BookStatus.DROPPED -> R.string.status_dropped
                    BookStatus.ON_HOLD -> R.string.status_on_hold
                })

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CoverImage(
                        coverUrl = book.coverUrl,
                        title = book.title,
                        modifier = Modifier
                            .width(100.dp)
                            .aspectRatio(2f / 3f)
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        EyebrowText(statusLabel)
                        Text(book.title, style = MaterialTheme.typography.displaySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusBadge(book.status)
                            book.score?.let { ScoreBadge(it) }
                        }
                        if (!book.lastRead.isNullOrBlank() || !book.latestChapter.isNullOrBlank()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (!book.lastRead.isNullOrBlank()) {
                                    InfoBadge(label = "Last read: ${book.lastRead}")
                                }
                                if (!book.latestChapter.isNullOrBlank()) {
                                    InfoBadge(label = "Latest: ${book.latestChapter}")
                                }
                            }
                        }
                        if (book.status == BookStatus.WAITING) {
                            Button(onClick = { onEvent(BookDetailUiEvent.FetchLatestChapterClicked) }, enabled = !uiState.isFetchingLatest) {
                                Text(fetchLatest)
                            }
                            uiState.fetchLatestError?.let { error ->
                                Text(error, style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.error))
                            }
                        }
                    }
                }

                // Description
                Text(
                    text = book.description.ifBlank { stringResource(R.string.book_detail_no_description) },
                    style = MaterialTheme.typography.bodyMedium
                )

                // Genres List
                if (book.genres.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EyebrowText(stringResource(R.string.add_genres_label))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            book.genres.forEach { genre ->
                                SuggestionChip(
                                    onClick = { onEvent(BookDetailUiEvent.GenreClicked(genre)) },
                                    label = { Text(genre) }
                                )
                            }
                        }
                    }
                }

                // Stats Grid
                StatGrid(book = book)

                // Notes
                if (!book.notes.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EyebrowText(notesEyebrow)
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(book.notes, modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                // Custom Shelves
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EyebrowText(shelvesEyebrow)
                    val activeShelves = uiState.shelves.filter { it.bookIds.contains(book.id) }
                    if (activeShelves.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            activeShelves.forEach { shelf ->
                                SuggestionChip(
                                    onClick = { onEvent(BookDetailUiEvent.ShelfClicked(shelf.id)) },
                                    label = { Text(shelf.name) }
                                )
                            }
                        }
                    } else {
                        Text(stringResource(R.string.book_detail_no_shelves), style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                    }
                }

                // Source Links
                if (book.sources.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EyebrowText(sourcesEyebrow)
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                book.sources.forEach { source ->
                                    val displayLabel = getSourceLabel(source.siteName, source.url)
                                    Row(
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onEvent(
                                                    BookDetailUiEvent.SourceClicked(
                                                        source.url
                                                    )
                                                )
                                            }
                                            .padding(8.dp)
                                    ) {
                                        Text(displayLabel, style = MaterialTheme.typography.bodyMedium)
                                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                // Related Books
                if (uiState.relatedBooks.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EyebrowText(relatedEyebrow)
                        uiState.relatedBooks.forEach { rel ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onEvent(BookDetailUiEvent.RelatedBookClicked(rel.book.id)) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CoverImage(coverUrl = rel.book.coverUrl, title = rel.book.title, modifier = Modifier.size(40.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(rel.book.title, style = MaterialTheme.typography.titleMedium)
                                        rel.relationshipType?.let {
                                            Text(
                                                stringResource(R.string.book_detail_relation_type, it),
                                                style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.primary)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(48.dp))
        }
    }
}

@Composable
private fun InfoBadge(label: String, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSecondaryContainer))
    }
}

@Composable
private fun StatBox(label: String, value: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(text = label, style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
            Text(text = value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold))
        }
    }
}

@Composable
private fun StatGrid(book: Book) {
    val items = mutableListOf<Pair<String, String>>()

    items.add(stringResource(R.string.add_status_label) to stringResource(id = when (book.status) {
        BookStatus.READING -> R.string.status_reading
        BookStatus.PLAN_TO_READ -> R.string.status_plan_to_read
        BookStatus.WAITING -> R.string.status_waiting
        BookStatus.COMPLETED -> R.string.status_completed
        BookStatus.DROPPED -> R.string.status_dropped
        BookStatus.ON_HOLD -> R.string.status_on_hold
    }))

    items.add(stringResource(R.string.add_score_label) to getScoreText(book.score))
    items.add(stringResource(R.string.book_detail_stat_language) to (book.language ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.book_detail_stat_original_language) to (book.originalLanguage ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.add_last_read_label) to (book.lastRead?.let { DateFormatter.formatEuropean(it) }?.ifBlank { null } ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.add_latest_chapter_label) to (book.latestChapter ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.book_detail_stat_chapter_count) to (book.chapterCount?.toString() ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.book_detail_stat_last_upload) to (book.lastUploadedAt?.let { DateFormatter.formatEuropean(it) }?.ifBlank { null } ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.book_detail_stat_fetched) to (book.lastFetchedAt?.let { DateFormatter.formatEuropean(it) }?.ifBlank { null } ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.book_detail_stat_times_read) to book.timesRead.toString())
    items.add(stringResource(R.string.book_detail_stat_created_at) to (book.createdAt.ifBlank { null }?.let { DateFormatter.formatEuropean(it) } ?: stringResource(R.string.stat_placeholder_empty)))
    items.add(stringResource(R.string.book_detail_stat_last_updated) to DateFormatter.formatEuropean(book.updatedAt))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (i in items.indices step 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.weight(1f)) {
                    StatBox(label = items[i].first, value = items[i].second)
                }
                if (i + 1 < items.size) {
                    Box(modifier = Modifier.weight(1f)) {
                        StatBox(label = items[i + 1].first, value = items[i + 1].second)
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
