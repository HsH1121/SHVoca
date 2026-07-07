package com.shvoca.app.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.min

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

private class WavAudio(
    val pcm: ByteArray,
    val sampleRate: Int,
    val channelCount: Int,
    val bitsPerSample: Int
)

// TextToSpeech#synthesizeToFile가 만든 WAV에서 PCM 데이터와 포맷을 추출한다.
// (엔진마다 fmt 청크 뒤에 추가 청크가 붙을 수 있어 고정 44바이트 헤더를 가정하지 않고 청크를 순회한다.)
private fun parseWav(bytes: ByteArray): WavAudio? {
    if (bytes.size < 12) return null
    fun u32(off: Int) = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8) or
        ((bytes[off + 2].toInt() and 0xFF) shl 16) or ((bytes[off + 3].toInt() and 0xFF) shl 24)
    fun u16(off: Int) = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)

    if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null

    var offset = 12
    var sampleRate = 0
    var channelCount = 0
    var bitsPerSample = 0
    var dataOffset = -1
    var dataSize = 0

    while (offset + 8 <= bytes.size) {
        val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
        val chunkSize = u32(offset + 4)
        val chunkDataStart = offset + 8
        if (chunkDataStart + chunkSize > bytes.size) break
        when (chunkId) {
            "fmt " -> {
                channelCount = u16(chunkDataStart + 2)
                sampleRate = u32(chunkDataStart + 4)
                bitsPerSample = u16(chunkDataStart + 14)
            }
            "data" -> {
                dataOffset = chunkDataStart
                dataSize = chunkSize
            }
        }
        offset = chunkDataStart + chunkSize + (chunkSize and 1)
    }

    if (dataOffset < 0 || sampleRate == 0 || channelCount == 0 || bitsPerSample == 0) return null
    val end = min(dataOffset + dataSize, bytes.size)
    return WavAudio(bytes.copyOfRange(dataOffset, end), sampleRate, channelCount, bitsPerSample)
}

class VocabTts(
    private val context: Context,
    private val engine: TextToSpeech,
    private val onSynthesisError: (String) -> Unit = {}
) {
    private var utteranceSeq = 0
    private val waiters = mutableMapOf<String, CancellableContinuation<Unit>>()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // 합성은 항상 기본 속도로 하고, 실제 배속은 AudioTrack 재생 단계에서만 적용한다.
    // 이렇게 하면 재생 도중에도 이미 만들어진 오디오의 재생 속도를 즉시 바꿀 수 있다.
    @Volatile private var currentSpeed = 1.0f
    @Volatile private var activeTrack: AudioTrack? = null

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

    // 현재 재생 중인 음성이 있다면 그 자리에서 즉시 배속을 반영한다.
    fun setSpeed(rate: Float) {
        currentSpeed = rate
        activeTrack?.let {
            try {
                it.playbackParams = PlaybackParams().setSpeed(rate).setPitch(1f)
            } catch (_: IllegalStateException) {
                // 트랙이 막 release된 직후일 수 있음 — 다음 발화부터 반영됨
            } catch (_: IllegalArgumentException) {
                // 기기가 지원하지 않는 배속이면 크래시 대신 무시하고 직전 배속을 유지한다.
            }
        }
    }

    fun speakWord(word: String, reading: String?, languageType: String, rate: Float) {
        setSpeed(rate)
        scope.launch { speakAndAwait(pronounceableWord(word, reading, languageType), localeFor(languageType)) }
    }

    fun speakMeaning(meaning: String, rate: Float) {
        setSpeed(rate)
        scope.launch { speakAndAwait(meaning, Locale.KOREAN) }
    }

    // 자동 재생 간격을 음성 출력이 완전히 끝난 시점부터 세기 위해 재생 완료까지 대기한다.
    suspend fun speakWordAndAwaitDone(word: String, reading: String?, languageType: String, rate: Float) {
        setSpeed(rate)
        speakAndAwait(pronounceableWord(word, reading, languageType), localeFor(languageType))
    }

    suspend fun speakMeaningAndAwaitDone(meaning: String, rate: Float) {
        setSpeed(rate)
        speakAndAwait(meaning, Locale.KOREAN)
    }

    fun stop() {
        waiters.keys.toList().forEach { resumeWaiter(it) }
        engine.stop()
        activeTrack?.let {
            try { it.stop() } catch (_: IllegalStateException) {}
            it.release()
        }
        activeTrack = null
    }

    fun release() {
        scope.cancel()
    }

    private suspend fun speakAndAwait(text: String, locale: Locale) {
        if (text.isBlank()) return
        val wav = withContext(Dispatchers.IO) { synthesizeToWav(text, locale) } ?: return
        withContext(Dispatchers.IO) { playAndAwaitDone(wav) }
    }

    private suspend fun synthesizeToWav(text: String, locale: Locale): WavAudio? {
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            onSynthesisError("이 언어는 현재 음성 엔진에서 지원되지 않습니다")
            return null
        }

        val file = File.createTempFile("vocab_tts_${utteranceSeq++}_", ".wav", context.cacheDir)
        val utteranceId = file.name
        try {
            var synthesisFailed = false
            suspendCancellableCoroutine<Unit> { cont ->
                waiters[utteranceId] = cont
                cont.invokeOnCancellation { waiters.remove(utteranceId) }
                val queued = engine.synthesizeToFile(text, null, file, utteranceId)
                if (queued == TextToSpeech.ERROR) {
                    synthesisFailed = true
                    waiters.remove(utteranceId)
                    if (cont.isActive) cont.resume(Unit)
                }
            }
            if (synthesisFailed || !file.exists() || file.length() == 0L) {
                onSynthesisError("발음을 재생하지 못했습니다")
                return null
            }
            val wav = parseWav(file.readBytes())
            if (wav == null) onSynthesisError("발음을 재생하지 못했습니다")
            return wav
        } finally {
            file.delete()
        }
    }

    private suspend fun playAndAwaitDone(wav: WavAudio) {
        val channelConfig = if (wav.channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val encoding = if (wav.bitsPerSample == 8) AudioFormat.ENCODING_PCM_8BIT else AudioFormat.ENCODING_PCM_16BIT
        val bytesPerFrame = wav.channelCount * (wav.bitsPerSample / 8)
        if (bytesPerFrame == 0 || wav.pcm.isEmpty()) return
        val totalFrames = wav.pcm.size / bytesPerFrame

        // MODE_STREAM을 쓴다. MODE_STATIC 트랙은 재생 중 setPlaybackParams(배속 변경)를 호출하면
        // 재생 위치가 버퍼 맨 앞으로 리셋돼 처음부터 다시 재생되기 때문이다. STREAM 모드는 재생 중
        // 배속을 바꿔도 현재 위치에서 속도만 바뀐다.
        val minBuf = AudioTrack.getMinBufferSize(wav.sampleRate, channelConfig, encoding)
        val bufferSize = if (minBuf > 0) minBuf * 2 else bytesPerFrame * wav.sampleRate

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(wav.sampleRate)
                    .setChannelMask(channelConfig)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        try {
            try {
                track.playbackParams = PlaybackParams().setSpeed(currentSpeed).setPitch(1f)
            } catch (_: IllegalArgumentException) {
                // 기기가 지원하지 않는 배속이면 기본 속도(1.0)로 재생한다.
            }
            activeTrack = track
            track.play()
            // write는 블로킹이므로(내부 버퍼가 빌 때까지 대기) IO 디스패처에서 호출된다.
            var offset = 0
            while (offset < wav.pcm.size && coroutineContext.isActive) {
                val n = track.write(wav.pcm, offset, wav.pcm.size - offset)
                if (n <= 0) break
                offset += n
            }
            // 마지막까지 써넣은 뒤, 내부 버퍼에 남은 오디오가 다 재생될 때까지 대기한다.
            while (track.playState == AudioTrack.PLAYSTATE_PLAYING &&
                track.playbackHeadPosition < totalFrames && coroutineContext.isActive) {
                delay(20)
            }
        } finally {
            if (activeTrack === track) activeTrack = null
            try { track.stop() } catch (_: IllegalStateException) {}
            track.release()
        }
    }
}

private const val GOOGLE_TTS_ENGINE = "com.google.android.tts"

class VocabTtsState(
    val tts: VocabTts?,
    val usingFallbackEngine: Boolean,
    // 구글 TTS/기기 기본 엔진이 모두 초기화에 실패해 음성 재생 자체를 쓸 수 없는 경우.
    val unavailable: Boolean,
    // 특정 단어 합성/재생 실패 시 잠깐 보여줄 메시지. clearError()로 직접 닫는다.
    val lastError: String?,
    val clearError: () -> Unit
)

@Composable
fun rememberVocabTts(): VocabTtsState {
    val context = LocalContext.current
    var tts by remember { mutableStateOf<VocabTts?>(null) }
    var usingFallbackEngine by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        var vocabTts: VocabTts? = null
        var fellBack = false

        // 기기 기본 TTS 엔진(예: 삼성 TTS)은 일본어/중국어 보이스가 없으면 시스템 언어(한국어)로
        // 조용히 대체해 한자를 한국어 음으로 읽어버리는 경우가 있다. 언어 지원이 넓은 구글 TTS
        // 엔진을 우선 사용하고, 기기에 설치돼 있지 않을 때만 기본 엔진으로 폴백한다.
        fun onInit(status: Int) {
            if (status == TextToSpeech.SUCCESS) {
                vocabTts = VocabTts(context.applicationContext, engine!!) { message -> lastError = message }
                tts = vocabTts
                if (fellBack) usingFallbackEngine = true
            } else if (!fellBack) {
                fellBack = true
                engine = TextToSpeech(context, ::onInit)
            } else {
                // 폴백 엔진마저 초기화에 실패 — 이 기기에서는 음성 재생을 아예 쓸 수 없다.
                unavailable = true
            }
        }

        engine = TextToSpeech(context, ::onInit, GOOGLE_TTS_ENGINE)

        onDispose {
            tts = null
            vocabTts?.release()
            engine?.stop()
            engine?.shutdown()
        }
    }

    return VocabTtsState(tts, usingFallbackEngine, unavailable, lastError) { lastError = null }
}
