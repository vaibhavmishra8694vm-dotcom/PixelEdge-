package com.example.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.PxeIntegrityAuditReport
import com.example.core.graph.PxeProjectHealth
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PxeProjectSummary
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@Composable
internal fun ProjectsIntegritySummaryBar(
    projectCount: Int,
    report: PxeIntegrityAuditReport,
    isAuditing: Boolean,
    onVerifyAndRepair: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasWarning = report.missingSourceCount > 0 || report.corruptDraftCount > 0
    val statusText = when {
        isAuditing -> stringResource(R.string.projects_auditing_label)
        report.corruptDraftCount > 0 -> stringResource(R.string.projects_integrity_corrupt, report.corruptDraftCount)
        report.missingSourceCount > 0 || report.repairedCount > 0 -> stringResource(
            R.string.projects_integrity_issues,
            report.missingSourceCount,
            report.repairedCount
        )
        else -> stringResource(
            R.string.projects_integrity_verified,
            if (report.lastAuditedAtMillis > 0L) report.totalProjects else projectCount
        )
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (hasWarning) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(
            1.dp,
            if (hasWarning) MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("projects_integrity_summary_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (hasWarning) Icons.Rounded.WarningAmber else Icons.Outlined.Verified,
                contentDescription = null,
                tint = if (hasWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = statusText,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onVerifyAndRepair,
                enabled = !isAuditing,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("projects_verify_repair_button")
            ) {
                Text(
                    text = stringResource(R.string.projects_verify_repair_button),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
internal fun PxeProjectSummaryCard(
    summary: PxeProjectSummary,
    health: PxeProjectHealth,
    suggestedCandidate: PhotoAsset?,
    isMostRecentDraft: Boolean,
    formattedDate: String,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRelinkPickedFile: () -> Unit,
    onRelinkSuggested: (PhotoAsset) -> Unit,
    onDelete: () -> Unit
) {
    val isMissingSource = health == PxeProjectHealth.MISSING_SOURCE
    val borderColor = if (isMissingSource || health == PxeProjectHealth.CORRUPT_DRAFT) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pxe_project_card_${summary.draft.photoUri.hashCode()}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = summary.draft.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isMostRecentDraft) {
                            PxeStatusBadge(
                                label = stringResource(R.string.gallery_projects_resume_badge),
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                tag = "projects_resume_latest_pill"
                            )
                        }
                        when (health) {
                            PxeProjectHealth.MISSING_SOURCE -> PxeStatusBadge(
                                label = stringResource(R.string.gallery_project_missing_badge),
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                tag = "pxe_project_missing_badge"
                            )
                            PxeProjectHealth.CORRUPT_DRAFT -> PxeStatusBadge(
                                label = stringResource(R.string.gallery_project_corrupt_badge),
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                tag = "pxe_project_corrupt_badge"
                            )
                            PxeProjectHealth.REPAIRED_DRAFT -> PxeStatusBadge(
                                label = stringResource(R.string.gallery_project_repaired_badge),
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                tag = "pxe_project_repaired_badge"
                            )
                            PxeProjectHealth.HEALTHY -> if (!summary.isInDeviceLibrary) {
                                PxeStatusBadge(
                                    label = stringResource(R.string.gallery_project_external_badge),
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    tag = "pxe_project_saf_badge"
                                )
                            }
                        }
                    }
                    val lookSegment = summary.activeLookName?.let { " • Look: $it" } ?: ""
                    val dims = if (summary.draft.width > 0 && summary.draft.height > 0) {
                        "${summary.draft.width}×${summary.draft.height} • "
                    } else {
                        ""
                    }
                    Text(
                        text = "$dims${summary.editedNodeCount} edited • ${summary.snapshotCount} snap$lookSegment",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$formattedDate • ${summary.draft.formatName}",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.testTag("pxe_project_fav_${summary.draft.photoUri.hashCode()}")
                ) {
                    Icon(
                        imageVector = if (summary.isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = stringResource(
                            if (summary.isFavorite) R.string.gallery_favorite_remove else R.string.gallery_favorite_add
                        ),
                        tint = if (summary.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("pxe_project_delete_${summary.draft.photoUri.hashCode()}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.gallery_projects_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (isMissingSource) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (suggestedCandidate != null) {
                        TextButton(
                            onClick = { onRelinkSuggested(suggestedCandidate) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("pxe_project_relink_suggested_${summary.draft.photoUri.hashCode()}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoFixHigh,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .size(16.dp)
                            )
                            Text(
                                text = stringResource(
                                    R.string.gallery_project_relink_suggested,
                                    suggestedCandidate.displayName
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    TextButton(
                        onClick = onRelinkPickedFile,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("pxe_project_relink_${summary.draft.photoUri.hashCode()}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(16.dp)
                        )
                        Text(text = stringResource(R.string.gallery_project_relink_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun PxeStatusBadge(
    label: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    tag: String
) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = containerColor,
        modifier = Modifier.testTag(tag)
    ) {
        Text(
            text = label,
            style = MonoBadgeStyle,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}
