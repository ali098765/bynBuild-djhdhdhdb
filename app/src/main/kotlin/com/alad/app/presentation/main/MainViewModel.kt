package com.alad.app.presentation.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.alad.app.data.repository.DubbingSessionRepository
import com.alad.app.data.repository.TranscriptEntry
import com.alad.app.data.repository.UserPreferencesRepository
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(private val repository: UserPreferencesRepository) : ViewModel() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("MainViewModel", "Unhandled coroutine error", throwable)
    }

    // Decoupled session state observed from DubbingSessionRepository
    val isConnected: StateFlow<Boolean> = DubbingSessionRepository.isDubbingRunning
    val audioAmplitude: StateFlow<Float> = DubbingSessionRepository.audioAmplitude
    val statusMessage: StateFlow<String> = DubbingSessionRepository.connectionStatus
    val liveSubtitleText: StateFlow<String> = DubbingSessionRepository.liveSubtitleText
    val liveSourceSubtitleText: StateFlow<String> = DubbingSessionRepository.liveSourceSubtitleText
    val sessionStartTimeMs: StateFlow<Long?> = DubbingSessionRepository.sessionStartTimeMs
    val translatedTurnsCount: StateFlow<Int> = DubbingSessionRepository.translatedTurnsCount
    val transcriptHistory: StateFlow<List<TranscriptEntry>> = DubbingSessionRepository.transcriptHistory
    val lastLatencyMs: StateFlow<Long?> = DubbingSessionRepository.lastLatencyMs
    val playbackSpeed: StateFlow<Float> = DubbingSessionRepository.playbackSpeed
    val turboSyncEnabled: StateFlow<Boolean> = DubbingSessionRepository.turboSyncEnabled
    val autoDuckingEnabled: StateFlow<Boolean> = DubbingSessionRepository.autoDuckingEnabled

    // Audio Mixer State
    val dubbingVolume: StateFlow<Float> = DubbingSessionRepository.dubbingVolume
    val isDubbingMuted: StateFlow<Boolean> = DubbingSessionRepository.isDubbingMuted
    val originalVolumeRatio: StateFlow<Float> = DubbingSessionRepository.originalVolumeRatio
    val isOriginalMuted: StateFlow<Boolean> = DubbingSessionRepository.isOriginalMuted
    val showDualSubtitles: StateFlow<Boolean> = DubbingSessionRepository.showDualSubtitles

    val sourceLang: StateFlow<String> = repository.sourceLangFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "en")

    val targetLang: StateFlow<String> = repository.targetLangFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "ar")

    val targetDialect: StateFlow<String> = repository.targetDialectFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val dubbingMode: StateFlow<String> = repository.dubbingModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferencesRepository.MODE_HYBRID)

    val voicePersona: StateFlow<String> = repository.voicePersonaFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "Kore")

    init {
        viewModelScope.launch(exceptionHandler) {
            try {
                DubbingSessionRepository.setDubbingVolume(repository.volumeRatioFlow.first())
                DubbingSessionRepository.setDubbingMuted(repository.isDubbingMutedFlow.first())
                DubbingSessionRepository.setOriginalVolumeRatio(repository.originalVolumeFlow.first())
                DubbingSessionRepository.setOriginalMuted(repository.isOriginalMutedFlow.first())
                DubbingSessionRepository.setPlaybackSpeed(repository.playbackSpeedFlow.first())
                DubbingSessionRepository.setTurboSyncEnabled(repository.turboSyncFlow.first())
                DubbingSessionRepository.setAutoDuckingEnabled(repository.autoDuckingFlow.first())
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error reading initial mixer settings", e)
            }
        }
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.showDualSubtitlesFlow.collect { show ->
                    DubbingSessionRepository.setShowDualSubtitles(show)
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error reading showDualSubtitles", e)
            }
        }
    }

    fun updateSourceLang(lang: String) {
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateSourceLang(lang)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to update source language", e)
            }
        }
    }

    fun updateTargetLang(lang: String) {
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateTargetLang(lang)
                repository.updateTargetDialect("")
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to update target language", e)
            }
        }
    }

    fun updateTargetDialect(dialect: String) {
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateTargetDialect(dialect)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to update target dialect", e)
            }
        }
    }

    fun setDubbingVolume(vol: Float) {
        DubbingSessionRepository.setDubbingVolume(vol)
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateVolumeRatio(vol)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to save dubbing volume", e)
            }
        }
    }

    fun toggleDubbingMute() {
        DubbingSessionRepository.toggleDubbingMute()
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateDubbingMuted(DubbingSessionRepository.isDubbingMuted.value)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to save dubbing mute", e)
            }
        }
    }

    fun setOriginalVolumeRatio(ratio: Float) {
        DubbingSessionRepository.setOriginalVolumeRatio(ratio)
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateOriginalVolume(ratio)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to save original volume", e)
            }
        }
    }

    fun toggleOriginalMute() {
        DubbingSessionRepository.toggleOriginalMute()
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateOriginalMuted(DubbingSessionRepository.isOriginalMuted.value)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to save original mute", e)
            }
        }
    }

    fun updateDubbingMode(mode: String) {
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateDubbingMode(mode)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to update dubbing mode", e)
            }
        }
    }

    fun updateVoicePersona(voice: String) {
        viewModelScope.launch(exceptionHandler) {
            try {
                repository.updateVoicePersona(voice)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to update voice persona", e)
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        DubbingSessionRepository.setPlaybackSpeed(speed)
        viewModelScope.launch(exceptionHandler) { repository.updatePlaybackSpeed(speed) }
    }

    fun toggleTurboSync() {
        val next = !DubbingSessionRepository.turboSyncEnabled.value
        DubbingSessionRepository.setTurboSyncEnabled(next)
        viewModelScope.launch(exceptionHandler) { repository.updateTurboSync(next) }
    }

    fun applyQuickPreset(preset: String) {
        viewModelScope.launch(exceptionHandler) {
            when (preset) {
                "MOVIES" -> {
                    DubbingSessionRepository.setTurboSyncEnabled(true)
                    DubbingSessionRepository.setPlaybackSpeed(1.25f)
                    DubbingSessionRepository.setAutoDuckingEnabled(true)
                    DubbingSessionRepository.setTranslationDelayMs(0)
                    repository.updateTurboSync(true)
                    repository.updatePlaybackSpeed(1.25f)
                    repository.updateAutoDucking(true)
                    repository.updateSpeechPace(UserPreferencesRepository.PACE_FAST)
                    repository.updateDubbingMode(UserPreferencesRepository.MODE_HYBRID)
                    repository.updateTranslationDelay(0)
                }
                "PODCAST" -> {
                    DubbingSessionRepository.setTurboSyncEnabled(false)
                    DubbingSessionRepository.setPlaybackSpeed(1.0f)
                    DubbingSessionRepository.setAutoDuckingEnabled(true)
                    repository.updateTurboSync(false)
                    repository.updatePlaybackSpeed(1.0f)
                    repository.updateAutoDucking(true)
                    repository.updateSpeechPace(UserPreferencesRepository.PACE_NORMAL)
                    repository.updateDubbingMode(UserPreferencesRepository.MODE_AUDIO_ONLY)
                }
                "ULTRA" -> {
                    DubbingSessionRepository.setTurboSyncEnabled(true)
                    DubbingSessionRepository.setPlaybackSpeed(1.40f)
                    DubbingSessionRepository.setAutoDuckingEnabled(true)
                    DubbingSessionRepository.setTranslationDelayMs(0)
                    repository.updateTurboSync(true)
                    repository.updatePlaybackSpeed(1.40f)
                    repository.updateAutoDucking(true)
                    repository.updateSpeechPace(UserPreferencesRepository.PACE_FAST)
                    repository.updateTranslationDelay(0)
                }
            }
        }
    }

    fun requestInstantFlush() {
        DubbingSessionRepository.requestInstantFlush()
    }

    fun clearTranscript() {
        DubbingSessionRepository.clearTranscriptHistory()
    }

    fun getTranscriptText(): String = DubbingSessionRepository.formatTranscriptAsText()

    fun getTranscriptSrt(): String = DubbingSessionRepository.formatTranscriptAsSrt()

    fun updateStatus(status: String) {
        DubbingSessionRepository.setConnectionStatus(status)
    }
}

class MainViewModelFactory(private val repository: UserPreferencesRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return MainViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
