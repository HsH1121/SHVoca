package com.shvoca.app.ui

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.shvoca.app.BuildConfig
import com.shvoca.app.R
import com.shvoca.app.data.KanjiDatabase
import com.shvoca.app.data.KanjiWord
import com.shvoca.app.ui.theme.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private data class ParsedWord(val kanji: String, val furigana: String, val meaning: String)
// TextSelect: OCR로 인식된 텍스트 중 Gemini로 보낼 부분을 사용자가 직접 고르는 단계.
// 드래그로 원하는 부분만 선택하거나, 우측 상단 '전체 선택'으로 전체를 보낼 수 있다.
private enum class Phase { Pick, Recognizing, TextSelect, Parsing }

private fun createImageUri(context: Context): Uri {
    val dir = File(context.cacheDir, "images").also { it.mkdirs() }
    val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "com.shvoca.app.fileprovider", file)
}

private fun buildRecognizer(languageType: String): TextRecognizer = when (languageType) {
    "일본어" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    "중국어", "한자" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
}

private suspend fun recognizeText(recognizer: TextRecognizer, image: InputImage): String =
    suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { cont.resume(it.text) }
            .addOnFailureListener { cont.resumeWithException(it) }
    }

private suspend fun runOcr(context: Context, uri: Uri, languageType: String): String {
    val stream = context.contentResolver.openInputStream(uri)
    val bitmap = BitmapFactory.decodeStream(stream)
    stream?.close()
    val image = InputImage.fromBitmap(bitmap, 0)

    // 대상 언어 인식기와 한글 인식기를 각각 돌려서 합친다 —
    // ML Kit 인식기는 스크립트 하나만 처리하므로, 뜻으로 같이 적혀있는 한글은 별도로 인식해야 함.
    val mainText = recognizeText(buildRecognizer(languageType), image)
    val koreanText = recognizeText(TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()), image)
    return listOf(mainText, koreanText).filter { it.isNotBlank() }.joinToString("\n")
}

// 프롬프트 구성과 Gemini 호출은 백엔드(HF Space)로 옮겼다 — 클라이언트에 API 키를 두지 않기 위함.
private suspend fun parseWithBackend(languageType: String, ocrText: String): List<ParsedWord> =
    withContext(Dispatchers.IO) {
        val url = URL("${BuildConfig.BACKEND_BASE_URL}/api/v1/parse-words")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 30_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("X-App-Secret", BuildConfig.BACKEND_APP_SECRET)
        }
        try {
            val body = JSONObject().apply {
                put("languageType", languageType)
                put("ocrText", ocrText)
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext emptyList()

            val raw = connection.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("words")
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val furiganaArr = obj.optJSONArray("furigana")
                val furigana = (0 until (furiganaArr?.length() ?: 0))
                    .mapNotNull { furiganaArr?.optString(it)?.takeIf { s -> s.isNotBlank() } }
                    .joinToString("|")
                ParsedWord(
                    kanji    = obj.optString("kanji"),
                    furigana = furigana,
                    meaning  = obj.optString("meaning")
                )
            }.filter { it.kanji.isNotBlank() || it.meaning.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        } finally {
            connection.disconnect()
        }
    }

// 사진 선택/OCR/Gemini 파싱을 담은 콘텐츠 — BottomSheet에서 사용.
// 파싱이 끝나면 onParsed로 결과를 넘기고, 실제 단어 조정은 별도의 전체화면(PhotoWordReviewScreen)에서 진행한다.
@Composable
fun PhotoWordAddContent(
    language: String,
    onParsed: (languageType: String, words: List<Triple<String, String, String>>) -> Unit
) {
    val context = LocalContext.current
    val scope   = rememberCoroutineScope()
    val db      = remember { KanjiDatabase.getInstance(context.applicationContext) }
    val book    by db.kanjiDao().getBookByName(language).collectAsState(initial = null)
    val langType = book?.languageType ?: "영어"

    var phase       by remember { mutableStateOf<Phase>(Phase.Pick) }
    var cameraUri   by remember { mutableStateOf<Uri?>(null) }
    var errorMsg    by remember { mutableStateOf<String?>(null) }
    var ocrField    by remember { mutableStateOf(TextFieldValue("")) }

    fun processUri(uri: Uri) {
        phase = Phase.Recognizing
        scope.launch {
            try {
                val ocrText = runOcr(context, uri, langType)
                if (ocrText.isBlank()) { errorMsg = "텍스트를 인식하지 못했습니다."; phase = Phase.Pick; return@launch }
                // 아무것도 선택 안 된 상태로 시작 — 드래그로 고르거나 '전체 선택'을 눌러야 다음으로 넘어간다.
                ocrField = TextFieldValue(ocrText)
                phase = Phase.TextSelect
            } catch (e: Exception) {
                errorMsg = e.message ?: "오류가 발생했습니다."
                phase = Phase.Pick
            }
        }
    }

    fun confirmSelection() {
        val range = ocrField.selection
        val selectedText = ocrField.text.substring(minOf(range.start, range.end), maxOf(range.start, range.end))
        if (selectedText.isBlank()) return
        phase = Phase.Parsing
        scope.launch {
            try {
                val words = parseWithBackend(langType, selectedText)
                if (words.isEmpty()) { errorMsg = "단어를 파싱하지 못했습니다."; phase = Phase.Pick; return@launch }
                onParsed(langType, words.map { Triple(it.kanji, it.furigana, it.meaning) })
            } catch (e: Exception) {
                errorMsg = e.message ?: "오류가 발생했습니다."
                phase = Phase.Pick
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { processUri(it) }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri?.let { processUri(it) }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val uri = createImageUri(context)
            cameraUri = uri
            cameraLauncher.launch(uri)
        }
    }

    when (phase) {
        Phase.Pick       -> PickPhase(
            errorMsg  = errorMsg,
            onGallery = { errorMsg = null; galleryLauncher.launch("image/*") },
            onCamera  = { errorMsg = null; cameraPermission.launch(Manifest.permission.CAMERA) }
        )
        Phase.Recognizing -> LoadingPhase("텍스트 인식 중...")
        Phase.TextSelect  -> TextSelectPhase(
            value       = ocrField,
            onValueChange = { ocrField = it },
            onSelectAll = { ocrField = ocrField.copy(selection = TextRange(0, ocrField.text.length)) },
            onCancel    = { phase = Phase.Pick },
            onConfirm   = { confirmSelection() }
        )
        Phase.Parsing     -> LoadingPhase("단어 인식 중...")
    }
}

@Composable
private fun PickPhase(errorMsg: String?, onGallery: () -> Unit, onCamera: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (errorMsg != null) {
            Text(errorMsg, color = Red, fontSize = 13.sp, modifier = Modifier.padding(bottom = 16.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(
                onClick = onGallery,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
                modifier = Modifier.weight(1f).height(80.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Photo, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("갤러리", fontSize = 13.sp)
                }
            }
            OutlinedButton(
                onClick = onCamera,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                modifier = Modifier.weight(1f).height(80.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("카메라", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun LoadingPhase(message: String = "단어 인식 중...") {
    Box(
        modifier = Modifier.fillMaxWidth().height(180.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Gold)
            Spacer(Modifier.height(16.dp))
            Text(message, color = Muted, fontSize = 14.sp)
        }
    }
}

// OCR로 인식된 전체 텍스트를 보여주고, 그중 Gemini로 보낼 부분만 고르게 하는 단계.
// readOnly TextField라 편집은 안 되지만 드래그 선택(TextFieldValue.selection)은 그대로 동작한다.
@Composable
private fun TextSelectPhase(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onSelectAll: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val hasSelection = value.selection.start != value.selection.end

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Gemini로 보낼 부분만 드래그로 선택하세요",
                color = Muted, fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onSelectAll) {
                Text("전체 선택", color = Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = true,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp, max = 260.dp)
                .verticalScroll(rememberScrollState()),
            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Gold, unfocusedBorderColor = Line,
                focusedTextColor = Ink, unfocusedTextColor = Ink,
                cursorColor = Gold,
                focusedContainerColor = Paper, unfocusedContainerColor = Paper
            )
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onCancel,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                modifier = Modifier.height(52.dp)
            ) { Text("다시 선택") }
            Button(
                onClick = onConfirm,
                enabled = hasSelection,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
                modifier = Modifier.weight(1f).height(52.dp)
            ) { Text("선택한 부분으로 계속하기", fontWeight = FontWeight.Bold) }
        }
    }
}

// 파싱된 단어를 확인/수정하는 전체화면 페이지. 상단 '+'로 단어 추가, 카드에서 개별 삭제가 가능하다.
// 단어장 -> 단어 목록과 동일하게, 단어 목록 위에 뜨는 다이얼로그가 아니라 완전히 독립된 화면으로 동작한다.
@Composable
fun PhotoWordReviewScreen(
    language: String,
    languageType: String,
    initialWords: List<Triple<String, String, String>>,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope   = rememberCoroutineScope()
    val db      = remember { KanjiDatabase.getInstance(context.applicationContext) }

    var editWords by remember { mutableStateOf(initialWords) }
    var selected  by remember { mutableStateOf(List(initialWords.size) { true }) }

    val selectedCount = selected.count { it }
    val (label1, label2) = when (languageType) {
        "일본어" -> "단어" to "후리가나"
        "중국어" -> "단어" to "병음"
        "한자"   -> "한자" to "음"
        else     -> "단어" to "발음"
    }

    fun removeWord(idx: Int) {
        editWords = editWords.toMutableList().also { it.removeAt(idx) }
        selected  = selected.toMutableList().also { it.removeAt(idx) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Paper)
            .statusBarsPadding()
            .padding(top = 32.dp, bottom = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_left),
                    contentDescription = "뒤로",
                    tint = Ink,
                    modifier = Modifier.size(26.4.dp)
                )
            }
            Text(
                "단어 확인",
                color = Ink,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = {
                editWords = editWords + Triple("", "", "")
                selected  = selected + true
            }) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "단어 추가",
                    tint = Ink
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "${editWords.size}개 단어 인식됨 · ${selectedCount}개 선택",
            color = Muted, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(Modifier.height(14.dp))
        val listState = rememberLazyListState()
        Box(Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 26.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(editWords) { idx, word ->
                    ParsedWordCard(
                        languageType = languageType,
                        word = word, selected = selected[idx],
                        label1 = label1, label2 = label2,
                        onToggle = { selected = selected.toMutableList().also { it[idx] = !it[idx] } },
                        onChange = { t -> editWords = editWords.toMutableList().also { it[idx] = t } },
                        onDelete = { removeWord(idx) }
                    )
                }
            }
            VerticalScrollbar(listState)
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                val toInsert = editWords.zip(selected)
                    .filter { (_, sel) -> sel }
                    .map { (w, _) -> KanjiWord(language = language, kanji = w.first, furigana = w.second, meaning = w.third) }
                scope.launch {
                    db.kanjiDao().insertAll(toInsert)
                    onBack()
                }
            },
            enabled = selectedCount > 0,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
            modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 20.dp)
        ) { Text("${selectedCount}개 추가") }
    }
}

@Composable
private fun ParsedWordCard(
    languageType: String,
    word: Triple<String, String, String>,
    selected: Boolean,
    label1: String,
    label2: String,
    onToggle: () -> Unit,
    onChange: (Triple<String, String, String>) -> Unit,
    onDelete: () -> Unit
) {
    val isJapanese = languageType == "일본어"
    var readings by remember {
        mutableStateOf(
            if (isJapanese)
                word.second.split("|").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            else listOf(word.second)
        )
    }

    fun notifyReadings(newReadings: List<String>) {
        readings = newReadings
        onChange(word.copy(second = newReadings.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("|")))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) CardBg else Line.copy(alpha = 0.3f))
            .border(1.dp, if (selected) Line else Line.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = selected, onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(checkedColor = Gold, uncheckedColor = Muted)
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WordField(label1, word.first) { onChange(word.copy(first = it)) }
            if (isJapanese) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label2, color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "후리가나 추가",
                        tint = Ink,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { notifyReadings(readings + "") }
                    )
                }
                readings.forEachIndexed { i, value ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = value,
                            onValueChange = { new ->
                                notifyReadings(readings.toMutableList().also { it[i] = new })
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            shape = RoundedCornerShape(8.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Gold, unfocusedBorderColor = Line,
                                focusedTextColor = Ink, unfocusedTextColor = Ink,
                                cursorColor = Gold,
                                focusedContainerColor = Paper, unfocusedContainerColor = Paper
                            ),
                            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp),
                            modifier = Modifier.weight(1f)
                        )
                        if (readings.size > 1) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "×", color = Muted, fontSize = 18.sp,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { notifyReadings(readings.toMutableList().also { it.removeAt(i) }) }
                            )
                        }
                    }
                }
            } else {
                WordField(label2, word.second) { onChange(word.copy(second = it)) }
            }
            WordField("뜻", word.third) { onChange(word.copy(third = it)) }
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            painter = painterResource(R.drawable.ic_delete),
            contentDescription = "단어 삭제",
            tint = Red,
            modifier = Modifier
                .size(18.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDelete() }
        )
    }
}

@Composable
private fun WordField(label: String, value: String, onChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = value, onValueChange = onChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            shape = RoundedCornerShape(8.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Gold, unfocusedBorderColor = Line,
                focusedTextColor = Ink, unfocusedTextColor = Ink,
                cursorColor = Gold,
                focusedContainerColor = Paper, unfocusedContainerColor = Paper
            ),
            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
