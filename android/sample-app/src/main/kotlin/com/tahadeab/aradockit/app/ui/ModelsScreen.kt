package com.tahadeab.aradockit.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tahadeab.aradockit.app.BuildConfig
import com.tahadeab.aradockit.app.R
import com.tahadeab.aradockit.app.data.AppReleaseInfo
import com.tahadeab.aradockit.app.data.ArtifactStatus
import com.tahadeab.aradockit.app.data.ArtifactUiState
import com.tahadeab.aradockit.app.ui.theme.EmeraldContainerDark
import com.tahadeab.aradockit.app.ui.theme.EmeraldContainerLight
import com.tahadeab.aradockit.app.ui.theme.EmeraldSuccess
import java.util.Locale

@Composable
fun ModelsScreen(
    artifactStates: Map<String, ArtifactUiState>,
    storageUsedBytes: Long,
    onDownload: (String) -> Unit,
    onPause: (String) -> Unit,
    onDelete: (String) -> Unit,
    checkingUpdate: Boolean,
    updateStatusMessage: String?,
    availableUpdate: AppReleaseInfo?,
    apkDownloadProgress: Int?,
    downloadedApkPath: String?,
    onCheckUpdates: () -> Unit,
    onInstallUpdate: (AppReleaseInfo) -> Unit,
    onInstallDownloadedApk: () -> Unit,
    onDismissUpdate: () -> Unit,
) {
    val requiredArtifacts = artifactStates.values.filter { it.artifact.role != "lora" }
    val optionalArtifacts = artifactStates.values.filter { it.artifact.role == "lora" }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.models_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.storage_used, formatBytes(storageUsedBytes)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Section 1: Required for Standalone Offline
        Text(
            text = stringResource(R.string.models_section_required),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.models_required_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        requiredArtifacts.forEach { state ->
            ArtifactCard(
                state = state,
                note = null,
                onDownload = onDownload,
                onPause = onPause,
                onDelete = onDelete,
            )
        }

        // Section 2: Advanced / Optional (LoRA)
        if (optionalArtifacts.isNotEmpty()) {
            Text(
                text = stringResource(R.string.models_section_optional),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp),
            )
            optionalArtifacts.forEach { state ->
                ArtifactCard(
                    state = state,
                    note = stringResource(R.string.models_lora_note),
                    onDownload = onDownload,
                    onPause = onPause,
                    onDelete = onDelete,
                )
            }
        }

        // App Updates Card
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.app_update_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = stringResource(R.string.current_version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (updateStatusMessage != null) {
                    Text(updateStatusMessage, style = MaterialTheme.typography.bodySmall)
                }
                if (apkDownloadProgress != null) {
                    Text(
                        text = "${apkDownloadProgress}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    LinearProgressIndicator(
                        progress = { apkDownloadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onCheckUpdates,
                        enabled = !checkingUpdate && apkDownloadProgress == null,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(stringResource(R.string.btn_check_updates))
                    }
                    if (downloadedApkPath != null) {
                        OutlinedButton(
                            onClick = onInstallDownloadedApk,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(stringResource(R.string.btn_install_downloaded))
                        }
                    }
                }
            }
        }
    }

    if (availableUpdate != null) {
        AlertDialog(
            onDismissRequest = onDismissUpdate,
            title = { Text(stringResource(R.string.update_available, availableUpdate.tagName)) },
            text = { Text(availableUpdate.releaseNotes.ifBlank { availableUpdate.htmlUrl }) },
            confirmButton = {
                TextButton(onClick = { onInstallUpdate(availableUpdate) }) {
                    Text(stringResource(R.string.btn_update_now))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissUpdate) {
                    Text(stringResource(R.string.btn_later))
                }
            },
        )
    }
}

@Composable
private fun ArtifactCard(
    state: ArtifactUiState,
    note: String?,
    onDownload: (String) -> Unit,
    onPause: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val emeraldBg = if (isDark) EmeraldContainerDark else EmeraldContainerLight

    Card(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.artifact.filename,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${state.artifact.role} · ${formatBytes(state.artifact.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.status == ArtifactStatus.INSTALLED) {
                    Surface(
                        color = emeraldBg,
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.badge_verified),
                            color = EmeraldSuccess,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val statusText = when (state.status) {
                ArtifactStatus.IDLE -> stringResource(R.string.status_idle)
                ArtifactStatus.DOWNLOADING ->
                    "${stringResource(R.string.status_downloading, state.progressPercent)} (${formatBytes(state.bytesDownloaded)} / ${formatBytes(state.totalBytes)})"
                ArtifactStatus.PAUSED ->
                    "${stringResource(R.string.status_paused, state.progressPercent)} (${formatBytes(state.bytesDownloaded)} / ${formatBytes(state.totalBytes)})"
                ArtifactStatus.VERIFYING -> stringResource(R.string.status_verifying)
                ArtifactStatus.INSTALLED -> stringResource(R.string.status_installed)
                ArtifactStatus.ERROR -> stringResource(R.string.status_error, state.errorMessage ?: "unknown")
            }
            Text(statusText, style = MaterialTheme.typography.bodySmall)

            if (state.status == ArtifactStatus.DOWNLOADING || state.status == ArtifactStatus.PAUSED || state.status == ArtifactStatus.VERIFYING) {
                LinearProgressIndicator(
                    progress = { state.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state.status) {
                    ArtifactStatus.IDLE, ArtifactStatus.ERROR -> {
                        Button(
                            onClick = { onDownload(state.artifact.filename) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_download))
                        }
                    }
                    ArtifactStatus.DOWNLOADING -> {
                        OutlinedButton(
                            onClick = { onPause(state.artifact.filename) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_pause))
                        }
                    }
                    ArtifactStatus.PAUSED -> {
                        Button(
                            onClick = { onDownload(state.artifact.filename) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_resume))
                        }
                        OutlinedButton(
                            onClick = { onDelete(state.artifact.filename) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_delete))
                        }
                    }
                    ArtifactStatus.INSTALLED -> {
                        OutlinedButton(
                            onClick = { onDelete(state.artifact.filename) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_delete))
                        }
                    }
                    ArtifactStatus.VERIFYING -> Unit
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val gib = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gib >= 1.0) return String.format(Locale.US, "%.2f GiB", gib)
    val mib = bytes / (1024.0 * 1024.0)
    return if (mib >= 1.0) String.format(Locale.US, "%.1f MiB", mib) else "$bytes B"
}
