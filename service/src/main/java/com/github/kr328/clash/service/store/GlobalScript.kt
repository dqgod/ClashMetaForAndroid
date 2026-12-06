package com.github.kr328.clash.service.store

import android.content.Context
import android.system.Os
import org.json.JSONObject
import java.io.File

data class GlobalScript(val enabled: Boolean, val url: String, val source: String) {
    val activeScript: String get() = if (enabled) source else ""

    fun save(context: Context) {
        val target = file(context)
        val tmp = File.createTempFile("extension-", ".tmp", target.parentFile)
        try {
            tmp.outputStream().use {
                it.write(JSONObject().put("enabled", enabled).put("url", url)
                    .put("source", source).toString().toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            // The UI and VPN service may read the same file from different processes.
            Os.rename(tmp.path, target.path)
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private fun file(context: Context) = context.filesDir.resolve("global-extension.json")

        fun read(context: Context): GlobalScript {
            val file = file(context)
            if (!file.exists()) return GlobalScript(false, "", "")
            val data = JSONObject(file.readText())
            return GlobalScript(data.getBoolean("enabled"), data.getString("url"), data.getString("source"))
        }
    }
}
