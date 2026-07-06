package com.shvoca.app.tts

import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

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
    fun speakWord(word: String, reading: String?, languageType: String, rate: Float) {
        speak(pronounceableWord(word, reading, languageType), localeFor(languageType), rate)
    }

    fun speakMeaning(meaning: String, rate: Float) {
        speak(meaning, Locale.KOREAN, rate)
    }

    fun stop() = engine.stop()

    private fun speak(text: String, locale: Locale, rate: Float) {
        if (text.isBlank()) return
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) return
        engine.setSpeechRate(rate)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }
}

private const val GOOGLE_TTS_ENGINE = "com.google.android.tts"

@Composable
fun rememberVocabTts(): VocabTts? {
    val context = LocalContext.current
    var tts by remember { mutableStateOf<VocabTts?>(null) }

    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        var fellBack = false

        // 기기 기본 TTS 엔진(예: 삼성 TTS)은 일본어/중국어 보이스가 없으면 시스템 언어(한국어)로
        // 조용히 대체해 한자를 한국어 음으로 읽어버리는 경우가 있다. 언어 지원이 넓은 구글 TTS
        // 엔진을 우선 사용하고, 기기에 설치돼 있지 않을 때만 기본 엔진으로 폴백한다.
        fun onInit(status: Int) {
            if (status == TextToSpeech.SUCCESS) {
                tts = VocabTts(engine!!)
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

    return tts
}
