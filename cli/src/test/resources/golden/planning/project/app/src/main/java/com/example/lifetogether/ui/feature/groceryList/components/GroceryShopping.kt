package com.example.lifetogether.ui.feature.groceryList.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.lifetogether.R
import com.example.lifetogether.domain.model.Category
import com.example.lifetogether.domain.model.grocery.GroceryEntry
import com.example.lifetogether.domain.model.grocery.GroceryShoppingList
import com.example.lifetogether.domain.model.grocery.GroceryStore
import com.example.lifetogether.ui.common.dialog.ConfirmationDialog
import com.example.lifetogether.ui.common.dropdown.Dropdown
import com.example.lifetogether.ui.common.textfield.CustomTextField
import com.example.lifetogether.ui.feature.groceryList.GroceryControls
import com.example.lifetogether.ui.feature.groceryList.GroceryListUiEvent
import com.example.lifetogether.ui.feature.groceryList.GroceryOverlay
import com.example.lifetogether.ui.feature.groceryList.isValidGroceryPrice
import com.example.lifetogether.ui.feature.groceryList.parseGroceryPrice
import com.example.lifetogether.ui.theme.BadgeTextStyle
import com.example.lifetogether.ui.theme.CompactBadgeTextStyle
import com.example.lifetogether.ui.theme.LifeTogetherTokens
import com.example.lifetogether.util.formatDanishPrice

@Composable
internal fun ShoppingList(
    list: GroceryShoppingList,
    categories: List<Category>,
    controls: GroceryControls,
    onEvent: (GroceryListUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = controls.store
    val entries = list.entries
    val pending = entries.filterNot { it.bought }
    val (inStore, elsewhere) = pending.partition { it.matchesStore(store) }
    val groups = categories.mapNotNull { category ->
        val items = inStore.filter { it.category == category }
        if (items.isEmpty()) null else category to items
    }
    val bought = entries.filter { it.bought && (store == null || it.boughtAt == store) }
    val spacing = LifeTogetherTokens.spacing

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = spacing.medium, bottom = spacing.medium),
    ) {
        item {
            StoreFilters(pending, store) { onEvent(GroceryListUiEvent.SelectStore(it)) }
        }
        item {
            ShoppingSummary(
                list = list,
                store = store,
                modifier = Modifier.padding(
                    start = spacing.medium,
                    end = spacing.medium,
                    top = spacing.small + spacing.xSmall,
                    bottom = spacing.small,
                ),
            )
        }
        groups.forEachIndexed { index, (category, items) ->
            item(key = category.name) {
                Column(
                    modifier = Modifier.padding(
                        start = spacing.medium,
                        end = spacing.medium,
                        top = if (index == 0) spacing.xSmall else spacing.large,
                    ),
                    verticalArrangement = Arrangement.spacedBy(spacing.small),
                ) {
                    CategoryHeading(categoryHeading(category))
                    items.forEach { entry ->
                        ShoppingRow(entry, store) { onEvent(GroceryListUiEvent.ToggleBought(entry)) }
                    }
                }
            }
        }
        if (elsewhere.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .padding(start = spacing.medium, end = spacing.medium, top = spacing.large)
                        .alpha(0.42f),
                    verticalArrangement = Arrangement.spacedBy(spacing.small),
                ) {
                    CategoryHeading("Other stores", color = MaterialTheme.colorScheme.onPrimaryContainer)
                    elsewhere.forEach { entry ->
                        ShoppingRow(entry, store, otherStore = true) { onEvent(GroceryListUiEvent.ToggleBought(entry)) }
                    }
                }
            }
        }
        if (bought.isNotEmpty()) {
            item {
                BoughtSection(
                    entries = bought,
                    expanded = controls.shoppingBoughtExpanded,
                    shopping = true,
                    label = if (store == null) {
                        "Bought (${bought.size} items)"
                    } else {
                        "Bought at ${store.label} (${bought.size} items)"
                    },
                    onToggle = { onEvent(GroceryListUiEvent.ToggleBoughtSection) },
                    onItemToggle = { onEvent(GroceryListUiEvent.ToggleBought(it)) },
                    modifier = Modifier.padding(start = spacing.medium, end = spacing.medium, top = spacing.large),
                )
            }
        }
    }
}

@Composable
private fun StoreFilters(
    pending: List<GroceryEntry>,
    selected: GroceryStore?,
    onSelect: (GroceryStore?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = spacing.small),
        horizontalArrangement = Arrangement.spacedBy(spacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        (listOf(null) + GroceryStore.entries).forEach { store ->
            val active = store == selected
            val accent = store?.brandColor() ?: colors.secondary
            val matchingCount = pending.count { it.matchesStore(store) }
            val exclusiveCount = if (store == null) 0 else pending.count { it.stores == listOf(store) }

            Surface(
                modifier = Modifier
                    .heightIn(min = if (active) 40.dp else 34.dp)
                    .clip(CircleShape)
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(store) }),
                shape = CircleShape,
                color = if (active) colors.primaryContainer else colors.surfaceVariant,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = if (active || store == null) spacing.medium else spacing.small + spacing.xSmall),
                    horizontalArrangement = Arrangement.spacedBy(spacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (store != null) {
                        Box(
                            modifier = Modifier
                                .size(if (active) 10.dp else 8.dp)
                                .background(accent, CircleShape),
                        )
                    }
                    Text(
                        text = store?.label ?: "All",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        ),
                        color = colors.onPrimaryContainer,
                        maxLines = 1,
                    )
                    if (store != null && active) {
                        Box(
                            modifier = Modifier
                                .height(26.dp)
                                .background(accent.copy(alpha = 0.20f), CircleShape)
                                .padding(horizontal = spacing.small),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "$matchingCount left",
                                style = CompactBadgeTextStyle,
                                color = if (store.brandStyle().isDarkForeground) accent else colors.onPrimaryContainer,
                            )
                        }
                    } else if (exclusiveCount > 0) {
                        Text(
                            text = exclusiveCount.toString(),
                            style = CompactBadgeTextStyle,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShoppingSummary(
    list: GroceryShoppingList,
    store: GroceryStore?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val estimate = list.estimateAt(store)
    val unpriced = list.entries.count { it.price == null }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
    ) {
        Column(
            modifier = Modifier.padding(spacing.medium),
            verticalArrangement = Arrangement.spacedBy(spacing.small),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.small),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_piggy_bank),
                    contentDescription = null,
                    tint = colors.secondary,
                    modifier = Modifier.size(LifeTogetherTokens.sizing.iconSmall),
                )
                Text(
                    text = buildAnnotatedString {
                        append("${store?.label ?: "All"} total: ")
                        withStyle(SpanStyle(color = colors.secondary)) {
                            append(estimate.total.formatDanishPrice(approximate = true))
                        }
                    },
                    modifier = Modifier.weight(1f),
                    color = colors.onPrimaryContainer,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = "Total list: ${list.estimate.total.formatDanishPrice(approximate = true)}",
                    modifier = Modifier.widthIn(min = 110.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.onPrimaryContainer,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .height(28.dp)
                        .background(colors.secondary.copy(alpha = 0.16f), CircleShape)
                        .padding(horizontal = spacing.small),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_check_circle),
                        contentDescription = null,
                        tint = colors.secondary,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = "Save ${estimate.savings.formatDanishPrice(approximate = true)}",
                        style = BadgeTextStyle,
                        color = colors.secondary,
                    )
                }
                Text(
                    text = "$unpriced ${if (unpriced == 1) "item" else "items"} unpriced",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ShoppingRow(
    entry: GroceryEntry,
    store: GroceryStore?,
    otherStore: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val localDeal = entry.dealPrice != null && !otherStore
    val spotDealColor = GroceryStore.Netto.brandColor()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .groceryRow(bought = false, onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = spacing.medium, vertical = spacing.small + spacing.xSmall),
            horizontalArrangement = Arrangement.spacedBy(spacing.small + spacing.xSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GroceryCheckbox(bought = false, shopping = true)
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.name,
                        modifier = Modifier.weight(1f, fill = false),
                        color = colors.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.spotDeal && localDeal) {
                        Row(
                            modifier = Modifier
                                .height(24.dp)
                                .background(spotDealColor.copy(alpha = 0.20f), RoundedCornerShape(4.dp))
                                .padding(horizontal = spacing.xSmall + 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.xSmall),
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_price_tag),
                                contentDescription = null,
                                tint = spotDealColor,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "Spot Deal",
                                style = CompactBadgeTextStyle,
                                color = spotDealColor,
                            )
                        }
                    } else if (otherStore) {
                        entry.stores.firstOrNull()?.let { StoreBadge(it, compact = true) }
                    }
                }
                if (entry.note.isNotEmpty()) {
                    Text(
                        text = entry.note,
                        color = if (entry.spotDeal && localDeal) colors.secondary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            entry.priceAt(store)?.let {
                Row(
                    modifier = if (otherStore) {
                        Modifier
                    } else {
                        Modifier
                            .background(
                                color = if (entry.spotDeal && localDeal) {
                                    colors.secondary.copy(alpha = 0.16f)
                                } else {
                                    colors.primaryContainer
                                },
                                shape = MaterialTheme.shapes.small,
                            )
                            .padding(horizontal = spacing.small, vertical = spacing.xSmall)
                    },
                    horizontalArrangement = Arrangement.spacedBy(spacing.xSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (localDeal && !entry.spotDeal) {
                        val accent = (store ?: entry.stores.first()).brandColor()
                        Box(modifier = Modifier.size(6.dp).background(accent, CircleShape))
                    }
                    Text(
                        text = it.formatDanishPrice(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = if (entry.spotDeal && localDeal) FontWeight.Bold else FontWeight.Medium,
                        ),
                        color = if (entry.spotDeal && localDeal) colors.secondary else colors.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ShoppingFooter(
    entries: List<GroceryEntry>,
    store: GroceryStore?,
    onEvent: (GroceryListUiEvent) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val bought = entries.count { it.bought && (store == null || it.boughtAt == store) }
    val remaining = entries.count { !it.bought && it.matchesStore(store) }
    val total = bought + remaining

    Surface(color = colors.surfaceContainerLow) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.medium, vertical = spacing.small),
            horizontalArrangement = Arrangement.spacedBy(spacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(spacing.xSmall),
            ) {
                Text(
                    text = "$bought of $total",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.onPrimaryContainer,
                )
                LinearProgressIndicator(
                    progress = { if (total == 0) 0f else bought.toFloat() / total },
                    modifier = Modifier.fillMaxWidth().clip(CircleShape),
                    color = colors.secondary,
                    trackColor = colors.onPrimaryContainer.copy(alpha = 0.12f),
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }

            FilledTonalButton(
                onClick = { onEvent(GroceryListUiEvent.ShowOverlay(GroceryOverlay.QuickAddDialog)) },
                shape = CircleShape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ),
                contentPadding = PaddingValues(horizontal = spacing.medium, vertical = spacing.small),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_plus),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = spacing.xSmall)
                        .size(LifeTogetherTokens.sizing.iconSmall),
                )
                Text(
                    text = "Quick Add",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Button(
                onClick = { onEvent(GroceryListUiEvent.FinishShopping) },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.secondary,
                    contentColor = colors.onSecondary,
                ),
                contentPadding = PaddingValues(horizontal = spacing.medium, vertical = spacing.small),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_done_all),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = spacing.xSmall)
                        .size(LifeTogetherTokens.sizing.iconSmall),
                )
                Text(
                    text = "Finish",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}

@Composable
internal fun QuickAddDialog(
    categories: List<Category>,
    onEvent: (GroceryListUiEvent) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var categoryName by rememberSaveable { mutableStateOf(categories.firstOrNull()?.name) }
    var dropdownExpanded by rememberSaveable { mutableStateOf(false) }
    val category = categories.firstOrNull { it.name == categoryName } ?: categories.firstOrNull()
    val close = { onEvent(GroceryListUiEvent.ShowOverlay(null)) }
    val validPrice = isValidGroceryPrice(amount)

    ConfirmationDialog(
        onDismiss = close,
        onConfirm = {
            category?.let {
                onEvent(GroceryListUiEvent.QuickAddItem(name.trim(), it, parseGroceryPrice(amount)))
            }
        },
        dialogTitle = "Quick Add",
        dialogMessage = null,
        dismissButtonMessage = "Cancel",
        confirmButtonMessage = "Add",
        confirmEnabled = name.isNotBlank() && validPrice && category != null,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(LifeTogetherTokens.spacing.small)) {
                CustomTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Item",
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                    capitalization = true,
                )
                CustomTextField(
                    value = amount,
                    onValueChange = { amount = it },
                    label = "Price (kr.)",
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                    isError = !validPrice,
                )
                Dropdown(
                    selectedValue = category?.let { "${it.emoji} ${it.name}".trim() }.orEmpty(),
                    expanded = dropdownExpanded,
                    onExpandedChange = { dropdownExpanded = it },
                    options = categories.map { "${it.emoji} ${it.name}".trim() },
                    label = "Category",
                    onValueChangedEvent = { selectedLabel ->
                        categories.firstOrNull { "${it.emoji} ${it.name}".trim() == selectedLabel }?.let {
                            categoryName = it.name
                        }
                    },
                )
            }
        },
    )
}
