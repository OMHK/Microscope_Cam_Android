package com.omar.microscopeviewer.ui

import android.content.Context
import android.hardware.usb.UsbDevice
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import com.omar.microscopeviewer.settings.AppSettings
import com.omar.microscopeviewer.settings.CameraChoice
import com.omar.microscopeviewer.settings.DefaultResolution
import com.omar.microscopeviewer.settings.GridLabels
import com.omar.microscopeviewer.settings.OverlayColor
import com.omar.microscopeviewer.settings.OverlayStyle
import com.omar.microscopeviewer.settings.SaveNotice
import com.omar.microscopeviewer.settings.ThemeChoice
import com.omar.microscopeviewer.settings.VideoQuality
import com.omar.microscopeviewer.storage.MicroscopeStorage

/**
 * Settings, shown over the live view so the camera keeps running underneath.
 * Every change takes effect and is saved at once.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    cameras: List<UsbDevice>,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onDefaultResolution: (DefaultResolution) -> Unit,
    onClose: () -> Unit
) {
    var showLicenses by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun back() {
        if (showLicenses) {
            showLicenses = false
        } else {
            focus.clearFocus()
            onClose()
        }
    }
    BackHandler(onBack = ::back)

    // A layer of the main window rather than a Dialog: a full-screen Compose
    // dialog doesn't shrink for the keyboard, which then covers the text fields.
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (showLicenses) "Licenses" else "Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = ::back) {
                    Text(if (showLicenses) "Back" else "Done")
                }
            }
            HorizontalDivider()
            if (showLicenses) {
                Licenses()
            } else {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ViewSettings(settings, onChange)
                    SavingSettings(settings, onChange)
                    CameraSettings(settings, cameras, onChange, onDefaultResolution)
                    RecordingSettings(settings, onChange)
                    CaptureSettings(settings, onChange)
                    About(onShowLicenses = { showLicenses = true })
                }
            }
        }
    }
}

@Composable
private fun ViewSettings(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    Section("View") {
        Choices("Theme", ThemeChoice.entries, settings.theme, { it.label }) { picked ->
            onChange { it.copy(theme = picked) }
        }
        Choices("Overlay", OverlayStyle.entries, settings.overlayStyle, { it.label }) { picked ->
            onChange { it.copy(overlayStyle = picked) }
        }
        Choices("Overlay color", OverlayColor.entries, settings.overlayColor, { it.label }) { picked ->
            onChange { it.copy(overlayColor = picked) }
        }
        Choices("Grid coordinates", GridLabels.entries, settings.gridLabels, { it.label }) { picked ->
            onChange { it.copy(gridLabels = picked) }
        }
        Note("Coordinates are for the two grids. A grid with coordinates zooms and moves with the picture.")
        Note("The overlay is only on screen; it isn't saved into photos or videos.")
        Toggle("Mirror left to right", settings.mirror) { on -> onChange { it.copy(mirror = on) } }
        Toggle("Flip upside down", settings.upsideDown) { on -> onChange { it.copy(upsideDown = on) } }
        Note("Flips apply to the picture, photos and videos. Turn both on to rotate by 180°.")
        Toggle("Start in full screen", settings.startFullScreen) { on -> onChange { it.copy(startFullScreen = on) } }
    }
}

@Composable
private fun SavingSettings(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    Section("Saving") {
        // These are file names: no autocorrect, which rewrites job names. The
        // keyboard's tick closes it.
        val focus = LocalFocusManager.current
        val options = KeyboardOptions(autoCorrect = false, imeAction = ImeAction.Done)
        val actions = KeyboardActions(onDone = { focus.clearFocus() })
        OutlinedTextField(
            value = settings.folderName,
            onValueChange = { text -> onChange { it.copy(folderName = text) } },
            label = { Text("Session folder (blank: today's date)") },
            singleLine = true,
            keyboardOptions = options,
            keyboardActions = actions,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = settings.filePrefix,
            onValueChange = { text -> onChange { it.copy(filePrefix = text) } },
            label = { Text("File name prefix (optional)") },
            singleLine = true,
            keyboardOptions = options,
            keyboardActions = actions,
            modifier = Modifier.fillMaxWidth()
        )
        val folder = MicroscopeStorage.cleanName(settings.folderName).ifEmpty { MicroscopeStorage.dateFolderName() }
        val prefix = MicroscopeStorage.cleanName(settings.filePrefix)
        val file = (if (prefix.isEmpty()) "" else "${prefix}_") + "<date>_<time>.jpg"
        Note("Next photo: Pictures/MicroscopeViewer/$folder/$file")
    }
}

@Composable
private fun CameraSettings(
    settings: AppSettings,
    cameras: List<UsbDevice>,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onDefaultResolution: (DefaultResolution) -> Unit
) {
    Section("Camera") {
        Choices("Default resolution", DefaultResolution.entries, settings.defaultResolution, { it.label }) { picked ->
            if (picked != settings.defaultResolution) onDefaultResolution(picked)
        }
        Note("Changing this replaces the sizes picked for individual cameras.")

        val attached = cameras.map {
            CameraChoice(it.vendorId, it.productId, it.productName?.trim()?.takeIf(String::isNotEmpty) ?: "USB camera")
        }
        val saved = settings.launchCamera
        // Keep the saved camera on offer while it's unplugged.
        val missing = saved?.takeIf { choice -> attached.none { it.sameModel(choice) } }
        val options: List<CameraChoice?> = listOf<CameraChoice?>(null) + attached + listOfNotNull(missing)
        val selected = options.firstOrNull { it != null && saved != null && it.sameModel(saved) }
        Choices("Camera to open first", options, selected, { it?.describe() ?: "Last used" }) { picked ->
            onChange { it.copy(launchCamera = picked) }
        }
        Note("Used when that camera is plugged in. Only cameras plugged in now can be added.")
    }
}

private fun CameraChoice.sameModel(other: CameraChoice) =
    vendorId == other.vendorId && productId == other.productId

private fun CameraChoice.describe() = "$name (%04x:%04x)".format(vendorId, productId)

@Composable
private fun RecordingSettings(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    Section("Recording") {
        Choices("Video quality", VideoQuality.entries, settings.videoQuality, { it.label }) { picked ->
            onChange { it.copy(videoQuality = picked) }
        }
        Note("Lower quality makes smaller files. Android sets a minimum, so for much smaller " +
            "files lower the resolution too. Videos have no sound.")
    }
}

@Composable
private fun CaptureSettings(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    Section("Capture") {
        Choices("After saving", SaveNotice.entries, settings.saveNotice, { it.label }) { picked ->
            onChange { it.copy(saveNotice = picked) }
        }
        Toggle("Use the volume buttons", settings.volumeKeys) { on -> onChange { it.copy(volumeKeys = on) } }
        Note("Volume up takes a photo. Volume down starts and stops recording.")
    }
}

@Composable
private fun About(onShowLicenses: () -> Unit) {
    val context = LocalContext.current
    Section("About") {
        Text("Microscope Cam Viewer ${context.versionName()}")
        OutlinedButton(onClick = onShowLicenses) { Text("Licenses") }
    }
}

private fun Context.versionName(): String =
    runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()

@Composable
private fun Licenses() {
    val context = LocalContext.current
    // Split into paragraphs: the notices are far too long for one Text.
    val paragraphs = remember {
        listOf("LICENSE", "THIRD_PARTY_NOTICES.txt").flatMap { name ->
            runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }
                .getOrDefault("$name is missing from this build.")
                .replace("\r\n", "\n")
                .split("\n\n")
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(paragraphs) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
        HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Column {
        Text(title)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                if (option == selected) {
                    Button(onClick = {}) { Text("✓ " + label(option)) }
                } else {
                    OutlinedButton(onClick = { onPick(option) }) { Text(label(option)) }
                }
            }
        }
    }
}

@Composable
private fun Toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row toggles, not just the switch.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
    ) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.padding(vertical = 10.dp))
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
