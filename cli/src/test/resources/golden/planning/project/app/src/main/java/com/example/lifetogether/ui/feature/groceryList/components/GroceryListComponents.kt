package com.example.lifetogether.ui.feature.groceryList.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.lifetogether.R
import com.example.lifetogether.domain.model.Category
import com.example.lifetogether.domain.model.grocery.GroceryEntry
import com.example.lifetogether.domain.model.grocery.GroceryStore
import com.example.lifetogether.ui.theme.BadgeTextStyle
import com.example.lifetogether.ui.theme.CompactBadgeTextStyle
import com.example.lifetogether.ui.theme.LifeTogetherTokens
import com.example.lifetogether.util.formatDanishPrice
import java.util.Locale

internal fun categoryHeading(category: Category): String =
    "${category.emoji} ${category.name}".trim()

@Composable
internal fun StoreBadge(
    store: GroceryStore,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val style = store.brandStyle()
    val spacing = LifeTogetherTokens.spacing
    val shape = if (style.isRectangular) RoundedCornerShape(5.dp) else CircleShape
    Box(
        modifier = Modifier
            .background(style.brandColor, shape)
            .height(if (compact) 24.dp else 28.dp)
            .padding(horizontal = if (style.isRectangular) spacing.small else spacing.xSmall + 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = store.label,
            color = if (style.isDarkForeground) colors.background else colors.onBackground,
            style = if (compact) CompactBadgeTextStyle else BadgeTextStyle,
            maxLines = 1,
        )
    }
}

@Composable
internal fun GroceryCheckbox(
    bought: Boolean,
    shopping: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val size = if (bought && shopping) 20.dp else 24.dp
    Box(
        modifier = Modifier
            .size(size)
            .background(
                color = if (bought) colors.secondary else colors.primaryContainer,
                shape = RoundedCornerShape(if (bought) 6.dp else 8.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(id = R.drawable.ic_checkmark),
            contentDescription = null,
            tint = if (bought) colors.onSecondary else colors.onPrimaryContainer.copy(alpha = 0.45f),
            modifier = Modifier.size(if (bought) 12.dp else 14.dp),
        )
    }
}

internal fun Modifier.groceryRow(bought: Boolean, onClick: () -> Unit): Modifier =
    toggleable(value = bought, role = Role.Checkbox, onValueChange = { onClick() })

@Composable
internal fun CategoryHeading(
    text: String,
    color: Color = MaterialTheme.colorScheme.tertiary,
) {
    Text(
        text = text.uppercase(Locale.ROOT),
        modifier = Modifier.padding(horizontal = LifeTogetherTokens.spacing.xSmall),
        style = MaterialTheme.typography.titleSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.7.sp,
        ),
        color = color,
    )
}

@Composable
internal fun BoughtSection(
    entries: List<GroceryEntry>,
    expanded: Boolean,
    shopping: Boolean,
    label: String,
    onToggle: () -> Unit,
    onItemToggle: (GroceryEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val spacing = LifeTogetherTokens.spacing
    val shape = if (shopping) MaterialTheme.shapes.small else MaterialTheme.shapes.medium

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse" else "Expand",
                    onClick = onToggle,
                )
                .padding(if (shopping) spacing.medium else spacing.small + spacing.xSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.small),
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_check_circle),
                contentDescription = null,
                tint = colors.secondary,
                modifier = Modifier.size(LifeTogetherTokens.sizing.iconSmall),
            )
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = colors.onPrimaryContainer,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (shopping) FontWeight.SemiBold else FontWeight.Normal,
                ),
            )
            Icon(
                painter = painterResource(id = R.drawable.ic_expanded),
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier
                    .size(LifeTogetherTokens.sizing.iconSmall)
                    .graphicsLayer { rotationZ = if (expanded) 180f else 0f },
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(
                    start = spacing.medium,
                    end = spacing.medium,
                    bottom = spacing.small,
                ),
            ) {
                entries.forEach { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .groceryRow(bought = true) { onItemToggle(entry) }
                            .padding(
                                horizontal = spacing.small + spacing.xSmall,
                                vertical = spacing.small + spacing.xSmall,
                            )
                            .alpha(0.75f),
                        horizontalArrangement = Arrangement.spacedBy(spacing.small + spacing.xSmall),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GroceryCheckbox(bought = true, shopping = shopping)
                        Text(
                            text = entry.name,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onPrimaryContainer,
                            textDecoration = TextDecoration.LineThrough,
                        )
                        entry.priceAt(entry.boughtAt)?.let {
                            Text(
                                text = it.formatDanishPrice(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondary,
                            )
                        }
                    }
                }
            }
        }
    }
}
