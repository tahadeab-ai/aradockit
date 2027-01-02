package com.tahadeab.aradockit.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.os.LocaleListCompat
import androidx.exifinterface.media.ExifInterface
import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.app.data.AppReleaseInfo
import com.tahadeab.aradockit.app.data.AppUpdateChecker
import com.tahadeab.aradockit.app.data.ExtractionInputOwner
import com.tahadeab.aradockit.app.data.HistoryEntry
import com.tahadeab.aradockit.app.data.HistoryRepository
import com.tahadeab.aradockit.app.data.InferenceMode
import com.tahadeab.aradockit.app.data.InferenceRouter
import com.tahadeab.aradockit.app.data.ModelDownloadManager
import com.tahadeab.aradockit.app.data.OnDeviceLlamaRunner
import com.tahadeab.aradockit.app.ui.ExtractScreen
import com.tahadeab.aradockit.app.ui.HistoryScreen
import com.tahadeab.aradockit.app.ui.ModelsScreen
import com.tahadeab.aradockit.app.ui.theme.AraDocKitTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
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
        val onDeviceRunner = OnDeviceLlamaRunner(
            nativeLibDir = File(applicationInfo.nativeLibraryDir),
            modelsDir = modelsDir,
            cacheDir = cacheDir,
        )
        val inferenceRouter = InferenceRouter(downloadManager, onDeviceRunner)
        val historyRepo = HistoryRepository(File(filesDir, "history"))
        val updateChecker = AppUpdateChecker()

        setContent {
            AraDocKitTheme {
                val scope = rememberCoroutineScope()
                var tab by remember { mutableIntStateOf(0) }
                var mode by remember { mutableStateOf(InferenceMode.DEMO) }
                var lanUrl by remember { mutableStateOf("http://192.168.1.100:8080") }
                var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
                var isLoading by remember { mutableStateOf(false) }
                var result by remember { mutableStateOf<ExtractionResult?>(null) }
                var errorMessage by remember { mutableStateOf<String?>(null) }
                var pendingCameraFile by remember { mutableStateOf<File?>(null) }
                val inputOwner = remember { ExtractionInputOwner() }
                var historyEntries by remember { mutableStateOf<List<HistoryEntry>>(historyRepo.listAll()) }
                val availableRamGb = remember { OnDeviceLlamaRunner.getAvailableRamGb(this@MainActivity) }

                val artifactStates by downloadManager.states.collectAsState()
                var checkingUpdate by remember { mutableStateOf(false) }
                var updateStatus by remember { mutableStateOf<String?>(null) }
                var availableUpdate by remember { mutableStateOf<AppReleaseInfo?>(null) }
                var apkDownloadProgress by remember { mutableStateOf<Int?>(null) }
                var downloadedApkPath by remember { mutableStateOf<String?>(null) }

                // Non-blocking startup update check (fails silently when offline).
                LaunchedEffect(Unit) {
                    availableUpdate = updateChecker.checkForUpdate(BuildConfig.VERSION_NAME)
                }

                fun clearExtractionView() {
                    // View state only: never delete or change persisted history.
                    previewBitmap = null
                    result = null
                    errorMessage = null
                }

                fun beginInput(kind: ExtractionInputOwner.Kind): ExtractionInputOwner.Request? {
                    val request = inputOwner.begin(kind, mode, lanUrl) ?: return null
                    clearExtractionView()
                    isLoading = true
                    return request
                }

                fun finishInput(request: ExtractionInputOwner.Request) {
                    if (!inputOwner.finish(request)) return
                    pendingCameraFile = null
                    isLoading = false
                }

                suspend fun runExtraction(request: ExtractionInputOwner.Request, imageBytes: ByteArray) {
                    if (!inputOwner.beginInference(request)) return
                    val res = if (request.mode == InferenceMode.OFFLINE) {
                        runInterruptible(Dispatchers.IO) {
                            inferenceRouter.run(mode = request.mode, imageBytes = imageBytes, lanServerUrl = request.lanUrl)
                        }
                    } else {
                        withContext(Dispatchers.IO) {
                            inferenceRouter.run(mode = request.mode, imageBytes = imageBytes, lanServerUrl = request.lanUrl)
                        }
                    }
                    res.onSuccess { extraction ->
                        withContext(Dispatchers.IO) {
                            historyRepo.save(extraction, imageBytes = if (request.kind == ExtractionInputOwner.Kind.DEMO) null else imageBytes)
                        }
                        historyEntries = historyRepo.listAll()
                        result = extraction
                    }
                    res.onFailure { errorMessage = it.message ?: getString(R.string.generic_error, "extraction") }
                }

                fun decodeAndExtract(
                    request: ExtractionInputOwner.Request,
                    decodeError: String,
                    decode: () -> Pair<Bitmap, ByteArray>?,
                ) {
                    scope.launch {
                        try {
                            val decoded = withContext(Dispatchers.IO) { decode() }
                            if (decoded == null) {
                                errorMessage = getString(R.string.generic_error, decodeError)
                            } else if (inputOwner.decoded(request)) {
                                val (bmp, bytes) = decoded
                                previewBitmap = bmp
                                runExtraction(request, bytes)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            errorMessage = getString(R.string.generic_error, e.message ?: decodeError)
                        } finally {
                            finishInput(request)
                        }
                    }
                }

                fun installApkFile(file: File, fallbackUrl: String) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !packageManager.canRequestPackageInstalls()
                    ) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.install_permission_needed),
                            Toast.LENGTH_LONG,
                        ).show()
                        try {
                            val settingsIntent = Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:$packageName"),
                            )
                            startActivity(settingsIntent)
                        } catch (_: Exception) {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)))
                        }
                        return
                    }
                    try {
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
                    } catch (_: Exception) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)))
                    }
                }

                val takePictureLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.TakePicture(),
                ) { success ->
                    val request = inputOwner.current(ExtractionInputOwner.Phase.CAMERA_RESULT)
                        ?: return@rememberLauncherForActivityResult
                    val file = pendingCameraFile
                    pendingCameraFile = null
                    if (!success) {
                        finishInput(request)
                    } else if (file == null || !file.isFile) {
                        errorMessage = getString(R.string.generic_error, "decode image")
                        finishInput(request)
                    } else if (inputOwner.cameraImageReturned(request)) {
                        decodeAndExtract(request, "decode image") { decodeSafeUprightBitmap(file) }
                    }
                }

                fun launchCameraSafely(request: ExtractionInputOwner.Request) {
                    if (!inputOwner.cameraPermissionGranted(request)) return
                    try {
                        val cameraDir = File(cacheDir, "camera").apply { mkdirs() }
                        val photoFile = File.createTempFile("capture_", ".jpg", cameraDir)
                        pendingCameraFile = photoFile
                        val uri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "${BuildConfig.APPLICATION_ID}.fileprovider",
                            photoFile,
                        )
                        takePictureLauncher.launch(uri)
                    } catch (e: Exception) {
                        errorMessage = getString(R.string.generic_error, e.message ?: "camera")
                        finishInput(request)
                    }
                }

                val cameraPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    val request = inputOwner.current(ExtractionInputOwner.Phase.PERMISSION)
                        ?: return@rememberLauncherForActivityResult
                    if (granted) {
                        launchCameraSafely(request)
                    } else {
                        errorMessage = getString(R.string.camera_permission_denied)
                        finishInput(request)
                    }
                }

                val galleryLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.GetContent(),
                ) { uri: Uri? ->
                    val request = inputOwner.current(ExtractionInputOwner.Phase.GALLERY_RESULT)
                        ?: return@rememberLauncherForActivityResult
                    if (uri == null) {
                        finishInput(request)
                    } else if (inputOwner.galleryImageReturned(request)) {
                        decodeAndExtract(request, "open image") { decodeSafeFromUri(uri) }
                    }
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(999.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.app_version_badge),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            },
                            actions = {
                                TextButton(
                                    enabled = !isLoading,
                                    onClick = {
                                        if (inputOwner.isBusy) return@TextButton
                                        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
                                        val next = if (current.startsWith("ar")) "en" else "ar"
                                        AppCompatDelegate.setApplicationLocales(
                                            LocaleListCompat.forLanguageTags(next),
                                        )
                                    },
                                ) {
                                    Icon(Icons.Rounded.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.lang_toggle), fontWeight = FontWeight.SemiBold)
                                }
                            },
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = { tab = 0 },
                                icon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null) },
                                label = { Text(stringResource(R.string.tab_extract)) },
                            )
                            NavigationBarItem(
                                selected = tab == 1,
                                onClick = { tab = 1 },
                                icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                                label = { Text(stringResource(R.string.tab_history)) },
                            )
                            NavigationBarItem(
                                selected = tab == 2,
                                onClick = { tab = 2 },
                                icon = { Icon(Icons.Rounded.CloudDownload, contentDescription = null) },
                                label = { Text(stringResource(R.string.tab_models)) },
                            )
                        }
                    },
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
                        when (tab) {
                            0 -> ExtractScreen(
                                mode = mode,
                                onModeChange = { requested ->
                                    inputOwner.selectMode(mode, requested) { accepted ->
                                        clearExtractionView()
                                        mode = accepted
                                    }
                                },
                                lanUrl = lanUrl,
                                onLanUrlChange = { if (!inputOwner.isBusy) lanUrl = it },
                                engineAvailable = onDeviceRunner.isEngineAvailable(),
                                availableRamGb = availableRamGb,
                                previewBitmap = previewBitmap,
                                isLoading = isLoading,
                                result = result,
                                errorMessage = errorMessage,
                                onCaptureCamera = {
                                    if (mode == InferenceMode.OFFLINE && !onDeviceRunner.isEngineAvailable())
                                        return@ExtractScreen
                                    val request = beginInput(ExtractionInputOwner.Kind.CAMERA)
                                        ?: return@ExtractScreen
                                    try {
                                        val granted = ContextCompat.checkSelfPermission(
                                            this@MainActivity,
                                            Manifest.permission.CAMERA,
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            launchCameraSafely(request)
                                        } else {
                                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                        }
                                    } catch (e: Exception) {
                                        errorMessage = getString(R.string.generic_error, e.message ?: "camera")
                                        finishInput(request)
                                    }
                                },
                                onPickGallery = {
                                    if (mode == InferenceMode.OFFLINE && !onDeviceRunner.isEngineAvailable())
                                        return@ExtractScreen
                                    val request = beginInput(ExtractionInputOwner.Kind.GALLERY)
                                        ?: return@ExtractScreen
                                    try {
                                        galleryLauncher.launch("image/*")
                                    } catch (e: Exception) {
                                        errorMessage = getString(R.string.generic_error, e.message ?: "gallery")
                                        finishInput(request)
                                    }
                                },
                                onRotateImage = {
                                    if (inputOwner.isBusy) return@ExtractScreen
                                    val current = previewBitmap ?: return@ExtractScreen
                                    val matrix = Matrix().apply { postRotate(90f) }
                                    val rotated = Bitmap.createBitmap(current, 0, 0, current.width, current.height, matrix, true)
                                    previewBitmap = rotated
                                },
                                onRunDemo = {
                                    val request = beginInput(ExtractionInputOwner.Kind.DEMO)
                                        ?: return@ExtractScreen
                                    scope.launch {
                                        try {
                                            runExtraction(request, byteArrayOf(1, 2, 3))
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            errorMessage = getString(R.string.generic_error, e.message ?: "extraction")
                                        } finally {
                                            finishInput(request)
                                        }
                                    }
                                },
                            )
                            1 -> HistoryScreen(
                                entries = historyEntries,
                                onDelete = { id ->
                                    historyRepo.delete(id)
                                    historyEntries = historyRepo.listAll()
                                },
                                onClearAll = {
                                    historyRepo.clearAll()
                                    historyEntries = emptyList()
                                },
                            )
                            else -> ModelsScreen(
                                artifactStates = artifactStates,
                                storageUsedBytes = downloadManager.totalStorageUsedBytes(),
                                onDownload = { filename -> scope.launch { downloadManager.download(filename) } },
                                onPause = { filename -> downloadManager.pause(filename) },
                                onDelete = { filename -> downloadManager.delete(filename) },
                                checkingUpdate = checkingUpdate,
                                updateStatusMessage = updateStatus,
                                availableUpdate = availableUpdate,
                                apkDownloadProgress = apkDownloadProgress,
                                downloadedApkPath = downloadedApkPath,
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
                                        apkDownloadProgress = 0
                                        scope.launch {
                                            val target = File(cacheDir, "updates/aradockit-${info.tagName}.apk")
                                            val res = updateChecker.downloadApk(apkUrl, target) { pct ->
                                                apkDownloadProgress = pct
                                            }
                                            apkDownloadProgress = null
                                            res.onSuccess { file ->
                                                downloadedApkPath = file.absolutePath
                                                installApkFile(file, info.htmlUrl)
                                            }.onFailure {
                                                updateStatus = it.message
                                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)))
                                            }
                                        }
                                    } else {
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)))
                                    }
                                },
                                onInstallDownloadedApk = {
                                    val path = downloadedApkPath ?: return@ModelsScreen
                                    installApkFile(
                                        File(path),
                                        "https://github.com/tahadeab-ai/aradockit/releases/latest",
                                    )
                                },
                                onDismissUpdate = { availableUpdate = null },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun decodeSafeUprightBitmap(file: File, maxSide: Int = 1536): Pair<Bitmap, ByteArray>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val upright = applyExifRotation(raw, file.absolutePath)
        val resized = resizeIfNeeded(upright, maxSide)
        val out = ByteArrayOutputStream()
        resized.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return resized to out.toByteArray()
    }

    private fun decodeSafeFromUri(uri: Uri, maxSide: Int = 1536): Pair<Bitmap, ByteArray>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val raw = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null
        val resized = resizeIfNeeded(raw, maxSide)
        val out = ByteArrayOutputStream()
        resized.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return resized to out.toByteArray()
    }

    private fun computeInSampleSize(width: Int, height: Int, maxSide: Int): Int {
        var sample = 1
        val longest = max(width, height)
        while (longest / (sample * 2) >= maxSide) {
            sample *= 2
        }
        return sample
    }

    private fun applyExifRotation(bitmap: Bitmap, path: String): Bitmap {
        return try {
            val exif = ExifInterface(path)
            val degrees = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (degrees == 0f) {
                bitmap
            } else {
                val matrix = Matrix().apply { postRotate(degrees) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            }
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun resizeIfNeeded(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
            (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
            true,
        )
    }
}
