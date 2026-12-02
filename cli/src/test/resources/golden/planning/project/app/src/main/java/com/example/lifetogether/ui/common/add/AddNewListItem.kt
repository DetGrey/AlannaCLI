package com.example.lifetogether.ui.common.add

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.lifetogether.R
import com.example.lifetogether.domain.model.Category
import com.example.lifetogether.ui.common.button.AddButton
import com.example.lifetogether.ui.theme.LifeTogetherTheme
import com.example.lifetogether.ui.theme.LifeTogetherTokens
import com.example.lifetogether.util.UNCATEGORIZED_CATEGORY

@Composable
fun AddNewListItem(
    textValue: String,
    onTextChange: (String) -> Unit,
    priceValue: String,
    onPriceChange: (String) -> Unit,
    onAddClick: () -> Unit,
    categoryList: List<Category>,
    selectedCategory: Category,
    onCategoryChange: (Category) -> Unit,
    actionEnabled: Boolean = true,
) {
    ListItemInputBar(
        textValue = textValue,
        onTextChange = onTextChange,
        priceValue = priceValue,
        onPriceChange = onPriceChange,
        onActionClick = onAddClick,
        categoryList = categoryList,
        selectedCategory = selectedCategory,
        onCategoryChange = onCategoryChange,
        textFieldLabel = "Add item...",
        actionLabel = "Add item",
        isEdit = false,
        actionEnabled = actionEnabled,
    )
}

@Composable
fun EditListItem(
    textValue: String,
    onTextChange: (String) -> Unit,
    priceValue: String,
    onPriceChange: (String) -> Unit,
    onSaveClick: () -> Unit,
    categoryList: List<Category>,
    selectedCategory: Category,
    onCategoryChange: (Category) -> Unit,
    actionEnabled: Boolean = true,
) {
    ListItemInputBar(
        textValue = textValue,
        onTextChange = onTextChange,
        priceValue = priceValue,
        onPriceChange = onPriceChange,
        onActionClick = onSaveClick,
        categoryList = categoryList,
        selectedCategory = selectedCategory,
        onCategoryChange = onCategoryChange,
        textFieldLabel = "Edit item...",
        actionLabel = "Save item",
        isEdit = true,
        actionEnabled = actionEnabled,
    )
}

@Composable
private fun ListItemInputBar(
    textValue: String,
    onTextChange: (String) -> Unit,
    priceValue: String,
    onPriceChange: (String) -> Unit,
    onActionClick: () -> Unit,
    categoryList: List<Category>,
    selectedCategory: Category,
    onCategoryChange: (Category) -> Unit,
    textFieldLabel: String,
    actionLabel: String,
    isEdit: Boolean,
    actionEnabled: Boolean,
) {
    val spacing = LifeTogetherTokens.spacing
    val colors = MaterialTheme.colorScheme
    var categoryMenuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.small),
            verticalArrangement = Arrangement.spacedBy(spacing.small),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactInputField(
                    value = textValue,
                    onValueChange = onTextChange,
                    placeholder = textFieldLabel,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = MaterialTheme.shapes.medium,
                    horizontalPadding = spacing.medium,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Next,
                    ),
                    leadingIcon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_add_grocery),
                            contentDescription = null,
                            tint = colors.tertiary,
                            modifier = Modifier.size(LifeTogetherTokens.sizing.iconMedium),
                        )
                    },
                )

                AddButton(
                    onClick = onActionClick,
                    size = 52.dp,
                    iconResId = if (isEdit) R.drawable.ic_checkmark else R.drawable.ic_plus,
                    contentDescription = actionLabel,
                    enabled = actionEnabled,
                )
            }

            Row(
                modifier = Modifier.padding(horizontal = spacing.xSmall),
                horizontalArrangement = Arrangement.spacedBy(spacing.small),
            ) {
                CompactInputField(
                    value = priceValue,
                    onValueChange = onPriceChange,
                    placeholder = "Price (kr.)",
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                    shape = MaterialTheme.shapes.small,
                    horizontalPadding = spacing.small + spacing.xSmall,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (actionEnabled) onActionClick()
                        },
                    ),
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(MaterialTheme.shapes.small)
                            .background(colors.primaryContainer)
                            .clickable(role = Role.Button) { categoryMenuExpanded = true }
                            .padding(horizontal = spacing.small),
                        horizontalArrangement = Arrangement.spacedBy(spacing.xSmall, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${selectedCategory.emoji} ${selectedCategory.name}".trim(),
                            color = colors.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            painter = painterResource(id = R.drawable.ic_expanded),
                            contentDescription = "Select category",
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(LifeTogetherTokens.sizing.iconSmall),
                        )
                    }

                    DropdownMenu(
                        expanded = categoryMenuExpanded,
                        onDismissRequest = { categoryMenuExpanded = false },
                    ) {
                        categoryList.forEach { category ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${category.emoji} ${category.name}".trim(),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                                onClick = {
                                    onCategoryChange(category)
                                    categoryMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    shape: Shape,
    horizontalPadding: Dp,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.semantics { contentDescription = placeholder },
        singleLine = true,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onPrimaryContainer),
        cursorBrush = SolidColor(colors.secondary),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(colors.primaryContainer)
                    .padding(horizontal = horizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LifeTogetherTokens.spacing.small),
            ) {
                leadingIcon?.invoke()
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun Preview() {
    LifeTogetherTheme {
        Column(verticalArrangement = Arrangement.spacedBy(LifeTogetherTokens.spacing.small)) {
            AddNewListItem(
                textValue = "Apple",
                onTextChange = { },
                priceValue = "1.5",
                onPriceChange = { },
                onAddClick = { },
                categoryList = listOf(UNCATEGORIZED_CATEGORY),
                selectedCategory = UNCATEGORIZED_CATEGORY,
                onCategoryChange = { },
            )
            EditListItem(
                textValue = "Banana and chocolate cake",
                onTextChange = { },
                priceValue = "",
                onPriceChange = { },
                onSaveClick = { },
                categoryList = listOf(UNCATEGORIZED_CATEGORY),
                selectedCategory = UNCATEGORIZED_CATEGORY,
                onCategoryChange = { },
            )
        }
    }
}
