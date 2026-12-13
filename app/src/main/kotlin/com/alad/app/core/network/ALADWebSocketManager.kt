package com.alad.app.core.network

import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import okhttp3.*
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

class ALADWebSocketManager(private val client: OkHttpClient) {
    private var webSocket: WebSocket? = null
    var onBinaryMessageReceived: ((ByteArray) -> Unit)? = null
    var onTextMessageReceived: ((String) -> Unit)? = null
    var onSourceTextReceived: ((String) -> Unit)? = null
    var onTurnComplete: (() -> Unit)? = null
    var onStatusChanged: ((String) -> Unit)? = null
    var onLatencyMeasured: ((Long) -> Unit)? = null

    companion object {
        private const val TAG = "ALADWebSocketManager"
        private const val MAX_RECONNECT_ATTEMPTS = 5
        private const val GEMINI_WS_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }

    private var isSetupComplete = false
    private var isUserDisconnect = false
    private var reconnectAttempt = 0
    private var sessionResumptionHandle: String? = null
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private var pendingReconnectRunnable: Runnable? = null

    @Volatile private var lastAudioSentAtMs: Long = 0L
    @Volatile private var awaitingFirstResponseForTurn: Boolean = false

    private var currentApiKey = ""
    private var currentSourceLang = ""
    private var currentTargetLang = "ar"
    private var currentVoicePersona = "Kore"
    private var currentDubbingMode = "HYBRID"
    private var currentTargetDialect = ""
    private var currentCustomPrompt = ""
    private var currentSpeechPace = "FAST"
    private var autoReconnectEnabled = true
    private var turboSyncEnabled = true

    fun connect(
        apiKey: String,
        sourceLang: String,
        targetLang: String,
        voicePersona: String = "Kore",
        dubbingMode: String = "HYBRID",
        targetDialect: String = "",
        customPrompt: String = "",
        speechPace: String = "FAST",
        autoReconnect: Boolean = true,
        turboSync: Boolean = true
    ) {
        cancelPendingReconnect()
        isUserDisconnect = false
        reconnectAttempt = 0
        sessionResumptionHandle = null

        currentApiKey = apiKey
        currentSourceLang = sourceLang
        currentTargetLang = targetLang
        currentVoicePersona = "Kore"
        currentDubbingMode = dubbingMode
        currentTargetDialect = targetDialect
        currentCustomPrompt = customPrompt.trim()
        currentSpeechPace = speechPace
        autoReconnectEnabled = autoReconnect
        turboSyncEnabled = turboSync

        openSocket()
    }

    private fun openSocket() {
        val finalUrl = "$GEMINI_WS_URL?key=$currentApiKey"
        val request = Request.Builder().url(finalUrl).build()
        isSetupComplete = false

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== this@ALADWebSocketManager.webSocket) return
                Log.d(TAG, "Connected to Gemini Live API")
                onStatusChanged?.invoke("Connected")
                sendGeminiSetup(
                    targetLang = currentTargetLang,
                    customPrompt = currentCustomPrompt,
                    speechPace = currentSpeechPace,
                    turboSync = turboSyncEnabled,
                    resumptionHandle = sessionResumptionHandle
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== this@ALADWebSocketManager.webSocket) return
                try {
                    val json = JSONObject(text)

                    if (json.has("sessionResumptionUpdate") || json.has("session_resumption_update")) {
                        val update = json.optJSONObject("sessionResumptionUpdate")
                            ?: json.optJSONObject("session_resumption_update")
                        val newHandle = update?.optString("newHandle", "")?.takeIf { it.isNotEmpty() }
                            ?: update?.optString("new_handle", "")?.takeIf { it.isNotEmpty() }
                        if (newHandle != null) {
                            sessionResumptionHandle = newHandle
                        }
                    }

                    if (json.has("serverContent") || json.has("server_content")) {
                        val serverContent = json.optJSONObject("serverContent") ?: json.optJSONObject("server_content")
                        if (serverContent != null) {
                            val outputTranscription = serverContent.optJSONObject("outputTranscription")
                                ?: serverContent.optJSONObject("output_transcription")
                            if (outputTranscription != null) {
                                val translatedText = outputTranscription.optString("text", "")
                                if (translatedText.isNotEmpty()) {
                                    recordLatencyIfAwaiting()
                                    onTextMessageReceived?.invoke(translatedText)
                                }
                            }

                            val inputTranscription = serverContent.optJSONObject("inputTranscription")
                                ?: serverContent.optJSONObject("input_transcription")
                            if (inputTranscription != null) {
                                val sourceText = inputTranscription.optString("text", "")
                                if (sourceText.isNotEmpty()) {
                                    onSourceTextReceived?.invoke(sourceText)
                                }
                            }

                            val modelTurn = serverContent.optJSONObject("modelTurn") ?: serverContent.optJSONObject("model_turn")
                            val parts = modelTurn?.optJSONArray("parts")
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val part = parts.getJSONObject(i)

                                    if (part.has("text")) {
                                        val textDelta = part.optString("text", "")
                                        if (textDelta.isNotEmpty()) {
                                            recordLatencyIfAwaiting()
                                            onTextMessageReceived?.invoke(textDelta)
                                        }
                                    }

                                    val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                                    if (inlineData != null) {
                                        recordLatencyIfAwaiting()
                                        val base64Data = inlineData.getString("data")
                                        val audioBytes = Base64.decode(base64Data, Base64.DEFAULT)
                                        onBinaryMessageReceived?.invoke(audioBytes)
                                    }
                                }
                            }

                            val turnComplete = serverContent.optBoolean("turnComplete", false)
                                || serverContent.optBoolean("turn_complete", false)
                            if (turnComplete) {
                                awaitingFirstResponseForTurn = false
                                onTurnComplete?.invoke()
                            }
                        }
                    } else if (json.has("setupComplete") || json.has("setup_complete")) {
                        isSetupComplete = true
                        reconnectAttempt = 0
                        Log.d(TAG, "Gemini Setup Complete - Ultra-Low Latency Ready")
                        onStatusChanged?.invoke("Gemini Ready")
                    } else if (json.has("error")) {
                        val errMessage = json.getJSONObject("error").optString("message", "Unknown error")
                        Log.e(TAG, "API Error: $errMessage")
                        onStatusChanged?.invoke("Error: $errMessage")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing message", e)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (webSocket !== this@ALADWebSocketManager.webSocket) return
                onMessage(webSocket, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== this@ALADWebSocketManager.webSocket) return
                isSetupComplete = false
                if (!isUserDisconnect && code != 1000) {
                    scheduleReconnect("Disconnected: $reason")
                } else {
                    onStatusChanged?.invoke("Disconnected: $reason")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== this@ALADWebSocketManager.webSocket) return
                isSetupComplete = false
                Log.e(TAG, "WebSocket error", t)
                if (!isUserDisconnect) {
                    scheduleReconnect("Error: ${t.message}")
                } else {
                    onStatusChanged?.invoke("Error: ${t.message}")
                }
            }
        })
    }

    private fun recordLatencyIfAwaiting() {
        if (awaitingFirstResponseForTurn && lastAudioSentAtMs > 0L) {
            awaitingFirstResponseForTurn = false
            val delta = (System.currentTimeMillis() - lastAudioSentAtMs).coerceIn(20L, 9999L)
            onLatencyMeasured?.invoke(delta)
        }
    }

    private fun scheduleReconnect(fallbackStatus: String) {
        if (!autoReconnectEnabled || currentApiKey.isBlank() || reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            onStatusChanged?.invoke(fallbackStatus)
            return
        }
        val delayMs = 1200L * (1 shl reconnectAttempt)
        reconnectAttempt += 1
        onStatusChanged?.invoke("Reconnecting ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)...")
        cancelPendingReconnect()
        val runnable = Runnable {
            if (!isUserDisconnect) {
                openSocket()
            }
        }
        pendingReconnectRunnable = runnable
        reconnectHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingReconnect() {
        pendingReconnectRunnable?.let { reconnectHandler.removeCallbacks(it) }
        pendingReconnectRunnable = null
    }

    private fun sendGeminiSetup(
        targetLang: String,
        customPrompt: String,
        speechPace: String,
        turboSync: Boolean,
        resumptionHandle: String?
    ) {
        val targetLangCode = targetLang.split("-")[0]

        val languageInstruction = if (targetLangCode == "ar") {
            "Translate exclusively into formal Modern Standard Arabic (الفصحى). Use correct classical and contemporary formal grammar, vocabulary, and spelling. Never use Egyptian, Iraqi, Levantine, Gulf, Maghrebi, or any other colloquial dialect. Avoid slang, regional idioms, and spoken dialect expressions. Do not mix dialects."
        } else {
            "Translate into clear, neutral, standard $targetLangCode. Avoid slang, colloquialisms, regional dialects, and informal expressions."
        }

        val paceInstruction = when (speechPace) {
            "RELAXED" -> "Speak at a slightly slower, well-articulated, and calm pace with crisp pronunciation."
            "FAST" -> "Translate concisely and speak at a brisk, energetic, high-tempo pace so your voice finishes in lockstep with the actor."
            else -> "Maintain natural pacing and high clarity."
        }

        val turboInstruction = if (turboSync) {
            " SIMULTANEOUS INTERPRETER MODE: Begin translating and speaking IMMEDIATELY on the first short clause or phrase without waiting for the speaker to finish the sentence. Keep phrasing tight and concise so dubbing stays tightly synchronized with the video."
        } else {
            " Deliver partial translated text as soon as each meaningful phrase is recognized; do not wait for the full sentence."
        }

        val customContextInstruction = if (customPrompt.isNotBlank()) {
            " Additional user context and terminology instructions: $customPrompt."
        } else {
            ""
        }

        val setupPayload = JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", "models/gemini-3.5-live-translate-preview")
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))

                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply {
                                put("voiceName", "Kore")
                            })
                        })
                    })

                    put("translationConfig", JSONObject().apply {
                        put("targetLanguageCode", targetLangCode)
                        put("echoTargetLanguage", true)
                    })
                })

                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().apply {
                        put(
                            "text",
                            "You are an expert real-time simultaneous translator and live audio dubber. $languageInstruction$turboInstruction Preserve meaning and names. For every generated audio response, use ONLY the built-in Kore voice. Speak in a clearly feminine adult woman voice: soft, warm, gently expressive, subtly playful and graceful, with a natural mature tone. Never use a masculine voice, never switch voices, and never imitate the original speaker’s gender. $paceInstruction$customContextInstruction"
                        )
                    }))
                })

                if (turboSync) {
                    put("realtimeInputConfig", JSONObject().apply {
                        put("automaticActivityDetection", JSONObject().apply {
                            put("disabled", false)
                            put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                            put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                            put("prefixPaddingMs", 40)
                            put("silenceDurationMs", 180)
                        })
                    })
                }

                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
                put("sessionResumption", JSONObject().apply {
                    put("handle", resumptionHandle ?: JSONObject.NULL)
                })
            })
        }
        Log.d(TAG, "Setup message payload: $setupPayload")
        webSocket?.send(setupPayload.toString())
    }

    fun sendAudioData(pcmData: ByteArray) {
        if (!isSetupComplete) return
        lastAudioSentAtMs = System.currentTimeMillis()
        if (!awaitingFirstResponseForTurn) {
            awaitingFirstResponseForTurn = true
        }
        sendAudioNow(Base64.encodeToString(pcmData, Base64.NO_WRAP))
    }

    private fun sendAudioNow(base64Audio: String) {
        val socket = webSocket ?: return
        if (socket.queueSize() > 128 * 1024L) return
        val inputPayload = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("audio", JSONObject().apply {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", base64Audio)
                })
            })
        }
        socket.send(inputPayload.toString())
    }

    fun disconnect() {
        isUserDisconnect = true
        cancelPendingReconnect()
        isSetupComplete = false
        awaitingFirstResponseForTurn = false
        sessionResumptionHandle = null
        val oldSocket = webSocket
        webSocket = null
        oldSocket?.close(1000, "User requested stop")
        onStatusChanged?.invoke("Disconnected")
    }
}
