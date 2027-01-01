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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.app.R
import com.tahadeab.aradockit.app.data.HistoryRepository
import com.tahadeab.aradockit.app.data.InferenceMode
import com.tahadeab.aradockit.app.data.OnDeviceLlamaRunner
import org.json.JSONObject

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
    val policy = extractionUiPolicy(
        mode = mode,
        isLoading = isLoading,
        engineAvailable = engineAvailable,
        hasPreview = previewBitmap != null,
        resultBackend = result?.backend,
        hasError = errorMessage != null,
    )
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
        // Wrapping text and full-height selectable rows remain readable on
        // compact screens and at large Arabic/English font scales.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.extract_mode_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Column(Modifier.selectableGroup()) {
                    modes.forEach { (itemMode, labelRes) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = mode == itemMode,
                                    enabled = policy.canChangeMode,
                                    role = Role.RadioButton,
                                    onClick = { onModeChange(itemMode) },
                                )
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(
                                selected = mode == itemMode,
                                onClick = null,
                                enabled = policy.canChangeMode,
                            )
                            Text(
                                stringResource(labelRes),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
                Text(
                    stringResource(
                        when (mode) {
                            InferenceMode.DEMO -> R.string.extract_demo_notice
                            InferenceMode.LOCAL_LAN -> R.string.extract_lan_notice
                            InferenceMode.OFFLINE -> R.string.extract_offline_notice
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (mode == InferenceMode.LOCAL_LAN) {
            OutlinedTextField(
                value = lanUrl,
                onValueChange = onLanUrlChange,
                enabled = policy.canEditLanUrl,
                label = { Text(stringResource(R.string.lan_url_label)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (mode == InferenceMode.OFFLINE) {
            val ram = classifyRamEstimate(availableRamGb, OnDeviceLlamaRunner.MIN_RECOMMENDED_RAM_GB)
            val warning = ram == RamEstimate.LOW
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (warning) MaterialTheme.colorScheme.tertiaryContainer
                        else MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                val contentColor = if (warning) MaterialTheme.colorScheme.onTertiaryContainer
                    else MaterialTheme.colorScheme.onSecondaryContainer
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (engineAvailable) R.string.engine_detected_chip else R.string.offline_engine_notice,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                    )
                    Text(
                        text = if (ram == RamEstimate.UNKNOWN) stringResource(R.string.engine_ram_unknown)
                            else stringResource(R.string.engine_ram_status, availableRamGb),
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor,
                    )
                    if (engineAvailable) {
                        Text(
                            text = stringResource(R.string.engine_detection_limit),
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor,
                        )
                    }
                    if (warning) {
                        Text(
                            text = stringResource(R.string.engine_low_ram_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor,
                        )
                    }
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
            if (policy.showPreview && previewBitmap != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.extract_preview_description),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Text(
                        text = stringResource(R.string.extract_preview_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    OutlinedButton(
                        onClick = onRotateImage,
                        enabled = policy.canRotatePreview,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.padding(bottom = 10.dp).heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_rotate_preview_only))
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
                        text = stringResource(
                            if (policy.showDemoAction) R.string.extract_demo_hero_title
                            else R.string.extract_real_hero_title,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(
                            if (policy.showDemoAction) R.string.extract_demo_hero_subtitle
                            else R.string.extract_real_hero_subtitle,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (policy.showDemoAction) {
                        Spacer(modifier = Modifier.height(2.dp))
                        OutlinedButton(
                            onClick = onRunDemo,
                            enabled = policy.canRunDemo,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_try_sample))
                        }
                    }
                }
            }
        }

        // Demo never accepts a real document: the mock ignores image bytes.
        // Full-width wrapping controls avoid clipping at large font sizes.
        if (policy.showRealInput) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onCaptureCamera,
                    enabled = policy.canCapture,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_camera))
                }
                OutlinedButton(
                    onClick = onPickGallery,
                    enabled = policy.canCapture,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_gallery))
                }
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

        if (result != null && policy.showResult) {
            ResultCard(result = result, context = context)
        } else if (policy.resultFromAnotherMode) {
            Text(
                stringResource(R.string.extract_other_mode_result),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResultCard(result: ExtractionResult, context: Context) {
    val pct = displayConfidencePercent(result.confidence)
    val prettyJson = runCatching { buildPrettyJson(result) }.getOrNull()
    val exportAvailable = prettyJson != null && pct != null
    val neutralBg = MaterialTheme.colorScheme.secondaryContainer
    val neutralFg = MaterialTheme.colorScheme.onSecondaryContainer
    val cautionBg = MaterialTheme.colorScheme.tertiaryContainer
    val cautionFg = MaterialTheme.colorScheme.onTertiaryContainer

    Card(
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.extract_last_result_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    if (result.backend == "mock") R.string.extract_synthetic_result
                    else R.string.extract_real_result_notice,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Keep the confidence and backend metadata on separate lines so
            // neither is squeezed out in Arabic or large-font layouts.
            Surface(
                color = if (result.abstain) cautionBg else neutralBg,
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = if (pct == null) stringResource(R.string.extract_confidence_unknown)
                        else stringResource(R.string.extract_confidence_percent, pct),
                    color = if (result.abstain) cautionFg else neutralFg,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            val latencyText = if (result.latencyMs.isFinite() && result.latencyMs >= 0.0)
                stringResource(R.string.extract_result_latency, result.latencyMs)
            else stringResource(R.string.extract_latency_unknown)
            Text(
                text = stringResource(R.string.extract_result_metadata, result.modelVersion, result.backend, latencyText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = stringResource(
                    if (result.schemaValid) R.string.extract_schema_valid else R.string.extract_schema_invalid,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (result.abstain) {
                Surface(
                    color = cautionBg,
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
                            tint = cautionFg,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.abstained_banner),
                            color = cautionFg,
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
                val fieldPct = displayConfidencePercent(score)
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
                            color = if (isAbstained) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Surface(
                        color = if (isAbstained) cautionBg else neutralBg,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = if (isAbstained) stringResource(R.string.extract_abstain_badge)
                                else if (fieldPct == null) stringResource(R.string.extract_field_confidence_unknown)
                                else stringResource(R.string.extract_field_percent, fieldPct),
                            color = if (isAbstained) cautionFg else neutralFg,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            if (!exportAvailable) {
                Text(
                    stringResource(R.string.extract_export_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val payload = prettyJson ?: return@OutlinedButton
                        try {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("aradockit-json", payload))
                            Toast.makeText(context, context.getString(R.string.copied_toast), Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.generic_error, e.message ?: "copy"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    enabled = exportAvailable,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_copy_json))
                }
                Button(
                    onClick = {
                        val payload = prettyJson ?: return@Button
                        try {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_TEXT, payload)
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
                    enabled = exportAvailable,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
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
                    enabled = exportAvailable,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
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
