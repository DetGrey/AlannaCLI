package com.example.lifetogether.ui.feature.groceryList.components

import androidx.compose.ui.graphics.Color
import com.example.lifetogether.domain.model.grocery.GroceryStore

internal data class GroceryStoreStyle(
    val brandColor: Color,
    val isDarkForeground: Boolean,
    val isRectangular: Boolean,
)

internal fun GroceryStore.brandStyle(): GroceryStoreStyle = when (this) {
    GroceryStore.Netto -> GroceryStoreStyle(
        brandColor = Color(0xFFFFD100),
        isDarkForeground = true,
        isRectangular = false,
    )
    GroceryStore.Fotex -> GroceryStoreStyle(
        brandColor = Color(0xFF002D49),
        isDarkForeground = false,
        isRectangular = true,
    )
    GroceryStore.Rema -> GroceryStoreStyle(
        brandColor = Color(0xFF00358E),
        isDarkForeground = false,
        isRectangular = false,
    )
    GroceryStore.Lidl -> GroceryStoreStyle(
        brandColor = Color(0xFF0050AA),
        isDarkForeground = false,
        isRectangular = false,
    )
}

internal fun GroceryStore.brandColor(): Color = brandStyle().brandColor
