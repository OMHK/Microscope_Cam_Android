package com.omar.microscopeviewer.camera

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.jiangdg.ausbc.MultiCameraClient
import com.jiangdg.ausbc.base.CameraFragment
import com.jiangdg.ausbc.callback.ICameraStateCallBack
import com.jiangdg.ausbc.callback.ICaptureCallBack
import com.jiangdg.ausbc.callback.IPreviewDataCallBack
import com.jiangdg.ausbc.encode.AbstractProcessor
import com.jiangdg.ausbc.camera.bean.CameraRequest
import com.jiangdg.ausbc.render.env.RotateType
import com.jiangdg.ausbc.widget.AspectRatioTextureView
import com.jiangdg.ausbc.widget.IAspectRatio
import androidx.lifecycle.lifecycleScope
import com.omar.microscopeviewer.storage.CaptureResult
import com.omar.microscopeviewer.settings.SettingsStore
import com.omar.microscopeviewer.storage.MicroscopeStorage
import com.omar.microscopeviewer.usb.UsbDeviceMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Date
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * [MicroscopeSource] backed by `ernestp/AndroidUSBCamera` (libausbc), whose
 * confirmed-current (v3.6.0) public entry point is the abstract
 * `com.jiangdg.ausbc.base.CameraFragment` — a real Android Fragment, not a
 * plain class, hence this is one too. Embedded into the Compose tree via
 * `androidx.fragment.compose.AndroidFragment` in [com.omar.microscopeviewer.ui.MainActivity]
 * (the officially supported Fragment-in-Compose interop, `fragment-compose`
 * 1.9.0) rather than manual `FragmentContainerView` plumbing.
 *
 * USB device selection is delegated to [UsbDeviceMonitor]'s interface-class
 * scan (see that file) rather than the library's own device enumeration —
 * keeps "which device is the microscope" decided in one place, matching the
 * `usb` module boundary from design doc Section 7.
 */
class UvcPreviewFragment : CameraFragment(), MicroscopeSource {

    private val usbMonitor: UsbDeviceMonitor by lazy { UsbDeviceMonitor(requireContext().applicationContext) }
    private lateinit var previewView: AspectRatioTextureView
    private lateinit var rootContainer: FrameLayout

    // Non-null = the user explicitly chose this one via the device picker
    // this session (MainActivity).
    private var selectedDevice: UsbDevice? = null

    private val settings: SettingsStore by lazy { SettingsStore.get(requireContext()) }

    // Priority: explicit pick this session > the camera chosen in the
    // settings > last device that streamed > first attached camera.
    private fun targetDevice(): UsbDevice? =
        selectedDevice ?: launchDevice() ?: usbMonitor.trustedDevice() ?: usbMonitor.currentUvcDevice()

    private fun launchDevice(): UsbDevice? {
        val choice = settings.current.launchCamera ?: return null
        return usbMonitor.listUvcDevices().firstOrNull {
            it.vendorId == choice.vendorId && it.productId == choice.productId
        }
    }

    private val _state = MutableStateFlow<SourceState>(SourceState.Idle)
    override val state: StateFlow<SourceState> = _state.asStateFlow()

    override fun getRootView(inflater: LayoutInflater, container: ViewGroup?): View {
        previewView = AspectRatioTextureView(requireContext()).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        rootContainer = FrameLayout(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(previewView)
        }
        return rootContainer
    }

    override fun initView() {
        super.initView()
        if (::previewView.isInitialized && previewView.isAvailable) {
            registerMultiCamera()
        }
    }

    override fun getCameraView(): IAspectRatio = previewView

    override fun getCameraViewContainer(): ViewGroup = rootContainer

    private val resolutionStore: ResolutionStore by lazy { ResolutionStore(requireContext().applicationContext) }

    // Picked from the menu but not yet proven to stream, keyed by camera.
    // Kept in memory only until then, so a resolution that crashes the app
    // isn't what the next launch opens with.
    private val unsavedResolutions = mutableMapOf<String, Resolution>()

    private val _resolution = MutableStateFlow(ResolutionState())
    override val resolution: StateFlow<ResolutionState> = _resolution.asStateFlow()

    private fun preferredResolution(device: UsbDevice): Resolution =
        unsavedResolutions[resolutionStore.keyFor(device)]
            ?: resolutionStore.load(device)
            ?: settings.current.defaultResolution.size
            ?: highestMjpegResolution(requireContext().applicationContext, device)
            ?: FALLBACK_RESOLUTION

    override fun applyDefaultResolution() {
        if (_recording.value != RecordingState.Idle) return
        resolutionStore.clear()
        unsavedResolutions.clear()
        val available = _resolution.value.available
        val wanted = settings.current.defaultResolution.size
            // The list is sorted largest first.
            ?: available.firstOrNull()
            ?: return
        // A camera without that exact size gets the closest in area.
        val target = available.minByOrNull { abs(it.width * it.height - wanted.width * wanted.height) }
            ?: return
        setResolution(target)
    }

    // Called by the library on each connect, after it has set the current
    // camera. A size the camera doesn't offer is replaced with the nearest
    // one by the library itself.
    override fun getCameraRequest(): CameraRequest {
        val size = getCurrentCamera()?.getUsbDevice()?.let(::preferredResolution) ?: FALLBACK_RESOLUTION
        return CameraRequest.Builder()
            .setPreviewWidth(size.width)
            .setPreviewHeight(size.height)
            .setRenderMode(CameraRequest.RenderMode.NORMAL)
            .setDefaultRotateType(RotateType.ANGLE_0)
            // Silent video. With an audio source, a recording doesn't start
            // until audio arrives too.
            .setAudioSource(CameraRequest.AudioSource.NONE)
            .setPreviewFormat(CameraRequest.PreviewFormat.FORMAT_MJPEG)
            .setAspectRatioShow(true)
            .create()
    }

    override fun setResolution(resolution: Resolution) {
        if (_recording.value != RecordingState.Idle) return
        // `current` is only set while a camera is open, with or without video.
        val current = _resolution.value.current ?: return
        if (resolution == current) return
        val device = getCurrentCamera()?.getUsbDevice() ?: return
        unsavedResolutions[resolutionStore.keyFor(device)] = resolution
        _state.value = SourceState.Opening
        // Closes the camera and reopens it about a second later.
        updateResolution(resolution.width, resolution.height)
        restartWatchdog()
    }

    override fun getDefaultCamera(): UsbDevice? = targetDevice()

    override fun onCameraState(
        self: MultiCameraClient.ICamera,
        code: ICameraStateCallBack.State,
        msg: String?
    ) {
        if (code != ICameraStateCallBack.State.OPENED) {
            videoJob?.cancel()
            _resolution.value = ResolutionState()
        }
        if (code == ICameraStateCallBack.State.ERROR) {
            // Don't retry with a pick that just failed.
            unsavedResolutions.remove(resolutionStore.keyFor(self.getUsbDevice()))
        }
        _state.value = when (code) {
            ICameraStateCallBack.State.OPENED -> {
                val opened = self.getCameraRequest()?.let { Resolution(it.previewWidth, it.previewHeight) }
                _resolution.value = ResolutionState(
                    current = opened,
                    available = self.getAllPreviewSizes()
                        .map { Resolution(it.width, it.height) }
                        .distinct()
                        .sortedByDescending { it.width * it.height }
                )
                frameCount = 0
                lastFrameAt = 0L
                self.addPreviewDataCallBack(frameListener)
                watchVideo(self.getUsbDevice(), opened)
                // Streaming is only reported once frames arrive.
                SourceState.Opening
            }
            // CLOSED fires both for a genuine detach AND for a failed
            // open (confirmed on real hardware: a fast power-cycle can
            // return an empty UVC format list, which the library treats
            // as a disconnect rather than an error). Distinguish by
            // whether the device is still physically present, so the
            // watchdog below knows whether there's anything to retry.
            ICameraStateCallBack.State.CLOSED ->
                if (usbMonitor.currentUvcDevice() != null) SourceState.Idle else SourceState.Disconnected
            ICameraStateCallBack.State.ERROR -> SourceState.Error(msg ?: "unknown camera error")
        }
    }

    // Every camera object the library has made, by USB device id.
    private val cameras = mutableMapOf<Int, MultiCameraClient.ICamera>()

    override fun generateCamera(ctx: Context, device: UsbDevice): MultiCameraClient.ICamera =
        super.generateCamera(ctx, device).also { cameras[device.deviceId] = it }

    // The library forgets an unplugged camera without closing it. Its preview
    // thread then keeps hold of the screen surface, so the next camera's
    // frames arrive but can't be drawn: a frozen picture.
    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                ?: return
            if (selectedDevice?.deviceId == device.deviceId) selectedDevice = null
            val camera = cameras.remove(device.deviceId) ?: return
            camera.closeCamera()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Left behind if the process died mid-recording; unplayable.
        requireContext().cacheDir.listFiles { file -> file.name.startsWith(RECORDING_PREFIX) }
            ?.forEach { it.delete() }
        ContextCompat.registerReceiver(
            requireContext(),
            detachReceiver,
            IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onDestroy() {
        requireContext().unregisterReceiver(detachReceiver)
        super.onDestroy()
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        if (usbMonitor.currentUvcDevice() == null) {
            _state.value = SourceState.Disconnected
        }
    }

    private var permissionWatchdog: Job? = null

    // Runs for as long as a camera is open.
    private var videoJob: Job? = null

    // Written on the library's frame thread.
    @Volatile private var frameCount = 0
    @Volatile private var lastFrameAt = 0L

    // Used only on the library's frame thread.
    private val frameFlip = FrameFlip()

    // Frames are the only proof of video: the library reports OPENED before
    // any arrive, and also when none ever will. Only called for frames that
    // match the requested size.
    private val frameListener = object : IPreviewDataCallBack {
        override fun onPreviewData(data: ByteArray?, width: Int, height: Int, format: IPreviewDataCallBack.DataFormat) {
            // The library hands this same array on to snapshots and the
            // video encoder, so flipping it here covers both. The screen is
            // flipped separately, as a view transform.
            val now = settings.current
            if (data != null && format == IPreviewDataCallBack.DataFormat.NV21 && (now.mirror || now.upsideDown)) {
                frameFlip.apply(data, width, height, now.mirror, now.upsideDown)
            }
            lastFrameAt = SystemClock.elapsedRealtime()
            frameCount++
        }
    }

    private fun watchVideo(device: UsbDevice, opened: Resolution?) {
        videoJob?.cancel()
        videoJob = lifecycleScope.launch {
            val openedAt = SystemClock.elapsedRealtime()
            var flowingSince: Long? = null
            var proven = false
            while (isActive) {
                delay(VIDEO_CHECK_MS)
                val now = SystemClock.elapsedRealtime()
                // Several frames, not one: the library keeps the last few
                // for snapshots, and they must all be from this resolution.
                if (frameCount >= MIN_FRAMES && now - lastFrameAt < STALL_MS) {
                    _state.value = SourceState.Streaming
                    val since = flowingSince ?: now.also { flowingSince = it }
                    // The only place trust and a picked resolution are saved,
                    // and only after sustained video: a saved camera or size
                    // that crashes or shows nothing would be reopened on
                    // every launch.
                    if (!proven && now - since >= TRUST_AFTER_MS) {
                        proven = true
                        usbMonitor.markTrusted(device)
                        val wasPicked = unsavedResolutions.remove(resolutionStore.keyFor(device)) != null
                        if (wasPicked && opened != null) resolutionStore.save(device, opened)
                    }
                } else if (now - maxOf(openedAt, lastFrameAt) >= STALL_MS) {
                    flowingSince = null
                    _state.value = SourceState.NoVideo
                }
            }
        }
    }

    // Confirmed-real bugs (design doc Section 11 item 8), both covered by
    // the same retry: (a) a reconnect can change the M13's USB bus path,
    // and libausbc's internal USBMonitor polls hasPermission() against a
    // stale device reference forever without re-requesting — stuck in
    // Opening permanently; (b) a fast power-cycle can return an empty
    // format list, which the library treats as CLOSED (not ERROR) — see
    // onCameraState above — leaving us stuck in Idle with the device still
    // attached and nothing retrying.
    //
    // IMPORTANT: restartWatchdog() must be called on every explicit fresh
    // attempt (start()/selectDevice()), not just once — otherwise this
    // loop's independent timing can fire mid-attempt and interrupt a
    // legitimately slow-but-succeeding open (real UVC re-enumeration after
    // a power cycle can take a few seconds), forcing a reset-and-restart
    // that makes it look stuck rather than just slow. Confirmed on real
    // hardware: without the restart-per-attempt fix, "power off then on
    // then re-select" took far longer than a bare open should.
    private fun restartWatchdog() {
        permissionWatchdog?.cancel()
        permissionWatchdog = lifecycleScope.launch {
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                // Never re-request a camera that is already open.
                if (videoJob?.isActive == true) continue
                // Disconnected too: the app can start with nothing plugged in,
                // and a camera plugged in later must still be picked up.
                val state = _state.value
                if (state is SourceState.Opening || state is SourceState.Idle || state is SourceState.Disconnected) {
                    targetDevice()?.let { requestPermission(it) }
                }
            }
        }
    }

    override fun start() {
        if (_state.value !is SourceState.Streaming) {
            // With nothing plugged in there is nothing to open.
            _state.value =
                if (usbMonitor.currentUvcDevice() == null) SourceState.Disconnected else SourceState.Opening
        }
        restartWatchdog()
    }

    override fun stop() {
        permissionWatchdog?.cancel()
        permissionWatchdog = null
        videoJob?.cancel()
        _state.value = SourceState.Idle
    }

    override fun availableDevices(): List<UsbDevice> = usbMonitor.listUvcDevices()

    override fun selectDevice(device: UsbDevice) {
        selectedDevice = device
        _state.value = SourceState.Opening
        requestPermission(device)
        restartWatchdog()
    }

    private val _recording = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val recording: StateFlow<RecordingState> = _recording.asStateFlow()

    private class VideoSession(
        val appContext: Context,
        val file: File,
        val startedOn: Date,
        val onFinished: (Result<CaptureResult>) -> Unit
    ) {
        // Set once the library has reported how the file ended.
        var ended = false
    }

    // Main thread only. The library's callbacks and the timeouts go through
    // this handler rather than lifecycleScope: closing the app also ends a
    // recording, and the file still has to be saved then.
    private val mainHandler = Handler(Looper.getMainLooper())
    private var videoSession: VideoSession? = null

    override fun startRecording(onFinished: (Result<CaptureResult>) -> Unit) {
        if (videoSession != null) return
        if (_state.value !is SourceState.Streaming) {
            onFinished(Result.failure(IllegalStateException("Not streaming — nothing to record")))
            return
        }
        val appContext = requireContext().applicationContext
        // The library appends ".mp4" to the path it's given.
        val basePath = File(appContext.cacheDir, "$RECORDING_PREFIX${System.currentTimeMillis()}").absolutePath
        val session = VideoSession(appContext, File("$basePath.mp4"), Date(), onFinished)
        videoSession = session
        _recording.value = RecordingState.Starting
        applyVideoQuality()
        captureVideoStart(object : ICaptureCallBack {
            override fun onBegin() {
                mainHandler.post {
                    if (videoSession === session && _recording.value == RecordingState.Starting) {
                        _recording.value = RecordingState.Recording(SystemClock.elapsedRealtime())
                    }
                }
            }

            override fun onError(error: String?) {
                mainHandler.post { failRecording(session, error ?: "recording failed") }
            }

            // Also called when the camera closes mid-recording.
            override fun onComplete(path: String?) {
                mainHandler.post { saveRecording(session) }
            }
        }, basePath)
        mainHandler.postDelayed({
            if (videoSession === session && _recording.value == RecordingState.Starting) {
                captureVideoStop()
                failRecording(session, "the recorder didn't start")
            }
        }, RECORD_START_TIMEOUT_MS)
    }

    // The library has no public way to set the bit rate, only the encoder it
    // keeps to itself does. If a library change hides that, recordings simply
    // stay at the library's own rate.
    private fun applyVideoQuality() {
        val size = _resolution.value.current ?: return
        val camera = getCurrentCamera() ?: return
        val bitRate = (libraryBitRate(size) * settings.current.videoQuality.bitRateScale).toInt()
        runCatching {
            val field = MultiCameraClient.ICamera::class.java.getDeclaredField("mVideoProcess")
            field.isAccessible = true
            (field.get(camera) as? AbstractProcessor)?.updateBitRate(bitRate)
        }.onFailure { Log.w(TAG, "Couldn't set the video quality", it) }
    }

    // The same sum as H264EncodeProcessor's own default.
    private fun libraryBitRate(size: Resolution): Float {
        val base = size.width * size.height * 20 * 3 * 0.07f
        val longSide = maxOf(size.width, size.height)
        return base * when {
            longSide >= 1920 -> 0.75f
            longSide >= 1280 -> 1.2f
            longSide >= 640 -> 1.4f
            else -> 1f
        }
    }

    override fun stopRecording() {
        val session = videoSession ?: return
        if (_recording.value !is RecordingState.Recording) return
        _recording.value = RecordingState.Saving
        captureVideoStop()
        mainHandler.postDelayed({ failRecording(session, "the recorder didn't finish") }, RECORD_STOP_TIMEOUT_MS)
    }

    // The camera keeps running in the background, so a recording would carry
    // on unseen, and be lost if Android then ended the app.
    override fun onStop() {
        val session = videoSession
        if (session != null && _recording.value == RecordingState.Starting) {
            captureVideoStop()
            failRecording(session, "the app was left before recording began")
        } else {
            stopRecording()
        }
        super.onStop()
    }

    private fun failRecording(session: VideoSession, reason: String) {
        if (videoSession !== session || session.ended) return
        session.ended = true
        session.file.delete()
        endSession(session, Result.failure(IOException(reason)))
    }

    private fun saveRecording(session: VideoSession) {
        if (videoSession !== session || session.ended) return
        session.ended = true
        _recording.value = RecordingState.Saving
        thread(name = "save-recording") {
            val result = runCatching {
                MicroscopeStorage.insertVideo(session.appContext, session.file, session.startedOn)
            }
            session.file.delete()
            mainHandler.post { endSession(session, result) }
        }
    }

    private fun endSession(session: VideoSession, result: Result<CaptureResult>) {
        videoSession = null
        _recording.value = RecordingState.Idle
        session.onFinished(result)
    }

    override fun capture(onResult: (Result<CaptureResult>) -> Unit) {
        if (_state.value !is SourceState.Streaming) {
            onResult(Result.failure(IllegalStateException("Not streaming — nothing to capture")))
            return
        }
        // While recording, the encoder rewrites the library's frame buffers in
        // place (swapping the colour bytes), so take the picture off the screen.
        if (videoSession != null) {
            val bitmap = currentFrameBitmap()
            if (bitmap == null) {
                onResult(Result.failure(IllegalStateException("No frame on screen")))
                return
            }
            val appContext = requireContext().applicationContext
            lifecycleScope.launch {
                onResult(withContext(Dispatchers.IO) {
                    runCatching { MicroscopeStorage.insertCapture(appContext, bitmap) }
                })
            }
            return
        }
        val tempFile = File(requireContext().cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        captureImage(object : ICaptureCallBack {
            override fun onBegin() {}

            override fun onError(error: String?) {
                lifecycleScope.launch(Dispatchers.Main) {
                    onResult(Result.failure(java.io.IOException(error ?: "capture failed")))
                }
            }

            override fun onComplete(path: String?) {
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val file = path?.let(::File)?.takeIf { it.exists() } ?: tempFile
                            MicroscopeStorage.insertCapture(requireContext().applicationContext, file)
                        }
                    }
                    onResult(result)
                }
            }
        }, tempFile.absolutePath)
    }

    // Asks for the video's own size: the plain `bitmap` property is the
    // on-screen view size, which would downscale a 1920x1080 frame.
    // The picture is read from before the screen's flip, so apply it here too.
    override fun currentFrameBitmap(): Bitmap? {
        if (!::previewView.isInitialized) return null
        val size = _resolution.value.current
        val bitmap = (if (size == null) previewView.bitmap else previewView.getBitmap(size.width, size.height))
            ?: return null
        val now = settings.current
        if (!now.mirror && !now.upsideDown) return bitmap
        val flip = Matrix().apply { setScale(if (now.mirror) -1f else 1f, if (now.upsideDown) -1f else 1f) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, flip, false)
    }

    // Named *Level, not get/setBrightness — CameraFragment's own methods
    // of that name are final, so this can only call them, not override.
    // Wrapped defensively: unconfirmed whether they throw or just no-op
    // when called before the camera is open.
    override fun getBrightnessLevel(): Int? = runCatching { getBrightness() }.getOrNull()
    override fun setBrightnessLevel(value: Int) { runCatching { setBrightness(value) } }
    override fun getContrastLevel(): Int? = runCatching { getContrast() }.getOrNull()
    override fun setContrastLevel(value: Int) { runCatching { setContrast(value) } }

    private companion object {
        const val TAG = "UvcPreviewFragment"
        const val WATCHDOG_INTERVAL_MS = 8_000L
        const val TRUST_AFTER_MS = 8_000L
        const val VIDEO_CHECK_MS = 500L
        const val STALL_MS = 5_000L
        // More than the library's snapshot queue holds (5).
        const val MIN_FRAMES = 8
        // Only if the camera's own list can't be read.
        val FALLBACK_RESOLUTION = Resolution(1280, 720)
        const val RECORDING_PREFIX = "recording_"
        const val RECORD_START_TIMEOUT_MS = 5_000L
        const val RECORD_STOP_TIMEOUT_MS = 10_000L
    }
}
