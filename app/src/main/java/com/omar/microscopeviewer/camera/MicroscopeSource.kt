package com.omar.microscopeviewer.camera

import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import com.omar.microscopeviewer.storage.CaptureResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over the physical microscope feed (design doc Section 7): UI
 * and capture code depend only on this, not on the concrete UVC library, so
 * the implementation can be swapped (e.g. a future Camera2 external-camera
 * path) without touching them.
 *
 * The concrete implementation, [UvcPreviewFragment], is a Fragment (the
 * UVC library's own base class) rather than a plain object — Compose embeds
 * it directly via `androidx.fragment.compose.AndroidFragment`, so this
 * interface only needs to expose state, not a preview View.
 */
sealed interface SourceState {
    data object Idle : SourceState
    data object AwaitingUsbPermission : SourceState
    data object Opening : SourceState
    data object Streaming : SourceState
    /** The camera is open, but no frames are arriving. */
    data object NoVideo : SourceState
    data object Disconnected : SourceState
    data class Error(val message: String) : SourceState
}

data class Resolution(val width: Int, val height: Int)

/** Empty/null while no camera is open. [available] is what the camera itself reports. */
data class ResolutionState(
    val current: Resolution? = null,
    val available: List<Resolution> = emptyList()
)

sealed interface RecordingState {
    data object Idle : RecordingState
    /** Asked to record; the first encoded frame hasn't been written yet. */
    data object Starting : RecordingState
    /** [startedAt] is on the `SystemClock.elapsedRealtime()` clock. */
    data class Recording(val startedAt: Long) : RecordingState
    data object Saving : RecordingState
}

interface MicroscopeSource {
    val state: StateFlow<SourceState>

    val resolution: StateFlow<ResolutionState>

    val recording: StateFlow<RecordingState>

    /**
     * Records the live feed to an MP4: full frame at the current resolution,
     * no audio. Ends on [stopRecording], or by itself if the camera goes away.
     * [onFinished] is called once, on the main thread, with the saved file or
     * the failure. Ignored while a recording is already in progress.
     */
    fun startRecording(onFinished: (Result<CaptureResult>) -> Unit)

    fun stopRecording()

    /**
     * Restarts the stream at [resolution]. Ignored unless a camera is open,
     * and while recording.
     * The choice is remembered for this camera once it has streamed for a while.
     */
    fun setResolution(resolution: Resolution)

    /**
     * Applies a changed default resolution: forgets the sizes picked per
     * camera, and restarts an open camera at the new default.
     */
    fun applyDefaultResolution()

    /** Begins USB detection/permission handling and opens the camera once ready. */
    fun start()

    /** Stops streaming and releases the camera session. Safe to call repeatedly. */
    fun stop()

    /** UVC devices currently attached, for a manual device-picker UI. */
    fun availableDevices(): List<UsbDevice>

    /**
     * Manually select a device instead of relying on auto-detection, and
     * immediately (re)request permission/open it — also serves as a manual
     * retry when auto-recovery hasn't kicked in (see design doc Section 11
     * item 8).
     */
    fun selectDevice(device: UsbDevice)

    /**
     * Captures the current frame as a full-frame JPEG and saves it via
     * [com.omar.microscopeviewer.storage.MicroscopeStorage]. [onResult]
     * is called on the main thread with the save result (path + filename),
     * or the failure. No-op-ish failure if not currently streaming.
     */
    fun capture(onResult: (Result<CaptureResult>) -> Unit)

    /**
     * Grabs whatever is currently displayed as a static Bitmap, for a
     * UI-level freeze-frame (design doc Section 6/12 step 3) — this does
     * NOT pause the underlying UVC stream (no confirmed library API for
     * that), it's purely a rendered snapshot overlaid on top of the still-
     * live preview. Sized to the video resolution, not the on-screen view.
     * Null if nothing has been rendered yet.
     */
    fun currentFrameBitmap(): Bitmap?

    /**
     * Brightness/contrast controls (design doc Section 11 item 1): these
     * are the confirmed-available manual controls on `CameraFragment` —
     * there is no confirmed exposure or white-balance API despite the
     * design doc's original "exposure/white-balance controls" wording.
     * Range is a guess (0-255, a common 8-bit UVC convention) until
     * verified against real hardware — get*() returns null if unsupported
     * or not yet queryable (camera not open).
     */
    fun getBrightnessLevel(): Int?
    fun setBrightnessLevel(value: Int)
    fun getContrastLevel(): Int?
    fun setContrastLevel(value: Int)
}
