package com.github.kr328.clash

import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.util.withProfile
import com.github.kr328.clash.service.util.importedDir
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.design.R
import com.github.kr328.clash.service.store.GlobalScript
import com.github.kr328.clash.service.util.sendOverrideChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection

private const val maxBytes = 1024 * 1024

private fun ProfilesActivity.rawUrl(address: String): URL {
    val invalid = getString(R.string.script_invalid_url)
    val uri = try { URI(address) } catch (_: Exception) { throw IllegalArgumentException(invalid) }
    require(uri.scheme.equals("https", true) && uri.userInfo == null && uri.port in listOf(-1, 443)) { invalid }
    val parts = uri.rawPath.orEmpty().removePrefix("/").split("/")
    require(parts.none { it.isEmpty() || it == "." || it == ".." }) { invalid }
    val path = when {
        uri.host.equals("github.com", true) && parts.size >= 5 && parts[2] in listOf("blob", "raw") ->
            parts.take(2) + parts.drop(3)
        uri.host.equals("raw.githubusercontent.com", true) && parts.size >= 4 -> parts
        else -> throw IllegalArgumentException(invalid)
    }
    return URL("https://raw.githubusercontent.com/" + path.joinToString("/"))
}

private fun ProfilesActivity.downloadScript(address: String): String {
    val connection = rawUrl(address).openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = false
        val status = connection.responseCode
        require(status == 200) { "GitHub HTTP $status" }
        val bytes = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(bytes.size() + n <= maxBytes) { getString(R.string.script_invalid_file) }
                bytes.write(buffer, 0, n)
            }
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString().removePrefix("\uFEFF")
    } finally {
        connection.disconnect()
    }
}

private suspend fun ProfilesActivity.validate(source: String, withActiveProfile: Boolean) {
    require(source.isNotBlank()) { getString(R.string.script_empty) }
    require('\u0000' !in source && source.toByteArray().size <= maxBytes) { getString(R.string.script_invalid_file) }
    val profile = if (withActiveProfile) withProfile { queryActive() } else null
    Clash.setAgeSecretKey(profile?.ageSecretKey)
    val path = profile?.let { importedDir.resolve(it.uuid.toString()).absolutePath }
    Bridge.nativeValidateScript(source, path, profile?.name)?.let { throw IllegalArgumentException(it) }
}

internal suspend fun ProfilesActivity.editGlobalScript() {
    var readError: String? = null
    val saved = try {
        withContext(Dispatchers.IO) { GlobalScript.read(this@editGlobalScript) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        readError = e.localizedMessage ?: e.toString()
        GlobalScript(false, "", "")
    }
    val view = layoutInflater.inflate(R.layout.dialog_global_script, null)
    val enabled = view.findViewById<SwitchCompat>(R.id.script_enabled)
    val url = view.findViewById<EditText>(R.id.script_url)
    val source = view.findViewById<EditText>(R.id.script_source)
    val fetch = view.findViewById<Button>(R.id.script_fetch)
    val status = view.findViewById<TextView>(R.id.script_status)
    status.text = readError
    enabled.isChecked = saved.enabled
    url.setText(saved.url)
    source.setText(saved.source)
    var fetchedFrom = saved.url
    var work: Job? = null

    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(R.string.global_extension_script)
        .setView(view)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.save, null)
        .create()
    dialog.setOnDismissListener { work?.cancel() }
    dialog.show()
    val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)

    fun submit(persist: Boolean) {
        val address = url.text.toString().trim()
        val current = source.text.toString()
        val active = enabled.isChecked
        val download = !persist || (address.isNotEmpty() && address != fetchedFrom)
        work = launch {
            val controls = listOf(fetch, save, source, enabled, url)
            controls.forEach { it.isEnabled = false }
            status.text = if (download) getString(R.string.script_fetching) else ""
            try {
                val script = withContext(Dispatchers.IO) {
                    val text = if (download) downloadScript(address) else current
                    if (active || download) validate(text, persist && active)
                    text
                }
                if (persist) {
                    ensureActive()
                    withContext(NonCancellable + Dispatchers.IO) {
                        GlobalScript(active, address, script).save(this@editGlobalScript)
                        sendOverrideChanged()
                    }
                    dialog.dismiss()
                } else {
                    source.setText(script)
                    fetchedFrom = address
                    status.setText(R.string.script_fetched)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = e.localizedMessage ?: e.toString()
            } finally {
                controls.forEach { it.isEnabled = true }
            }
        }
    }
    fetch.setOnClickListener { submit(false) }
    save.setOnClickListener { submit(true) }
}
