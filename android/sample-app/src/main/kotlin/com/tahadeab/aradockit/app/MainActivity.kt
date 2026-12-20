package com.tahadeab.aradockit.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.os.LocaleListCompat
import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.app.data.AppReleaseInfo
import com.tahadeab.aradockit.app.data.AppUpdateChecker
import com.tahadeab.aradockit.app.data.InferenceMode
import com.tahadeab.aradockit.app.data.InferenceRouter
import com.tahadeab.aradockit.app.data.ModelDownloadManager
import com.tahadeab.aradockit.app.ui.ExtractScreen
import com.tahadeab.aradockit.app.ui.ModelsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val modelsDir = File(filesDir, "models")
        val downloadManager = ModelDownloadManager(modelsDir)
        val inferenceRouter = InferenceRouter(downloadManager)
        val updateChecker = AppUpdateChecker()

        setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                var tab by remember { mutableIntStateOf(0) }
                var mode by remember { mutableStateOf(InferenceMode.DEMO) }
                var lanUrl by remember { mutableStateOf("http://192.168.1.100:8080") }
                var isLoading by remember { mutableStateOf(false) }
                var result by remember { mutableStateOf<ExtractionResult?>(null) }
                var errorMessage by remember { mutableStateOf<String?>(null) }

                val artifactStates by downloadManager.states.collectAsState()
                var checkingUpdate by remember { mutableStateOf(false) }
                var updateStatus by remember { mutableStateOf<String?>(null) }
                var availableUpdate by remember { mutableStateOf<AppReleaseInfo?>(null) }

                // Non-blocking startup update check (fails silently when offline).
                LaunchedEffect(Unit) {
                    availableUpdate = updateChecker.checkForUpdate(BuildConfig.VERSION_NAME)
                }

                fun runExtraction(imageBytes: ByteArray) {
                    isLoading = true
                    errorMessage = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            inferenceRouter.run(mode = mode, imageBytes = imageBytes, lanServerUrl = lanUrl)
                        }
                        isLoading = false
                        res.onSuccess { result = it }
                        res.onFailure { errorMessage = it.message }
                    }
                }

                val cameraLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.TakePicturePreview(),
                ) { bitmap ->
                    if (bitmap != null) {
                        runExtraction(resizeAndCompress(bitmap))
                    }
                }

                val galleryLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.GetContent(),
                ) { uri: Uri? ->
                    if (uri != null) {
                        scope.launch {
                            val bytes = withContext(Dispatchers.IO) {
                                contentResolver.openInputStream(uri)?.use { stream ->
                                    val bmp = BitmapFactory.decodeStream(stream)
                                    if (bmp != null) resizeAndCompress(bmp) else null
                                }
                            }
                            if (bytes != null) runExtraction(bytes)
                        }
                    }
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(stringResource(R.string.app_name)) },
                            actions = {
                                TextButton(
                                    onClick = {
                                        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
                                        val next = if (current.startsWith("ar")) "en" else "ar"
                                        AppCompatDelegate.setApplicationLocales(
                                            LocaleListCompat.forLanguageTags(next),
                                        )
                                    },
                                ) {
                                    Text(stringResource(R.string.lang_toggle))
                                }
                            },
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = { tab = 0 },
                                icon = { Icon(Icons.Default.DocumentScanner, contentDescription = null) },
                                label = { Text(stringResource(R.string.tab_extract)) },
                            )
                            NavigationBarItem(
                                selected = tab == 1,
                                onClick = { tab = 1 },
                                icon = { Icon(Icons.Default.CloudDownload, contentDescription = null) },
                                label = { Text(stringResource(R.string.tab_models)) },
                            )
                        }
                    },
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
                        if (tab == 0) {
                            ExtractScreen(
                                mode = mode,
                                onModeChange = { mode = it },
                                lanUrl = lanUrl,
                                onLanUrlChange = { lanUrl = it },
                                isLoading = isLoading,
                                result = result,
                                errorMessage = errorMessage,
                                onCaptureCamera = { cameraLauncher.launch(null) },
                                onPickGallery = { galleryLauncher.launch("image/*") },
                                onRunDemo = { runExtraction(byteArrayOf(1, 2, 3)) },
                            )
                        } else {
                            ModelsScreen(
                                artifactStates = artifactStates,
                                storageUsedBytes = downloadManager.totalStorageUsedBytes(),
                                onDownload = { filename -> scope.launch { downloadManager.download(filename) } },
                                onPause = { filename -> downloadManager.pause(filename) },
                                onDelete = { filename -> downloadManager.delete(filename) },
                                checkingUpdate = checkingUpdate,
                                updateStatusMessage = updateStatus,
                                availableUpdate = availableUpdate,
                                onCheckUpdates = {
                                    checkingUpdate = true
                                    scope.launch {
                                        val update = updateChecker.checkForUpdate(BuildConfig.VERSION_NAME)
                                        checkingUpdate = false
                                        if (update != null) {
                                            availableUpdate = update
                                        } else {
                                            updateStatus = getString(R.string.up_to_date)
                                        }
                                    }
                                },
                                onInstallUpdate = { info ->
                                    availableUpdate = null
                                    val apkUrl = info.apkDownloadUrl
                                    if (apkUrl != null) {
                                        scope.launch {
                                            val target = File(cacheDir, "updates/aradockit-${info.tagName}.apk")
                                            val res = updateChecker.downloadApk(apkUrl, target)
                                            res.onSuccess { file ->
                                                val uri = FileProvider.getUriForFile(
                                                    this@MainActivity,
                                                    "${BuildConfig.APPLICATION_ID}.fileprovider",
                                                    file,
                                                )
                                                val install = Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, "application/vnd.android.package-archive")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                startActivity(install)
                                            }.onFailure {
                                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)))
                                            }
                                        }
                                    } else {
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)))
                                    }
                                },
                                onDismissUpdate = { availableUpdate = null },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun resizeAndCompress(bitmap: Bitmap, maxSide: Int = 1536): ByteArray {
        val longest = max(bitmap.width, bitmap.height)
        val scaled = if (longest > maxSide) {
            val ratio = maxSide.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
                (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return out.toByteArray()
    }
}
