package com.omar.microscopeviewer.settings

import android.content.Context
import android.content.SharedPreferences
import com.omar.microscopeviewer.camera.Resolution
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ThemeChoice(val label: String) {
    System("Follow tablet"),
    Light("Light"),
    Dark("Dark")
}

enum class OverlayStyle(val label: String) {
    Off("Off"),
    Crosshair("Crosshair"),
    Thirds("3×3 grid"),
    FineGrid("Fine grid")
}

/** Coordinates on the grids, so that a spot can be named, such as "C4". */
enum class GridLabels(val label: String) {
    Off("Off"),
    LettersAcross("Letters across, numbers down"),
    NumbersAcross("Numbers across, letters down")
}

enum class OverlayColor(val label: String, val argb: Long) {
    White("White", 0xFFFFFFFF),
    Green("Green", 0xFF00E676),
    Yellow("Yellow", 0xFFFFEA00),
    Red("Red", 0xFFFF1744)
}

/** What a camera opens at when no size has been picked for it. */
enum class DefaultResolution(val label: String, val size: Resolution?) {
    Highest("Highest", null),
    FullHd("1920×1080", Resolution(1920, 1080)),
    Hd("1280×720", Resolution(1280, 720)),
    Vga("640×480", Resolution(640, 480))
}

/** [bitRateScale] multiplies the camera library's own bit rate for the size. */
enum class VideoQuality(val label: String, val bitRateScale: Float) {
    Small("Small files", 0.5f),
    Standard("Standard", 1f),
    High("High", 1.6f)
}

enum class SaveNotice(val label: String) {
    Dialog("Dialog with the path"),
    Brief("Brief message")
}

/** A camera model the user can ask to have opened first. */
data class CameraChoice(val vendorId: Int, val productId: Int, val name: String)

data class AppSettings(
    val theme: ThemeChoice = ThemeChoice.System,
    val overlayStyle: OverlayStyle = OverlayStyle.Off,
    val overlayColor: OverlayColor = OverlayColor.Green,
    val gridLabels: GridLabels = GridLabels.Off,
    val mirror: Boolean = false,
    val upsideDown: Boolean = false,
    val startFullScreen: Boolean = false,
    /** Blank means a folder named for the date. */
    val folderName: String = "",
    val filePrefix: String = "",
    val defaultResolution: DefaultResolution = DefaultResolution.Highest,
    /** Null means whichever camera streamed last. */
    val launchCamera: CameraChoice? = null,
    val videoQuality: VideoQuality = VideoQuality.Standard,
    val saveNotice: SaveNotice = SaveNotice.Dialog,
    val volumeKeys: Boolean = false
)

/** The one copy of the settings, kept in SharedPreferences. */
class SettingsStore private constructor(private val prefs: SharedPreferences) {

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings get() = _settings.value

    fun update(change: (AppSettings) -> AppSettings) {
        _settings.update(change)
        save(_settings.value)
    }

    private fun load(): AppSettings {
        val defaults = AppSettings()
        val vendorId = prefs.getInt("launch_vendor", -1)
        val productId = prefs.getInt("launch_product", -1)
        return AppSettings(
            theme = prefs.enum("theme", defaults.theme),
            overlayStyle = prefs.enum("overlay_style", defaults.overlayStyle),
            overlayColor = prefs.enum("overlay_color", defaults.overlayColor),
            gridLabels = prefs.enum("grid_labels", defaults.gridLabels),
            mirror = prefs.getBoolean("mirror", defaults.mirror),
            upsideDown = prefs.getBoolean("upside_down", defaults.upsideDown),
            startFullScreen = prefs.getBoolean("start_full_screen", defaults.startFullScreen),
            folderName = prefs.getString("folder_name", null) ?: defaults.folderName,
            filePrefix = prefs.getString("file_prefix", null) ?: defaults.filePrefix,
            defaultResolution = prefs.enum("default_resolution", defaults.defaultResolution),
            launchCamera = if (vendorId < 0 || productId < 0) {
                null
            } else {
                CameraChoice(vendorId, productId, prefs.getString("launch_name", null) ?: "USB camera")
            },
            videoQuality = prefs.enum("video_quality", defaults.videoQuality),
            saveNotice = prefs.enum("save_notice", defaults.saveNotice),
            volumeKeys = prefs.getBoolean("volume_keys", defaults.volumeKeys)
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putString("theme", s.theme.name)
            .putString("overlay_style", s.overlayStyle.name)
            .putString("overlay_color", s.overlayColor.name)
            .putString("grid_labels", s.gridLabels.name)
            .putBoolean("mirror", s.mirror)
            .putBoolean("upside_down", s.upsideDown)
            .putBoolean("start_full_screen", s.startFullScreen)
            .putString("folder_name", s.folderName)
            .putString("file_prefix", s.filePrefix)
            .putString("default_resolution", s.defaultResolution.name)
            .putInt("launch_vendor", s.launchCamera?.vendorId ?: -1)
            .putInt("launch_product", s.launchCamera?.productId ?: -1)
            .putString("launch_name", s.launchCamera?.name)
            .putString("video_quality", s.videoQuality.name)
            .putString("save_notice", s.saveNotice.name)
            .putBoolean("volume_keys", s.volumeKeys)
            .apply()
    }

    private inline fun <reified T : Enum<T>> SharedPreferences.enum(key: String, fallback: T): T {
        val name = getString(key, null)
        return enumValues<T>().firstOrNull { it.name == name } ?: fallback
    }

    companion object {
        @Volatile private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore = instance ?: synchronized(this) {
            instance ?: SettingsStore(
                context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            ).also { instance = it }
        }
    }
}
