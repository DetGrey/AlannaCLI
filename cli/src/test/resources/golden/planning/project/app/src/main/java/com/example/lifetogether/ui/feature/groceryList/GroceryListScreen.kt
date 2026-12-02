package com.example.lifetogether.ui.feature.groceryList

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.lifetogether.R
import com.example.lifetogether.domain.model.Category
import com.example.lifetogether.domain.model.grocery.GroceryEntry
import com.example.lifetogether.domain.model.grocery.GroceryItem
import com.example.lifetogether.domain.model.grocery.GroceryPriceEstimate
import com.example.lifetogether.domain.model.grocery.GroceryShoppingList
import com.example.lifetogether.domain.model.grocery.GroceryStore
import com.example.lifetogether.ui.common.AppTopBar
import com.example.lifetogether.ui.common.animation.AnimatedLoadingContent
import com.example.lifetogether.ui.common.skeleton.Skeletons
import com.example.lifetogether.ui.feature.groceryList.components.DealsSheet
import com.example.lifetogether.ui.feature.groceryList.components.PlanningFooter
import com.example.lifetogether.ui.feature.groceryList.components.PlanningList
import com.example.lifetogether.ui.feature.groceryList.components.QuickAddDialog
import com.example.lifetogether.ui.feature.groceryList.components.ShoppingFooter
import com.example.lifetogether.ui.feature.groceryList.components.ShoppingList
import com.example.lifetogether.ui.theme.LifeTogetherTheme
import com.example.lifetogether.ui.theme.LifeTogetherTokens

@Composable
internal fun GroceryListScreen(
    uiState: GroceryListUiState,
    onUiEvent: (GroceryListUiEvent) -> Unit,
    onNavigationEvent: (GroceryListNavigationEvent) -> Unit,
) {
    val content = uiState as? GroceryListUiState.Content
    val controls = content?.controls ?: GroceryControls()
    val shopping = controls.mode == GroceryMode.Shopping

    Scaffold(
        containerColor = if (shopping) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.background
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            GroceryTopBar(
                shopping = shopping,
                favorite = controls.favorite,
                onBack = {
                    if (shopping) {
                        onUiEvent(GroceryListUiEvent.FinishShopping)
                    } else {
                        onNavigationEvent(GroceryListNavigationEvent.NavigateBack)
                    }
                },
                onFavorite = { onUiEvent(GroceryListUiEvent.ToggleFavorite) },
            )
        },
        bottomBar = {
            if (content != null) {
                if (shopping) {
                    ShoppingFooter(content.entries, controls.store, onUiEvent)
                } else {
                    PlanningFooter(
                        entries = content.entries,
                        categories = content.categories,
                        newItemName = controls.newItemName,
                        newItemPrice = controls.newItemPrice,
                        selectedCategory = controls.selectedCategory,
                        onEvent = onUiEvent,
                    )
                }
            }
        },
    ) { padding ->
        AnimatedLoadingContent(
            isLoading = uiState is GroceryListUiState.Loading,
            label = "grocery_list_loading_content",
            loadingContent = {
                Skeletons.ListDetail(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                )
            },
        ) {
            val loaded = content ?: return@AnimatedLoadingContent
            AnimatedContent(
                targetState = loaded.controls.mode,
                modifier = Modifier.padding(padding),
                label = "Grocery mode",
            ) { mode ->
                when (mode) {
                    GroceryMode.Planning -> PlanningList(
                        list = loaded.list,
                        categories = loaded.categories,
                        controls = loaded.controls,
                        onEvent = onUiEvent,
                    )
                    GroceryMode.Shopping -> ShoppingList(
                        list = loaded.list,
                        categories = loaded.categories,
                        controls = loaded.controls,
                        onEvent = onUiEvent,
                    )
                }
            }
        }
    }

    if (content != null) {
        when (controls.overlay) {
            GroceryOverlay.DealsSheet -> DealsSheet(content.entries) {
                onUiEvent(GroceryListUiEvent.ShowOverlay(null))
            }
            GroceryOverlay.QuickAddDialog -> QuickAddDialog(content.categories, onUiEvent)
            null -> Unit
        }
    }
}

@Composable
private fun GroceryTopBar(
    shopping: Boolean,
    favorite: Boolean,
    onBack: () -> Unit,
    onFavorite: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val sizing = LifeTogetherTokens.sizing

    AppTopBar(
        text = if (shopping) "Shopping Mode" else "Grocery List",
        titleContent = {
            Text(
                text = if (shopping) "Shopping Mode" else "Grocery List",
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Medium),
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationContent = {
            Box(modifier = Modifier.padding(start = spacing.small + spacing.xSmall)) {
                IconButton(onClick = onBack) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(
                                color = if (shopping) Color.Transparent else colors.surfaceContainer,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_back),
                            contentDescription = if (shopping) "Back to planning" else "Back",
                            tint = colors.onBackground,
                            modifier = Modifier.size(sizing.iconSmall),
                        )
                    }
                }
            }
        },
        actionsContent = {
            if (!shopping) {
                Box(modifier = Modifier.padding(end = spacing.small)) {
                    IconToggleButton(
                        checked = favorite,
                        onCheckedChange = { onFavorite() },
                        modifier = Modifier.semantics { contentDescription = "Favorite grocery list" },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(colors.secondary.copy(alpha = 0.16f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(
                                    id = if (favorite) R.drawable.ic_heart else R.drawable.ic_heart_outline,
                                ),
                                contentDescription = null,
                                tint = colors.secondary,
                                modifier = Modifier.size(sizing.iconSmall),
                            )
                        }
                    }
                }
            }
        },
        containerColor = colors.surfaceContainerLow,
    )
}

private val previewProduce = Category("🍎", "Fruits & vegetables")
private val previewHotDrinks = Category("☕", "Hot drinks")
private val previewDairy = Category("🥛", "Dairy & eggs")
private val previewCategories = listOf(previewProduce, previewHotDrinks, previewDairy)

private fun previewShoppingList(): GroceryShoppingList {
    val entries = listOf(
        GroceryEntry(
            item = GroceryItem(id = "p1", familyId = "preview", itemName = "Apples (1kg)", category = previewProduce, approxPrice = 15f),
            note = "Pink Lady bag",
        ),
        GroceryEntry(
            item = GroceryItem(id = "p2", familyId = "preview", itemName = "Bananas", category = previewProduce, approxPrice = 12f),
            note = "8 kr. bundle at Netto",
            stores = listOf(GroceryStore.Netto, GroceryStore.Rema),
            dealPrice = 8.0,
            spotDeal = true,
        ),
        GroceryEntry(
            item = GroceryItem(id = "p3", familyId = "preview", itemName = "Coffee beans", category = previewHotDrinks, approxPrice = 45f),
            note = "Lavazza Espresso 500g",
            stores = listOf(GroceryStore.Fotex),
            storePromotion = true,
        ),
        GroceryEntry(
            item = GroceryItem(id = "p4", familyId = "preview", itemName = "Oat Milk", category = previewDairy, approxPrice = 16f, completed = true),
            boughtAt = GroceryStore.Netto,
        ),
    )
    return GroceryShoppingList(
        entries = entries,
        estimate = GroceryPriceEstimate(total = 180.0, savings = 32.0),
        storeEstimates = mapOf(
            GroceryStore.Netto to GroceryPriceEstimate(total = 115.0, savings = 32.0),
        ),
    )
}

@Preview(widthDp = 390, heightDp = 938, showSystemUi = true)
@Composable
private fun GroceryPlanningPreview() {
    LifeTogetherTheme {
        GroceryListScreen(
            uiState = GroceryListUiState.Content(
                list = previewShoppingList(),
                categories = previewCategories,
            ),
            onUiEvent = {},
            onNavigationEvent = {},
        )
    }
}

@Preview(widthDp = 390, heightDp = 938, showSystemUi = true)
@Composable
private fun GroceryShoppingPreview() {
    LifeTogetherTheme {
        GroceryListScreen(
            uiState = GroceryListUiState.Content(
                list = previewShoppingList(),
                categories = previewCategories,
                controls = GroceryControls(mode = GroceryMode.Shopping),
            ),
            onUiEvent = {},
            onNavigationEvent = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun GroceryLoadingPreview() {
    LifeTogetherTheme {
        GroceryListScreen(
            uiState = GroceryListUiState.Loading,
            onUiEvent = {},
            onNavigationEvent = {},
        )
    }
}
