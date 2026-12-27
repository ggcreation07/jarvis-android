package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shilex.android.update.UpdatePhase
import app.shilex.android.update.UpdateUiState

/** Crisp upward arrow icon used in the Home screen top bar for checking/opening updates. */
private val UpdateUpArrowIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "UpdateUpArrow",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.4f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 19f)
            lineTo(12f, 5f)
            moveTo(6f, 11f)
            lineTo(12f, 5f)
            lineTo(18f, 11f)
        }
    }.build()
}

/** 48.dp Home header arrow button with dot badge on update available and spinner while busy. */
@Composable
fun UpdateArrowButton(
    hasUpdate: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val desc = when {
        hasUpdate -> "Update available — tap to update"
        busy -> "Checking or downloading update"
        else -> "Check for updates"
    }
    IconButton(
        onClick = onClick,
        modifier = modifier
            .testTag("home_update_arrow_button")
            .semantics { contentDescription = desc },
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = Accent,
                )
            } else {
                Icon(
                    imageVector = UpdateUpArrowIcon,
                    contentDescription = null,
                    tint = if (hasUpdate) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (hasUpdate && !busy) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Accent),
                )
            }
        }
    }
}

/**
 * Dismissible GitHub OTA update popup shown automatically when a higher versionCode is found or
 * when the user taps the Home arrow. Clicking anywhere outside the Update/Retry button (or
 * pressing Later / Back) hides the popup while keeping any active download alive.
 */
@Composable
fun HomeUpdatePopup(
    updateState: UpdateUiState,
    assistantName: String,
    onUpdateClick: () -> Unit,
    onRetryCheck: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenAppInfo: () -> Unit = {},
    onOpenRelease: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    BackHandler(enabled = updateState.popupVisible, onBack = onDismiss)

    AnimatedVisibility(
        visible = updateState.popupVisible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .testTag("update_popup_backdrop")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = updateState.popupVisible,
                enter = scaleIn(initialScale = 0.94f) + fadeIn(),
                exit = scaleOut(targetScale = 0.94f) + fadeOut(),
            ) {
                val shape = RoundedCornerShape(22.dp)
                val isMandatory = updateState.release?.mandatoryUpdate == true
                val title = when (updateState.phase) {
                    UpdatePhase.Available -> if (isMandatory) "Mandatory update available" else "Update available"
                    UpdatePhase.Downloading -> "Downloading update"
                    UpdatePhase.Installing -> "Starting installer"
                    UpdatePhase.ReadyToInstall -> "Ready to install"
                    UpdatePhase.NeedsInstallPermission -> "Allow app install"
                    UpdatePhase.Checking -> "Checking updates"
                    UpdatePhase.UpToDate -> "Latest Version Installed"
                    UpdatePhase.MissingSource -> "Update source missing"
                    UpdatePhase.Error -> "Update error"
                    UpdatePhase.Idle -> "$assistantName updates"
                }
                Column(
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .fillMaxWidth()
                        .widthIn(max = 380.dp)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
                        .border(
                            width = 1.dp,
                            color = if (updateState.hasUpdateBadge) Accent.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant,
                            shape = shape,
                        )
                        .testTag("update_popup_card")
                        // Tapping anywhere on the popup outside the Update button dismisses it too.
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        )
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(
                                    if (updateState.hasUpdateBadge) Accent.copy(alpha = 0.16f)
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (updateState.isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Accent,
                                )
                            } else {
                                Icon(
                                    imageVector = UpdateUpArrowIcon,
                                    contentDescription = null,
                                    tint = if (updateState.hasUpdateBadge) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val rel = updateState.release
                            if (rel != null) {
                                val buildPart = if (rel.versionCode > 0L) " (build ${rel.versionCode})" else ""
                                Text(
                                    text = "v${updateState.currentVersionName} → v${rel.versionName}$buildPart",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Accent,
                                )
                            } else if (updateState.currentVersionName.isNotBlank()) {
                                Text(
                                    text = "v${updateState.currentVersionName} (build ${updateState.currentVersionCode})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Muted,
                                )
                            }
                        }
                    }

                    if (updateState.message.isNotBlank()) {
                        Text(
                            text = updateState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (updateState.phase == UpdatePhase.Error) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = if (updateState.certMismatch) 8 else 5,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (updateState.canCancelDownload) {
                        LinearProgressIndicator(
                            progress = { (updateState.progressPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().testTag("update_popup_progress"),
                            color = Accent,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onCancelDownload,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("cancel_update_download_button"),
                            ) {
                                Text(
                                    "Cancel",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_popup_hide_button"),
                            ) {
                                Text("Hide", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }

                    val actionLabel = updateState.actionLabel
                    if (actionLabel != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_popup_later_button"),
                            ) {
                                Text("Later", style = MaterialTheme.typography.titleSmall)
                            }
                            Button(
                                onClick = onUpdateClick,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_popup_action_button"),
                            ) {
                                Text(actionLabel, style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    } else if (updateState.phase == UpdatePhase.Error && updateState.certMismatch) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onOpenAppInfo,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("update_popup_app_info_button"),
                                ) {
                                    Text("App Info", style = MaterialTheme.typography.titleSmall)
                                }
                                Button(
                                    onClick = onOpenRelease,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .heightIn(min = 48.dp)
                                        .testTag("update_popup_open_release_button"),
                                ) {
                                    Text("Get APK", style = MaterialTheme.typography.titleSmall)
                                }
                            }
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("update_popup_later_button"),
                            ) {
                                Text("Later", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    } else if (updateState.phase == UpdatePhase.Error) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_popup_later_button"),
                            ) {
                                Text("Later", style = MaterialTheme.typography.titleSmall)
                            }
                            Button(
                                onClick = onRetryCheck,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_popup_retry_button"),
                            ) {
                                Text("Retry", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    } else if (!updateState.isBusy) {
                        Text(
                            text = "Tap anywhere to close",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                }
            }
        }
    }
}
