package com.souly.hands.core.network

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class HubApiClient(private val context: Context) {
    private val prefs = context.getSharedPreferences("souly_hands_prefs", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun baseUrl(): String = prefs.getString("server_url", "https://soulyp.fr-1.paas.massivegrid.net/hub")!!.trimEnd('/')
    fun deviceToken(): String = prefs.getString("device_token", "") ?: ""

    fun postJson(path: String, payload: JSONObject): Pair<Int, String> {
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("${baseUrl()}$path")
            .header("Authorization", "Bearer ${deviceToken()}")
            .header("Accept", "application/json")
            .post(body)
            .build()
        return try {
            client.newCall(req).execute().use { resp -> resp.code to (resp.body?.string() ?: "") }
        } catch (e: Exception) {
            0 to (e.message ?: "network_error")
        }
    }

    fun getJson(path: String): Pair<Int, String> {
        val req = Request.Builder()
            .url("${baseUrl()}$path")
            .header("Authorization", "Bearer ${deviceToken()}")
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            client.newCall(req).execute().use { resp -> resp.code to (resp.body?.string() ?: "") }
        } catch (e: Exception) {
            0 to (e.message ?: "network_error")
        }
    }
}
