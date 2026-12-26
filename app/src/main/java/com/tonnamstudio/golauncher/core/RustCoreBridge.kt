package com.tonnamstudio.golauncher.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer

object RustCoreBridge {
    init {
        System.loadLibrary("golauncher_core")
    }

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @JvmStatic
    external fun nativeInit(baseDir: String, execDir: String): String

    @JvmStatic
    external fun nativeInvoke(method: String, payloadJson: String): String

    @JvmStatic
    external fun nativePollProgress(): String

    suspend fun initialize(baseDir: String, execDir: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = nativeInit(baseDir, execDir)
            val root = json.parseToJsonElement(raw).jsonObject
            val ok = root["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!ok) {
                val err = root["error"]?.jsonPrimitive?.content ?: "Failed to init Rust Core"
                throw IllegalStateException(err)
            }
        }
    }

    suspend inline fun <reified T> call(
        method: String,
        payload: JsonObject? = null
    ): Result<T> = withContext(Dispatchers.IO) {
        runCatching {
            val reqStr = payload?.toString() ?: "{}"
            val raw = nativeInvoke(method, reqStr)
            val root = json.parseToJsonElement(raw).jsonObject
            val ok = root["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!ok) {
                val err = root["error"]?.jsonPrimitive?.content ?: "Core call '$method' failed"
                throw IllegalStateException(err)
            }
            val dataElem: JsonElement = root["data"]
                ?: throw IllegalStateException("Missing data field in '$method' response")
            json.decodeFromJsonElement(serializer<T>(), dataElem)
        }
    }

    fun pollProgressSnapshot(): DownloadProgressEvent? {
        return runCatching {
            val raw = nativePollProgress()
            val root = json.parseToJsonElement(raw).jsonObject
            val dataElem = root["data"] ?: return null
            if (dataElem.toString() == "null") return null
            json.decodeFromJsonElement(DownloadProgressEvent.serializer(), dataElem)
        }.getOrNull()
    }
}
