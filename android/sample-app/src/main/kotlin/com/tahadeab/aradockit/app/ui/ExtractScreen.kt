package com.tahadeab.aradockit.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.app.R
import com.tahadeab.aradockit.app.data.InferenceMode
import org.json.JSONObject

@Composable
fun ExtractScreen(
    mode: InferenceMode,
    onModeChange: (InferenceMode) -> Unit,
    lanUrl: String,
    onLanUrlChange: (String) -> Unit,
    isLoading: Boolean,
    result: ExtractionResult?,
    errorMessage: String?,
    onCaptureCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onRunDemo: () -> Unit,
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Mode selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = mode == InferenceMode.DEMO,
                onClick = { onModeChange(InferenceMode.DEMO) },
                label = { Text(stringResource(R.string.mode_demo)) },
            )
            FilterChip(
                selected = mode == InferenceMode.LOCAL_LAN,
                onClick = { onModeChange(InferenceMode.LOCAL_LAN) },
                label = { Text(stringResource(R.string.mode_lan)) },
            )
            FilterChip(
                selected = mode == InferenceMode.OFFLINE,
                onClick = { onModeChange(InferenceMode.OFFLINE) },
                label = { Text(stringResource(R.string.mode_offline)) },
            )
        }

        if (mode == InferenceMode.LOCAL_LAN) {
            OutlinedTextField(
                value = lanUrl,
                onValueChange = onLanUrlChange,
                label = { Text(stringResource(R.string.lan_url_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (mode == InferenceMode.OFFLINE) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Text(
                    text = stringResource(R.string.offline_engine_notice),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Action buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onCaptureCamera,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.btn_camera))
            }
            OutlinedButton(
                onClick = onPickGallery,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.btn_gallery))
            }
        }

        if (mode == InferenceMode.DEMO) {
            OutlinedButton(
                onClick = onRunDemo,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.btn_run_demo))
            }
        }

        if (isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(strokeWidth = 2.dp)
                Text(stringResource(R.string.extracting))
            }
        }

        if (errorMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        if (result == null && !isLoading && errorMessage == null) {
            Text(
                text = stringResource(R.string.no_result_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (result != null) {
            ResultCard(result = result, context = context)
        }
    }
}

@Composable
private fun ResultCard(result: ExtractionResult, context: Context) {
    val pct = (result.confidence * 100.0).toInt()
    val prettyJson = buildPrettyJson(result)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${stringResource(R.string.confidence_label)}: $pct%",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                AssistChip(
                    onClick = {},
                    label = { Text("${result.modelVersion} · ${result.backend}") },
                )
            }

            if (result.abstain) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3CD)),
                ) {
                    Text(
                        text = stringResource(R.string.abstained_banner),
                        color = Color(0xFF664D03),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            result.fieldConfidence.forEach { (field, score) ->
                val value = result.json[field]
                val isAbstained = field in result.abstainedFields || value == null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(field, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (isAbstained) stringResource(R.string.abstained_field) else value.toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isAbstained) Color(0xFF996600) else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    val badgeColor = if (isAbstained) Color(0xFF996600) else Color(0xFF198754)
                    Text(
                        text = "${(score * 100.0).toInt()}%",
                        color = badgeColor,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("aradockit-json", prettyJson))
                        Toast.makeText(context, context.getString(R.string.copied_toast), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_copy_json))
                }
                Button(
                    onClick = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_TEXT, prettyJson)
                        }
                        context.startActivity(Intent.createChooser(share, null))
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_share_json))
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
