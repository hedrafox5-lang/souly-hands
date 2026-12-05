package com.souly.hands.engines.updater

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.souly.hands.core.network.HubApiClient
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class SelfUpdateEngine(private val context: Context) {
    fun checkAndInstall(currentVersionCode: Int): Boolean {
        val api = HubApiClient(context)
        val (code, body) = api.getJson("/api/v1/mobile/app/latest")
        if (code !in 200..299) return false
        val json = JSONObject(body)
        if (json.optInt("versionCode", 0) <= currentVersionCode) return false
        val apkUrl = json.optString("apkUrl")
        val expectedSha = json.optString("sha256")
        if (apkUrl.isBlank()) return false

        val outFile = File(context.cacheDir, "souly-hands-update.apk")
        OkHttpClient().newCall(Request.Builder().url(apkUrl).build()).execute().use { resp ->
            if (!resp.isSuccessful) return false
            outFile.writeBytes(resp.body!!.bytes())
        }

        if (expectedSha.isNotBlank()) {
            val actualSha = MessageDigest.getInstance("SHA-256").digest(outFile.readBytes()).joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(expectedSha, ignoreCase = true)) return false
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        context.startActivity(intent)
        return true
    }
}
