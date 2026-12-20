package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Tinted folder-style collapsible category card used on the Settings screen. */
@Composable
internal fun SettingsFolderCard(
    title: String,
    cardColor: Color,
    borderColor: Color,
    badgeColor: Color,
    accentColor: Color,
    dividerColor: Color,
    overlayIcon: ImageVector,
    testTag: String,
    subtitle: String? = null,
    initiallyExpanded: Boolean = true,
    content: @Composable ColumnScope.(dividerColor: Color, accentColor: Color) -> Unit,
) {
    var expanded by rememberSaveable(testTag) { mutableStateOf(initiallyExpanded) }
    val folderController = LocalFolderBackController.current
    if (folderController != null) {
        DisposableEffect(folderController, testTag, expanded) {
            folderController.register(testTag, expanded) { expanded = false }
            onDispose { folderController.unregister(testTag) }
        }
    } else {
        BackHandler(enabled = expanded) { expanded = false }
    }

    val colors = SettingsPalette.current()
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "folder_group_chevron",
    )
    val shape = RoundedCornerShape(16.dp)

    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(cardColor, cardColor.copy(alpha = 0.94f)),
                ),
                shape = shape,
            )
            .border(1.dp, borderColor, shape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .testTag(testTag)
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Tinted badge displaying a folder glyph with a small contextual emblem corner.
            Box(
                Modifier
                    .size(44.dp)
                    .background(badgeColor, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (expanded) FolderOpenIcon else FolderIcon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp),
                )
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 2.dp, y = 2.dp)
                        .size(18.dp)
                        .background(colors.surface, CircleShape)
                        .border(1.dp, borderColor, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = overlayIcon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.titleText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(32.dp)
                    .background(accentColor.copy(alpha = 0.08f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ChevronDownIcon,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = accentColor,
                    modifier = Modifier.size(20.dp).rotate(chevronRotation),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(color = dividerColor, thickness = 1.dp)
                Column(
                    Modifier.fillMaxWidth(),
                    content = { content(dividerColor, accentColor) },
                )
            }
        }
    }
}

/** Expandable row inside a [SettingsFolderCard], preserving step-by-step Back collapse. */
@Composable
internal fun SettingsExpandableRow(
    title: String,
    subtitle: String,
    testTag: String,
    accentColor: Color,
    dividerColor: Color,
    showTopDivider: Boolean = false,
    leadingDotColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(testTag) { mutableStateOf(false) }
    val folderController = LocalFolderBackController.current
    if (folderController != null) {
        DisposableEffect(folderController, testTag, expanded) {
            folderController.register(testTag, expanded) { expanded = false }
            onDispose { folderController.unregister(testTag) }
        }
    } else {
        BackHandler(enabled = expanded) { expanded = false }
    }

    val colors = SettingsPalette.current()
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "row_chevron",
    )

    Column(Modifier.fillMaxWidth()) {
        if (showTopDivider) {
            HorizontalDivider(
                color = dividerColor,
                thickness = 1.dp,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .testTag(testTag)
                .semantics { contentDescription = "$title, $subtitle" }
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (leadingDotColor != null) {
                        Canvas(Modifier.size(7.dp)) {
                            drawCircle(color = leadingDotColor, center = Offset(size.width / 2f, size.height / 2f))
                        }
                    }
                    Text(
                        text = title,
                        fontSize = 15.5.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.titleText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.mutedText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = if (expanded) accentColor else colors.mutedText,
                modifier = Modifier.size(22.dp).rotate(chevronRotation),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surface.copy(alpha = 0.92f))
                    .border(1.dp, dividerColor, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                content = content,
            )
        }
    }
}

/** Compact Material sparkle icon vector for the AI & Persona folder badge. */
internal val SparkleIcon: ImageVector by lazy {
    ImageVector.Builder("Sparkle", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 2f)
            lineTo(14.6f, 9.4f)
            lineTo(22f, 12f)
            lineTo(14.6f, 14.6f)
            lineTo(12f, 22f)
            lineTo(9.4f, 14.6f)
            lineTo(2f, 12f)
            lineTo(9.4f, 9.4f)
            close()
        }
    }.build()
}

/** Compact Material tune/sliders icon vector for the System & Voice Controls folder badge. */
internal val SlidersIcon: ImageVector by lazy {
    ImageVector.Builder("Sliders", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(3f, 17f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(6f)
            verticalLineToRelative(-2f)
            horizontalLineTo(3f)
            close()
            moveTo(3f, 5f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(10f)
            verticalLineTo(5f)
            horizontalLineTo(3f)
            close()
            moveTo(13f, 21f)
            verticalLineToRelative(-2f)
            horizontalLineToRelative(8f)
            verticalLineToRelative(-2f)
            horizontalLineToRelative(-8f)
            verticalLineToRelative(-2f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(6f)
            horizontalLineToRelative(2f)
            close()
            moveTo(7f, 9f)
            verticalLineToRelative(2f)
            horizontalLineTo(3f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(4f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(2f)
            verticalLineTo(9f)
            horizontalLineTo(7f)
            close()
            moveTo(21f, 13f)
            verticalLineToRelative(-2f)
            horizontalLineTo(11f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(10f)
            close()
            moveTo(15f, 9f)
            horizontalLineToRelative(2f)
            verticalLineTo(7f)
            horizontalLineToRelative(4f)
            verticalLineTo(5f)
            horizontalLineToRelative(-4f)
            verticalLineTo(3f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(6f)
            close()
        }
    }.build()
}

/** Compact Material shield/info icon vector for the Privacy & About footer folder badge. */
internal val ShieldIcon: ImageVector by lazy {
    ImageVector.Builder("Shield", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 2f)
            lineTo(4f, 5.5f)
            verticalLineToRelative(5.6f)
            curveToRelative(0f, 5.2f, 3.4f, 9.9f, 8f, 11.4f)
            curveToRelative(4.6f, -1.5f, 8f, -6.2f, 8f, -11.4f)
            verticalLineTo(5.5f)
            lineTo(12f, 2f)
            close()
        }
    }.build()
}
