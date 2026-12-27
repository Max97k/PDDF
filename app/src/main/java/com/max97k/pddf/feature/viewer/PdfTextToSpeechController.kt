// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.feature.viewer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.max97k.pddf.domain.repository.PdfRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

class PdfTextToSpeechController(
    private val context: Context,
    private val repository: PdfRepository,
    private val coroutineScope: CoroutineScope
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            pause()
        }
    }
    private val audioFocusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setOnAudioFocusChangeListener(audioFocusListener)
        .build()
    private var hasAudioFocus = false

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPage = MutableStateFlow(1)
    val currentPage: StateFlow<Int> = _currentPage.asStateFlow()

    private val _playbackRate = MutableStateFlow(1.0f)
    val playbackRate: StateFlow<Float> = _playbackRate.asStateFlow()

    private val _totalPages = MutableStateFlow(0)
    val totalPages: StateFlow<Int> = _totalPages.asStateFlow()

    private var currentUri: String? = null
    private var cachedPagesUri: String? = null
    private var cachedPagesText: List<String>? = null
    private var readJob: Job? = null

    init {
        tts = TextToSpeech(context, this)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isPlaying.value = true
            }

            override fun onDone(utteranceId: String?) {
                if (_isPlaying.value) {
                    coroutineScope.launch {
                        nextPage()
                    }
                }
            }

            override fun onError(utteranceId: String?) {
                _isPlaying.value = false
            }
        })
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale.getDefault())
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.e("PdfTTSController", "Language not supported")
            } else {
                isInitialized = true
            }
        } else {
            Log.e("PdfTTSController", "TTS Initialization failed")
        }
    }

    fun play(uri: String, startPage: Int = 1) {
        readJob?.cancel()
        currentUri = uri
        if (cachedPagesUri != uri) {
            cachedPagesUri = uri
            cachedPagesText = null
        }
        _currentPage.value = startPage.coerceAtLeast(1)
        readJob = coroutineScope.launch {
            val allPages = cachedPagesText ?: repository.extractAllPagesText(uri)?.also {
                cachedPagesText = it
            }
            val pageCount = allPages?.size ?: repository.getPageCount(uri)
            _totalPages.value = pageCount
            if (pageCount > 0 && _currentPage.value > pageCount) {
                _currentPage.value = pageCount
            }
            readCurrentPageInternal()
        }
    }

    private fun readCurrentPage() {
        readJob?.cancel()
        readJob = coroutineScope.launch {
            readCurrentPageInternal()
        }
    }

    private suspend fun readCurrentPageInternal() {
        val uri = currentUri ?: return
        val page = _currentPage.value
        if (page > _totalPages.value && _totalPages.value > 0) {
            _isPlaying.value = false
            return
        }

        _isPlaying.value = true
        val cached = if (cachedPagesUri == uri) cachedPagesText else null
        val text = if (cached != null && page in 1..cached.size) {
            cached[page - 1]
        } else {
            repository.extractPageText(uri, page)
        }
        if (!text.isNullOrBlank()) {
            requestAudioFocusSafely()
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "page_$page")
        } else {
            nextPage()
        }
    }

    private fun requestAudioFocusSafely() {
        val manager = audioManager ?: return
        val result = runCatching { manager.requestAudioFocus(audioFocusRequest) }.getOrNull()
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocusSafely() {
        if (!hasAudioFocus) return
        runCatching { audioManager?.abandonAudioFocusRequest(audioFocusRequest) }
        hasAudioFocus = false
    }

    fun pause() {
        readJob?.cancel()
        _isPlaying.value = false
        abandonAudioFocusSafely()
        tts?.stop()
    }

    fun stop() {
        readJob?.cancel()
        _isPlaying.value = false
        _currentPage.value = 1
        abandonAudioFocusSafely()
        tts?.stop()
    }

    fun nextPage() {
        if (_currentPage.value < _totalPages.value) {
            _currentPage.value += 1
            if (_isPlaying.value) {
                readCurrentPage()
            }
        } else {
            _isPlaying.value = false
        }
    }

    fun previousPage() {
        if (_currentPage.value > 1) {
            _currentPage.value -= 1
            if (_isPlaying.value) {
                readCurrentPage()
            }
        }
    }

    fun setRate(rate: Float) {
        _playbackRate.value = rate
        tts?.setSpeechRate(rate)
        if (_isPlaying.value) {
            // Restart current page with new rate
            readCurrentPage()
        }
    }

    fun release() {
        readJob?.cancel()
        cachedPagesText = null
        abandonAudioFocusSafely()
        tts?.stop()
        tts?.shutdown()
        tts = null
        isInitialized = false
    }
}
