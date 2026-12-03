package com.omar.microscopeviewer.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.fragment.compose.AndroidFragment
import com.omar.microscopeviewer.camera.RecordingState
import com.omar.microscopeviewer.camera.Resolution
import com.omar.microscopeviewer.camera.ResolutionState
import com.omar.microscopeviewer.camera.SourceState
import com.omar.microscopeviewer.camera.UvcPreviewFragment
import com.omar.microscopeviewer.storage.CaptureResult
import com.omar.microscopeviewer.storage.MicroscopeStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phase 1 target per design doc Section 12, steps 1-3: USB detection +
 * permission flow + raw preview render, snapshot capture, freeze frame +
 * pinch zoom/pan (this file). No in-app gallery — deliberately dropped
 * 2026-09-08, since captures already land in MediaStore and show up in the
 * system Gallery/Photos app; a save-path confirmation dialog replaces it.
 *
 * Freeze frame is UI-level only (a static Bitmap grabbed from the
 * TextureView, overlaid on top) — it does NOT pause the underlying UVC
 * stream, since the library exposes no confirmed pause API and touching
 * the open/close lifecycle risks the fragile reconnect behavior from
 * Section 11 item 8. Capturing while frozen saves that overlaid Bitmap
 * directly (WYSIWYG) rather than a fresh live frame.
 *
 * Extends FragmentActivity (not plain ComponentActivity) because
 * UvcPreviewFragment is a real Fragment (the UVC library's base class),
 * embedded below via the official `fragment-compose` AndroidFragment
 * composable.
 */
class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phase 1 MVP requirement (design doc Section 6): screen shouldn't
        // sleep mid-inspection during active bench use.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LiveViewScreen()
                }
            }
        }
    }
}

@Composable
private fun LiveViewScreen() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val runtimePermissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        // Pre-scoped-storage only; declared maxSdkVersion=28 in the
        // manifest, so requesting it above API 28 would be a no-op anyway —
        // skip it there to avoid a pointless entry in the request array.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }.toTypedArray()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        hasCameraPermission = permissions[Manifest.permission.CAMERA] == true
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(runtimePermissions)
        }
    }

    var fragmentRef by remember { mutableStateOf<UvcPreviewFragment?>(null) }
    val idleFlow = remember { MutableStateFlow<SourceState>(SourceState.Idle) }
    val sourceState by (fragmentRef?.state ?: idleFlow).collectAsState()

    LaunchedEffect(fragmentRef) {
        fragmentRef?.start()
    }

    val noResolutionFlow = remember { MutableStateFlow(ResolutionState()) }
    val resolutionState by (fragmentRef?.resolution ?: noResolutionFlow).collectAsState()
    var resolutionMenuExpanded by remember { mutableStateOf(false) }

    var deviceMenuExpanded by remember { mutableStateOf(false) }
    var availableDevices by remember { mutableStateOf<List<UsbDevice>>(emptyList()) }
    // Dialog title to saved path.
    var savedFile by remember { mutableStateOf<Pair<String, String>?>(null) }

    val notRecordingFlow = remember { MutableStateFlow<RecordingState>(RecordingState.Idle) }
    val recordingState by (fragmentRef?.recording ?: notRecordingFlow).collectAsState()
    var recordedSeconds by remember { mutableStateOf(0L) }
    LaunchedEffect(recordingState) {
        val startedAt = (recordingState as? RecordingState.Recording)?.startedAt ?: return@LaunchedEffect
        while (true) {
            recordedSeconds = (SystemClock.elapsedRealtime() - startedAt) / 1000
            delay(250)
        }
    }

    var frozenBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    var isFullscreen by rememberSaveable { mutableStateOf(false) }
    var overlayVisible by remember { mutableStateOf(false) }

    fun setFullscreen(enabled: Boolean) {
        isFullscreen = enabled
        overlayVisible = enabled
        // Pan limits depend on the view size, which is about to change.
        scale = 1f
        offset = Offset.Zero
    }

    val window = (context as Activity).window
    LaunchedEffect(isFullscreen) {
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        if (isFullscreen) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    LaunchedEffect(overlayVisible) {
        if (overlayVisible) {
            delay(4_000)
            overlayVisible = false
        }
    }
    BackHandler(enabled = isFullscreen) { setFullscreen(false) }

    val canCapture = frozenBitmap != null || sourceState is SourceState.Streaming

    fun toggleFreeze() {
        frozenBitmap = when {
            frozenBitmap != null -> null
            // Without video there's only a blank view to freeze.
            sourceState is SourceState.Streaming -> fragmentRef?.currentFrameBitmap()
            else -> null
        }
    }

    fun onCaptured(result: Result<CaptureResult>) {
        result.onSuccess { savedFile = "Snapshot saved" to it.displayPath }
        result.onFailure {
            Toast.makeText(context, "Capture failed: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    val canRecord = recordingState is RecordingState.Recording ||
        (recordingState == RecordingState.Idle && sourceState is SourceState.Streaming)
    val recordLabel = when (recordingState) {
        RecordingState.Idle -> "Record"
        RecordingState.Starting -> "Starting…"
        is RecordingState.Recording -> "Stop ${formatDuration(recordedSeconds)}"
        RecordingState.Saving -> "Saving…"
    }

    fun toggleRecording() {
        if (recordingState is RecordingState.Recording) {
            fragmentRef?.stopRecording()
        } else {
            recordedSeconds = 0
            fragmentRef?.startRecording { result ->
                result.onSuccess { savedFile = "Video saved" to it.displayPath }
                result.onFailure {
                    Toast.makeText(context, "Recording failed: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun takeSnapshot() {
        val frozen = frozenBitmap
        if (frozen == null) {
            fragmentRef?.capture(::onCaptured)
        } else {
            // WYSIWYG: save exactly the frame the user is looking at, not a
            // fresh frame from the still-live stream.
            coroutineScope.launch {
                onCaptured(withContext(Dispatchers.IO) {
                    runCatching { MicroscopeStorage.insertCapture(context.applicationContext, frozen) }
                })
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(if (isFullscreen) 0.dp else 16.dp),
        verticalArrangement = Arrangement.Top
    ) {
        // Hiding the toolbar and button with `if` leaves the preview Box in
        // place, so the camera Fragment isn't recreated.
        if (!isFullscreen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Status: ${sourceState.describe()}", modifier = Modifier.weight(1f))

                TextButton(onClick = ::toggleFreeze) {
                    Text(if (frozenBitmap == null) "Freeze" else "Resume")
                }

                TextButton(
                    onClick = { scale = 1f; offset = Offset.Zero },
                    enabled = scale != 1f || offset != Offset.Zero
                ) {
                    Text("Reset Zoom")
                }

                TextButton(onClick = { setFullscreen(true) }) {
                    Text("Full Screen")
                }

                Box {
                    TextButton(
                        onClick = { resolutionMenuExpanded = true },
                        enabled = resolutionState.available.isNotEmpty() && recordingState == RecordingState.Idle
                    ) {
                        Text(resolutionState.current?.describe() ?: "Resolution")
                    }
                    DropdownMenu(
                        expanded = resolutionMenuExpanded,
                        onDismissRequest = { resolutionMenuExpanded = false }
                    ) {
                        resolutionState.available.forEach { choice ->
                            val selected = choice == resolutionState.current
                            DropdownMenuItem(
                                text = { Text((if (selected) "✓ " else "    ") + choice.describe()) },
                                onClick = {
                                    resolutionMenuExpanded = false
                                    if (!selected) {
                                        // A frozen frame and zoom position belong to the old size.
                                        frozenBitmap = null
                                        scale = 1f
                                        offset = Offset.Zero
                                        fragmentRef?.setResolution(choice)
                                    }
                                }
                            )
                        }
                    }
                }

                Box {
                    TextButton(
                        onClick = {
                            availableDevices = fragmentRef?.availableDevices() ?: emptyList()
                            deviceMenuExpanded = true
                        },
                        enabled = recordingState == RecordingState.Idle
                    ) {
                        Text("Select Camera")
                    }
                    DropdownMenu(
                        expanded = deviceMenuExpanded,
                        onDismissRequest = { deviceMenuExpanded = false }
                    ) {
                        if (availableDevices.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("No UVC devices found") },
                                onClick = { deviceMenuExpanded = false },
                                enabled = false
                            )
                        }
                        availableDevices.forEach { device ->
                            DropdownMenuItem(
                                text = { Text(device.describeLabel()) },
                                onClick = {
                                    fragmentRef?.selectDevice(device)
                                    deviceMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
                .background(if (isFullscreen) Color.Black else Color.Transparent)
                .pointerInput(isFullscreen) {
                    detectTapGestures {
                        if (isFullscreen) overlayVisible = !overlayVisible
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val newScale = (scale * zoom).coerceIn(1f, 5f)
                        // Clamp pan to how far the zoomed content can move
                        // before its edge would show blank space — this
                        // shrinks to zero as newScale -> 1, so panning back
                        // out re-centers automatically instead of leaving
                        // the content stuck wherever it was last panned.
                        val maxOffsetX = size.width * (newScale - 1f) / 2f
                        val maxOffsetY = size.height * (newScale - 1f) / 2f
                        val newOffset = offset + pan
                        scale = newScale
                        offset = Offset(
                            newOffset.x.coerceIn(-maxOffsetX, maxOffsetX),
                            newOffset.y.coerceIn(-maxOffsetY, maxOffsetY)
                        )
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (hasCameraPermission) {
                AndroidFragment<UvcPreviewFragment>(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                    onUpdate = { fragment -> fragmentRef = fragment }
                )
                val frozen = frozenBitmap
                if (frozen != null) {
                    // UI-level freeze overlay — see class doc. Live stream
                    // keeps running underneath, hidden by this static frame.
                    Image(
                        bitmap = frozen.asImageBitmap(),
                        contentDescription = "Frozen frame",
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(text = "Camera permission is required to display the video feed.")
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(onClick = { permissionLauncher.launch(runtimePermissions) }) {
                        Text(text = "Grant Permission")
                    }
                }
            }

            // Stays up in full screen after the buttons hide.
            if (recordingState is RecordingState.Recording) {
                Text(
                    text = "● REC ${formatDuration(recordedSeconds)}",
                    color = Color(0xFFFF5252),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            if (isFullscreen && overlayVisible) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(24.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    val colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                    TextButton(onClick = ::toggleFreeze, colors = colors) {
                        Text(if (frozenBitmap == null) "Freeze" else "Resume")
                    }
                    TextButton(onClick = ::takeSnapshot, enabled = canCapture, colors = colors) {
                        Text("Capture")
                    }
                    TextButton(onClick = ::toggleRecording, enabled = canRecord, colors = colors) {
                        Text(recordLabel)
                    }
                    TextButton(onClick = { setFullscreen(false) }, colors = colors) {
                        Text("Exit Full Screen")
                    }
                }
            }
        }

        if (!isFullscreen) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = ::takeSnapshot, enabled = canCapture, modifier = Modifier.weight(1f)) {
                    Text("Capture")
                }
                Button(
                    onClick = ::toggleRecording,
                    enabled = canRecord,
                    colors = if (recordingState is RecordingState.Recording) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(recordLabel)
                }
            }
        }
    }

    val saved = savedFile
    if (saved != null) {
        AlertDialog(
            onDismissRequest = { savedFile = null },
            confirmButton = {
                TextButton(onClick = { savedFile = null }) { Text("OK") }
            },
            title = { Text(saved.first) },
            text = { Text(saved.second) }
        )
    }
}

private fun formatDuration(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)

private fun Resolution.describe(): String = "$width×$height"

private fun UsbDevice.describeLabel(): String {
    val name = productName?.takeIf { it.isNotBlank() } ?: "USB device"
    return "$name (%04x:%04x)".format(vendorId, productId)
}

private fun SourceState.describe(): String = when (this) {
    SourceState.Idle -> "idle"
    SourceState.AwaitingUsbPermission -> "waiting for USB permission"
    SourceState.Opening -> "opening camera"
    SourceState.Streaming -> "streaming"
    SourceState.NoVideo -> "no video, replug the camera"
    SourceState.Disconnected -> "disconnected"
    is SourceState.Error -> "error: $message"
}
