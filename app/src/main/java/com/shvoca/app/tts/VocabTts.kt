package com.shvoca.app.tts

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

private fun localeFor(languageType: String): Locale = when (languageType) {
    "영어"   -> Locale.US
    "일본어" -> Locale.JAPAN
    "중국어" -> Locale.SIMPLIFIED_CHINESE
    "한자"   -> Locale.KOREAN
    else    -> Locale.KOREAN
}

// 일본어/한자는 원문(한자)만으로는 읽는 법이 모호하므로 저장된 읽기(reading)를 우선 사용한다.
private fun pronounceableWord(word: String, reading: String?, languageType: String): String {
    val readings = reading?.split("|")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    return when (languageType) {
        // 여러 읽기가 있으면 배열 전체를 순서대로 읽는다.
        "일본어" -> if (readings.isNotEmpty()) readings.joinToString(", ") else word
        "한자"   -> readings.firstOrNull() ?: word
        else    -> word
    }
}

class VocabTts(private val engine: TextToSpeech) {
    private var utteranceSeq = 0
    private val waiters = mutableMapOf<String, CancellableContinuation<Unit>>()

    init {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = resumeWaiter(utteranceId)
            override fun onError(utteranceId: String?) = resumeWaiter(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = resumeWaiter(utteranceId)
        })
    }

    private fun resumeWaiter(utteranceId: String?) {
        val cont = utteranceId?.let { waiters.remove(it) } ?: return
        if (cont.isActive) cont.resume(Unit)
    }

    fun speakWord(word: String, reading: String?, languageType: String, rate: Float) {
        speak(pronounceableWord(word, reading, languageType), localeFor(languageType), rate)
    }

    fun speakMeaning(meaning: String, rate: Float) {
        speak(meaning, Locale.KOREAN, rate)
    }

    // 자동 재생 간격을 음성 출력이 완전히 끝난 시점부터 세기 위해 재생 완료까지 대기한다.
    suspend fun speakWordAndAwaitDone(word: String, reading: String?, languageType: String, rate: Float) {
        speakAndAwait(pronounceableWord(word, reading, languageType), localeFor(languageType), rate)
    }

    suspend fun speakMeaningAndAwaitDone(meaning: String, rate: Float) {
        speakAndAwait(meaning, Locale.KOREAN, rate)
    }

    fun stop() {
        waiters.keys.toList().forEach { resumeWaiter(it) }
        engine.stop()
    }

    private fun applyVoiceSettings(locale: Locale, rate: Float): Boolean {
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) return false
        engine.setSpeechRate(rate)
        return true
    }

    private fun speak(text: String, locale: Locale, rate: Float) {
        if (text.isBlank()) return
        if (!applyVoiceSettings(locale, rate)) return
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    private suspend fun speakAndAwait(text: String, locale: Locale, rate: Float) {
        if (text.isBlank()) return
        if (!applyVoiceSettings(locale, rate)) return
        val utteranceId = "vocab_${utteranceSeq++}"
        suspendCancellableCoroutine { cont ->
            waiters[utteranceId] = cont
            cont.invokeOnCancellation { waiters.remove(utteranceId) }
            val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued == TextToSpeech.ERROR) {
                waiters.remove(utteranceId)
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }
}

private const val GOOGLE_TTS_ENGINE = "com.google.android.tts"

class VocabTtsState(val tts: VocabTts?, val usingFallbackEngine: Boolean)

@Composable
fun rememberVocabTts(): VocabTtsState {
    val context = LocalContext.current
    var tts by remember { mutableStateOf<VocabTts?>(null) }
    var usingFallbackEngine by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        var fellBack = false

        // 기기 기본 TTS 엔진(예: 삼성 TTS)은 일본어/중국어 보이스가 없으면 시스템 언어(한국어)로
        // 조용히 대체해 한자를 한국어 음으로 읽어버리는 경우가 있다. 언어 지원이 넓은 구글 TTS
        // 엔진을 우선 사용하고, 기기에 설치돼 있지 않을 때만 기본 엔진으로 폴백한다.
        fun onInit(status: Int) {
            if (status == TextToSpeech.SUCCESS) {
                tts = VocabTts(engine!!)
                if (fellBack) usingFallbackEngine = true
            } else if (!fellBack) {
                fellBack = true
                engine = TextToSpeech(context, ::onInit)
            }
        }

        engine = TextToSpeech(context, ::onInit, GOOGLE_TTS_ENGINE)

        onDispose {
            tts = null
            engine?.stop()
            engine?.shutdown()
        }
    }

    return VocabTtsState(tts, usingFallbackEngine)
}
