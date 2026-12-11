package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.model.AssistConfig
import com.example.model.ConfigJsonCodec
import com.example.model.EngineTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe configuration snapshot store + runtime state hub shared across
 * the foreground capture service, floating overlay, and MainActivity.
 */
class ConfigRepository(private val appContext: Context) {

    private val activeConfigFile = File(appContext.filesDir, "active_config.json")
    private val profilesDir = File(appContext.filesDir, "profiles").apply { mkdirs() }
    private val importedAssetsDir = File(appContext.filesDir, "imported_assets").apply { mkdirs() }

    private val configRef = AtomicReference(loadInitialConfig())
    private val _configFlow = MutableStateFlow(configRef.get())
    val configFlow: StateFlow<AssistConfig> = _configFlow.asStateFlow()

    private val _profilesFlow = MutableStateFlow(listProfilesInternal())
    val profilesFlow: StateFlow<List<String>> = _profilesFlow.asStateFlow()

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _armed = MutableStateFlow(false)
    val armed: StateFlow<Boolean> = _armed.asStateFlow()

    private val _touchEnabled = MutableStateFlow(true)
    val touchEnabled: StateFlow<Boolean> = _touchEnabled.asStateFlow()

    private val _pickingFirePoint = MutableStateFlow(false)
    val pickingFirePoint: StateFlow<Boolean> = _pickingFirePoint.asStateFlow()

    private val _telemetry = MutableStateFlow(EngineTelemetry())
    val telemetry: StateFlow<EngineTelemetry> = _telemetry.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun snapshot(): AssistConfig = configRef.get()

    fun update(transform: (AssistConfig) -> AssistConfig) {
        while (true) {
            val current = configRef.get()
            val updated = transform(current)
            if (configRef.compareAndSet(current, updated)) {
                _configFlow.value = updated
                persistActiveConfig(updated)
                break
            }
        }
    }

    fun replace(newConfig: AssistConfig) {
        configRef.set(newConfig)
        _configFlow.value = newConfig
        persistActiveConfig(newConfig)
    }

    fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
        if (!running) {
            _armed.value = false
            _pickingFirePoint.value = false
        }
    }

    fun setArmed(value: Boolean) {
        _armed.value = value
    }

    fun toggleArmed() {
        _armed.value = !_armed.value
        log(if (_armed.value) "ARMED" else "disarmed")
    }

    fun setTouchEnabled(value: Boolean) {
        _touchEnabled.value = value
    }

    fun toggleTouchEnabled() {
        _touchEnabled.value = !_touchEnabled.value
        log(
            if (_touchEnabled.value) "touch telemetry ENABLED"
            else "touch telemetry PAUSED — manual camera control"
        )
    }

    fun setPickingFirePoint(picking: Boolean) {
        _pickingFirePoint.value = picking
    }

    fun publishTelemetry(state: EngineTelemetry) {
        _telemetry.value = state
    }

    fun log(message: String) {
        val stamp = synchronized(timeFmt) { timeFmt.format(Date()) }
        val line = "$stamp  $message"
        _logs.value = (_logs.value + line).takeLast(120)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun saveProfile(rawName: String): Result<String> = runCatching {
        val clean = rawName.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        require(clean.isNotEmpty()) { "Profile name cannot be empty" }
        val file = File(profilesDir, "$clean.json")
        file.writeText(ConfigJsonCodec.toJson(snapshot()).toString(2), Charsets.UTF_8)
        _profilesFlow.value = listProfilesInternal()
        log("profile saved: $clean.json")
        clean
    }

    fun loadProfile(name: String): Result<AssistConfig> = runCatching {
        val file = File(profilesDir, "$name.json")
        val loaded = ConfigJsonCodec.fromJson(file.readText(Charsets.UTF_8), snapshot())
        replace(loaded)
        log("profile loaded: $name.json")
        loaded
    }

    fun deleteProfile(name: String) {
        val file = File(profilesDir, "$name.json")
        if (file.exists()) {
            file.delete()
            _profilesFlow.value = listProfilesInternal()
            log("profile deleted: $name")
        }
    }

    fun exportProfileToUri(uri: Uri): Result<Unit> = runCatching {
        appContext.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(ConfigJsonCodec.toJson(snapshot()).toString(2).toByteArray(Charsets.UTF_8))
        } ?: error("Unable to open destination file")
        log("profile exported")
    }

    fun importProfileFromUri(uri: Uri): Result<AssistConfig> = runCatching {
        val text = appContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: error("Unable to read profile file")
        val loaded = ConfigJsonCodec.fromJson(text, snapshot())
        replace(loaded)
        log("profile imported")
        loaded
    }

    fun importTemplateUri(uri: Uri): Result<String> = runCatching {
        val name = queryDisplayName(uri) ?: "template_${System.currentTimeMillis()}.png"
        val dest = File(importedAssetsDir, "tpl_${System.currentTimeMillis()}_$name")
        copyUriToFile(uri, dest)
        update { it.copy(templatePath = dest.absolutePath) }
        log("template imported: $name")
        dest.absolutePath
    }

    fun importModelUri(uri: Uri): Result<String> = runCatching {
        val name = queryDisplayName(uri) ?: "model_${System.currentTimeMillis()}.onnx"
        val dest = File(importedAssetsDir, "model_${System.currentTimeMillis()}_$name")
        copyUriToFile(uri, dest)
        update { it.copy(yoloModel = dest.absolutePath) }
        log("ONNX model imported: $name")
        dest.absolutePath
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: error("Could not read selected file")
    }

    private fun queryDisplayName(uri: Uri): String? {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        return cursor.getString(idx)?.replace(Regex("[^a-zA-Z0-9._\\-]"), "_")
                    }
                }
            }
        return null
    }

    private fun listProfilesInternal(): List<String> {
        return profilesDir.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            ?: emptyList()
    }

    private fun loadInitialConfig(): AssistConfig {
        return try {
            if (activeConfigFile.exists()) {
                ConfigJsonCodec.fromJson(activeConfigFile.readText(Charsets.UTF_8))
            } else {
                AssistConfig()
            }
        } catch (_: Exception) {
            AssistConfig()
        }
    }

    private fun persistActiveConfig(cfg: AssistConfig) {
        try {
            activeConfigFile.writeText(ConfigJsonCodec.toJson(cfg).toString(2), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }
}
