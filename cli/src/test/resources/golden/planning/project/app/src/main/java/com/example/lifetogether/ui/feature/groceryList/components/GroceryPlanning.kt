package com.example.lifetogether.ui.feature.groceryList.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.lifetogether.R
import com.example.lifetogether.domain.model.Category
import com.example.lifetogether.domain.model.grocery.GroceryEntry
import com.example.lifetogether.domain.model.grocery.GroceryPriceEstimate
import com.example.lifetogether.domain.model.grocery.GroceryShoppingList
import com.example.lifetogether.ui.common.add.AddNewListItem
import com.example.lifetogether.ui.common.button.PrimaryButton
import com.example.lifetogether.ui.feature.groceryList.GroceryControls
import com.example.lifetogether.ui.feature.groceryList.GroceryListUiEvent
import com.example.lifetogether.ui.feature.groceryList.GroceryOverlay
import com.example.lifetogether.ui.feature.groceryList.isValidGroceryPrice
import com.example.lifetogether.ui.theme.LifeTogetherTokens
import com.example.lifetogether.util.UNCATEGORIZED_CATEGORY
import com.example.lifetogether.util.formatDanishPrice

@Composable
internal fun PlanningList(
    list: GroceryShoppingList,
    categories: List<Category>,
    controls: GroceryControls,
    onEvent: (GroceryListUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = LifeTogetherTokens.spacing
    val pending = list.entries.filterNot { it.bought }
    val bought = list.entries.filter { it.bought }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = spacing.medium,
            end = spacing.medium,
            top = spacing.small,
            bottom = spacing.small,
        ),
    ) {
        item {
            PlanningSummary(list.estimate) { onEvent(GroceryListUiEvent.StartShopping) }
        }
        categories.forEach { category ->
            val items = pending.filter { it.category == category }
            if (items.isNotEmpty()) {
                item(key = category.name) {
                    Column(
                        modifier = Modifier.padding(top = spacing.large),
                        verticalArrangement = Arrangement.spacedBy(spacing.small),
                    ) {
                        CategoryHeading(categoryHeading(category))
                        items.forEach { entry ->
                            PlanningRow(entry) { onEvent(GroceryListUiEvent.ToggleBought(entry)) }
                        }
                    }
                }
            }
        }
        if (bought.isNotEmpty()) {
            item {
                BoughtSection(
                    entries = bought,
                    expanded = controls.planningBoughtExpanded,
                    shopping = false,
                    label = "Bought (${bought.size} items)",
                    onToggle = { onEvent(GroceryListUiEvent.ToggleBoughtSection) },
                    onItemToggle = { onEvent(GroceryListUiEvent.ToggleBought(it)) },
                    modifier = Modifier.padding(top = spacing.xLarge),
                )
            }
        }
    }
}

@Composable
private fun PlanningSummary(
    estimate: GroceryPriceEstimate,
    onShopping: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 84.dp)
                .padding(horizontal = spacing.medium, vertical = spacing.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(spacing.xSmall),
            ) {
                Text(
                    text = "Expected total: ${estimate.total.formatDanishPrice(approximate = true)}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                )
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
                        text = "Potential deals: ${estimate.savings.formatDanishPrice(approximate = true)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondary,
                    )
                }
            }

            FilledTonalButton(
                onClick = onShopping,
                shape = CircleShape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ),
                contentPadding = PaddingValues(horizontal = spacing.small + spacing.xSmall, vertical = spacing.small),
            ) {
                Text(
                    text = "Start shopping",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun PlanningRow(
    entry: GroceryEntry,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .groceryRow(bought = false, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = spacing.medium,
                vertical = spacing.small + spacing.xSmall,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.small),
        ) {
            GroceryCheckbox(bought = false, shopping = false)
            if (entry.storePromotion && entry.dealPrice == null) {
                entry.stores.firstOrNull()?.let { StoreBadge(it) }
            }
            Text(
                text = entry.name,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            entry.price?.let {
                Text(
                    text = it.formatDanishPrice(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (entry.spotDeal) colors.outline else colors.onBackground,
                    textDecoration = if (entry.spotDeal) TextDecoration.LineThrough else null,
                    maxLines = 1,
                )
            }
            entry.dealPrice?.let { amount ->
                val offerModifier = if (entry.spotDeal) {
                    Modifier
                } else {
                    Modifier
                        .background(colors.tertiaryContainer, CircleShape)
                        .padding(horizontal = spacing.small, vertical = spacing.xSmall / 2)
                }
                Row(
                    modifier = offerModifier,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = amount.formatDanishPrice(),
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (entry.spotDeal) FontWeight.Bold else FontWeight.Normal,
                        ),
                    )
                    entry.stores.forEach { StoreBadge(it, compact = !entry.spotDeal) }
                }
            }
        }
    }
}

@Composable
internal fun PlanningFooter(
    entries: List<GroceryEntry>,
    categories: List<Category>,
    newItemName: String,
    newItemPrice: String,
    selectedCategory: Category?,
    onEvent: (GroceryListUiEvent) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val focusManager = LocalFocusManager.current
    val deals = entries.count { !it.bought && it.hasDeal }
    val activeCategory = selectedCategory ?: categories.firstOrNull() ?: UNCATEGORIZED_CATEGORY
    val canSubmit = newItemName.isNotBlank() &&
        isValidGroceryPrice(newItemPrice) &&
        categories.isNotEmpty()

    Column(
        modifier = Modifier.padding(horizontal = spacing.medium),
    ) {
        AnimatedVisibility(visible = deals > 0) {
            Surface(
                onClick = { onEvent(GroceryListUiEvent.ShowOverlay(GroceryOverlay.DealsSheet)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = spacing.small)
                    .heightIn(min = LifeTogetherTokens.sizing.touchTargetMinimum),
                shape = CircleShape,
                color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = spacing.medium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.small),
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_price_tag),
                        contentDescription = null,
                        tint = colors.secondary,
                        modifier = Modifier.size(LifeTogetherTokens.sizing.iconSmall),
                    )
                    Text(
                        text = "$deals deals found",
                        modifier = Modifier.weight(1f),
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Review",
                        color = colors.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Icon(
                        painter = painterResource(id = R.drawable.ic_expand),
                        contentDescription = null,
                        tint = colors.onPrimaryContainer,
                        modifier = Modifier.size(LifeTogetherTokens.sizing.iconSmall),
                    )
                }
            }
        }

        AddNewListItem(
            textValue = newItemName,
            onTextChange = { onEvent(GroceryListUiEvent.NewItemNameChanged(it)) },
            priceValue = newItemPrice,
            onPriceChange = { onEvent(GroceryListUiEvent.NewItemPriceChanged(it)) },
            onAddClick = {
                onEvent(GroceryListUiEvent.SubmitNewItem)
                focusManager.clearFocus()
            },
            categoryList = categories,
            selectedCategory = activeCategory,
            onCategoryChange = { onEvent(GroceryListUiEvent.NewItemCategoryChanged(it)) },
            actionEnabled = canSubmit,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DealsSheet(
    entries: List<GroceryEntry>,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val activeDeals = entries.filter { !it.bought && it.hasDeal }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.primaryContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.medium)
                .padding(bottom = spacing.large),
            verticalArrangement = Arrangement.spacedBy(spacing.small),
        ) {
            Text(
                text = "Grocery deals",
                style = MaterialTheme.typography.headlineSmall,
                color = colors.onPrimaryContainer,
                modifier = Modifier.padding(bottom = spacing.xSmall),
            )

            activeDeals.forEachIndexed { index, entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = spacing.xSmall),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.small),
                ) {
                    Text(
                        text = entry.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    entry.stores.forEach { StoreBadge(it, compact = true) }
                    (entry.dealPrice ?: entry.price)?.let { amount ->
                        Text(
                            text = amount.formatDanishPrice(),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = colors.secondary,
                        )
                    }
                }
                if (index < activeDeals.lastIndex) {
                    HorizontalDivider(color = colors.outlineVariant)
                }
            }

            PrimaryButton(
                text = "Done",
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.small),
            )
        }
    }
}
