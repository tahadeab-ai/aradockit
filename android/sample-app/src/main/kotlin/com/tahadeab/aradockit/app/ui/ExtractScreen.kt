package com.tahadeab.aradockit.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.app.R
import com.tahadeab.aradockit.app.data.HistoryRepository
import com.tahadeab.aradockit.app.data.InferenceMode
import com.tahadeab.aradockit.app.data.OnDeviceLlamaRunner
import com.tahadeab.aradockit.app.ui.theme.AmberContainerDark
import com.tahadeab.aradockit.app.ui.theme.AmberContainerLight
import com.tahadeab.aradockit.app.ui.theme.AmberWarning
import com.tahadeab.aradockit.app.ui.theme.EmeraldContainerDark
import com.tahadeab.aradockit.app.ui.theme.EmeraldContainerLight
import com.tahadeab.aradockit.app.ui.theme.EmeraldSuccess
import org.json.JSONObject
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtractScreen(
    mode: InferenceMode,
    onModeChange: (InferenceMode) -> Unit,
    lanUrl: String,
    onLanUrlChange: (String) -> Unit,
    engineAvailable: Boolean,
    availableRamGb: Double,
    previewBitmap: Bitmap?,
    isLoading: Boolean,
    result: ExtractionResult?,
    errorMessage: String?,
    onCaptureCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onRotateImage: () -> Unit,
    onRunDemo: () -> Unit,
) {
    val context = LocalContext.current
    val modes = listOf(
        InferenceMode.DEMO to R.string.mode_demo,
        InferenceMode.LOCAL_LAN to R.string.mode_lan,
        InferenceMode.OFFLINE to R.string.mode_offline,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Balanced full-width segmented mode selector
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            modes.forEachIndexed { index, (itemMode, labelRes) ->
                SegmentedButton(
                    selected = mode == itemMode,
                    onClick = { onModeChange(itemMode) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                    label = { Text(stringResource(labelRes), maxLines = 1) },
                )
            }
        }

        if (mode == InferenceMode.LOCAL_LAN) {
            OutlinedTextField(
                value = lanUrl,
                onValueChange = onLanUrlChange,
                label = { Text(stringResource(R.string.lan_url_label)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (mode == InferenceMode.OFFLINE) {
            if (engineAvailable) {
                val lowRam = availableRamGb > 0.0 && availableRamGb < OnDeviceLlamaRunner.MIN_RECOMMENDED_RAM_GB
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (lowRam) AmberContainerLight else EmeraldContainerLight,
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${stringResource(R.string.engine_ready_chip)} · ${stringResource(R.string.engine_ram_status, availableRamGb)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (lowRam) AmberWarning else EmeraldSuccess,
                        )
                        if (lowRam) {
                            Text(
                                text = stringResource(R.string.engine_low_ram_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = AmberWarning,
                            )
                        }
                    }
                }
            } else {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Text(
                        text = stringResource(R.string.offline_engine_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        // Hero Scan / Preview Card (eliminates empty white void)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(16.dp),
                ),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ) {
            if (previewBitmap != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    OutlinedButton(
                        onClick = onRotateImage,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.padding(bottom = 10.dp),
                    ) {
                        Icon(Icons.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_rotate))
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DocumentScanner,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.scan_hero_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.scan_hero_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (mode == InferenceMode.DEMO) {
                        Spacer(modifier = Modifier.height(2.dp))
                        OutlinedButton(
                            onClick = onRunDemo,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_try_sample))
                        }
                    }
                }
            }
        }

        // Balanced 52.dp Action Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCaptureCamera,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
            ) {
                Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.btn_camera))
            }
            OutlinedButton(
                onClick = onPickGallery,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
            ) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.btn_gallery))
            }
        }

        if (isLoading) {
            Card(
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                    Text(stringResource(R.string.extracting), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        if (errorMessage != null) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        if (result != null) {
            ResultCard(result = result, context = context)
        }
    }
}

@Composable
private fun ResultCard(result: ExtractionResult, context: Context) {
    val isDark = isSystemInDarkTheme()
    val pct = (result.confidence * 100.0).toInt()
    val prettyJson = buildPrettyJson(result)
    val emeraldBg = if (isDark) EmeraldContainerDark else EmeraldContainerLight
    val amberBg = if (isDark) AmberContainerDark else AmberContainerLight

    Card(
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Confidence summary header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = if (result.abstain) amberBg else emeraldBg,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = "${stringResource(R.string.confidence_label)} $pct%",
                        color = if (result.abstain) AmberWarning else EmeraldSuccess,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                Text(
                    text = String.format(Locale.US, "%s · %s · %.0f ms", result.modelVersion, result.backend, result.latencyMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (result.abstain) {
                Surface(
                    color = amberBg,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = AmberWarning,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.abstained_banner),
                            color = AmberWarning,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Per-field rows with compact rounded badges
            result.fieldConfidence.forEach { (field, score) ->
                val value = result.json[field]
                val isAbstained = field in result.abstainedFields || value == null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = field,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (isAbstained) stringResource(R.string.abstained_field) else value.toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isAbstained) FontWeight.Normal else FontWeight.Medium,
                            color = if (isAbstained) AmberWarning else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Surface(
                        color = if (isAbstained) amberBg else emeraldBg,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = if (isAbstained) "null" else "${(score * 100.0).toInt()}%",
                            color = if (isAbstained) AmberWarning else EmeraldSuccess,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        try {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("aradockit-json", prettyJson))
                            Toast.makeText(context, context.getString(R.string.copied_toast), Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.generic_error, e.message ?: "copy"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_copy_json))
                }
                Button(
                    onClick = {
                        try {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_TEXT, prettyJson)
                            }
                            context.startActivity(Intent.createChooser(share, null))
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.generic_error, e.message ?: "share"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_share_json))
                }
                OutlinedButton(
                    onClick = {
                        try {
                            val csv = HistoryRepository.toCsv(result)
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/csv"
                                putExtra(Intent.EXTRA_TEXT, csv)
                            }
                            context.startActivity(Intent.createChooser(share, null))
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.generic_error, e.message ?: "csv"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.btn_share_csv))
                }
            }
        }
    }
}

private fun buildPrettyJson(result: ExtractionResult): String {
    val root = JSONObject()
    root.put("confidence", result.confidence)
    root.put("abstain", result.abstain)
    root.put("schema_valid", result.schemaValid)
    root.put("model_version", result.modelVersion)
    root.put("backend", result.backend)
    val fields = JSONObject()
    result.json.forEach { (k, v) -> fields.put(k, v ?: JSONObject.NULL) }
    root.put("json", fields)
    return root.toString(2)
}
