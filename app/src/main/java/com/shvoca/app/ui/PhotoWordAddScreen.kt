package com.shvoca.app.ui

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.shvoca.app.BuildConfig
import com.shvoca.app.R
import com.shvoca.app.data.KanjiDatabase
import com.shvoca.app.data.KanjiWord
import com.shvoca.app.ui.theme.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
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

private data class ParsedWord(val kanji: String, val furigana: String, val meaning: String, val variant: String? = null)
// 원본 사진 위에서 사용자가 손으로 칠한(드래그) 영역과 겹치는지 판정하는 단위 — 줄(Line) 단위로 자른다.
// box는 원본 비트맵 픽셀 좌표계 기준. PhotoAreaSelectScreen이 다른 화면(MainActivity)에서
// state로 들고 있어야 해서 private로 두지 않는다.
data class OcrChunk(val text: String, val box: Rect)
// 검토 화면에서 편집 중인 단어 한 건. variant(간체/번체)는 Gemini가 판단해서 채워주고,
// 구분이 없거나 애매한 경우 null로 둔다 — MainActivity가 화면 간 상태로 들고 있어야 해서 private로 두지 않는다.
data class DraftWord(val kanji: String, val furigana: String, val meaning: String, val variant: String? = null)
private enum class Phase { Pick, Recognizing }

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

private suspend fun recognizeStructured(recognizer: TextRecognizer, image: InputImage): Text =
    suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { cont.resume(it) }
            .addOnFailureListener { cont.resumeWithException(it) }
    }

// 블록 -> 줄 단위로 쪼갠다. 단어 단위까지 내려가면 조각이 너무 잘게 쪼개져서 손가락으로
// 정확히 짚기 어려우므로, 손으로 칠하는 UX에는 줄 단위가 적당하다.
private fun Text.toChunks(): List<OcrChunk> =
    textBlocks.flatMap { it.lines }.mapNotNull { line ->
        line.boundingBox?.let { OcrChunk(line.text, it) }
    }

// 겹치는 정도 = 교집합 면적 / 더 작은 박스 면적. 완전히 같은 자리에 겹치든(=1.0에 가까움)
// 한쪽 끝만 살짝 겹치든 상관없이, 더 작은 쪽 기준으로 얼마나 잡아먹혔는지를 본다.
private fun overlapRatio(a: Rect, b: Rect): Float {
    val intersection = Rect(a)
    if (!intersection.intersect(b)) return 0f
    val overlapArea = intersection.width().toFloat() * intersection.height()
    val smallerArea = minOf(a.width() * a.height(), b.width() * b.height()).toFloat()
    return if (smallerArea <= 0f) 0f else overlapArea / smallerArea
}

// "123"+"234" 처럼 겹치는 조각을 한 문자열로 합친다. 한쪽이 다른 쪽을 통째로 포함하면
// 긴 쪽만 쓰고, 아니면 leading의 끝부분과 trailing의 앞부분이 겹치는 구간을 찾아 한 번만
// 남긴다("123" + "234" -> "1234"). 겹치는 구간을 못 찾으면(오검출 등) 그냥 띄어서 이어붙인다.
private fun stitchOverlapText(leading: String, trailing: String): String {
    if (leading.isBlank()) return trailing
    if (trailing.isBlank()) return leading
    if (leading.contains(trailing)) return leading
    if (trailing.contains(leading)) return trailing
    for (len in minOf(leading.length, trailing.length) downTo 1) {
        if (leading.regionMatches(leading.length - len, trailing, 0, len)) {
            return leading + trailing.substring(len)
        }
    }
    return "$leading $trailing"
}

// 겹치는 정도가 임계값 이상인 청크 쌍을 하나로 합친다. OCR이 한 줄을 여러 겹치는 조각으로
// 쪼개서 내놓는 경우(예: "1234"가 "123"/"234" 두 줄로 갈라짐) 대비. 합친 결과가 또 다른
// 청크와 겹칠 수 있어서(3개 이상 이어진 파편) 더 이상 합칠 게 없을 때까지 반복한다.
private const val CHUNK_OVERLAP_MERGE_THRESHOLD = 0.3f

private fun mergeOverlappingChunks(chunks: List<OcrChunk>): List<OcrChunk> {
    var current = chunks
    while (true) {
        var pairToMerge: Pair<Int, Int>? = null
        outer@ for (i in current.indices) {
            for (j in i + 1 until current.size) {
                if (overlapRatio(current[i].box, current[j].box) >= CHUNK_OVERLAP_MERGE_THRESHOLD) {
                    pairToMerge = i to j
                    break@outer
                }
            }
        }
        val (i, j) = pairToMerge ?: return current
        val a = current[i]
        val b = current[j]
        // 왼쪽(또는 같은 왼쪽이면 위쪽)에 있는 쪽을 leading으로 삼아야 텍스트 스티칭 순서가 맞는다.
        val (leading, trailing) = if (a.box.left < b.box.left || (a.box.left == b.box.left && a.box.top <= b.box.top))
            a to b else b to a
        val merged = OcrChunk(
            text = stitchOverlapText(leading.text, trailing.text),
            box = Rect(a.box).apply { union(b.box) }
        )
        current = current.filterIndexed { idx, _ -> idx != i && idx != j } + merged
    }
}

private suspend fun runOcr(context: Context, uri: Uri, languageType: String): Pair<Bitmap, List<OcrChunk>> {
    val stream = context.contentResolver.openInputStream(uri)
    val bitmap = BitmapFactory.decodeStream(stream)
    stream?.close()
    val image = InputImage.fromBitmap(bitmap, 0)

    // 대상 언어 인식기와 한글 인식기를 각각 돌려서 합친다 —
    // ML Kit 인식기는 스크립트 하나만 처리하므로, 뜻으로 같이 적혀있는 한글은 별도로 인식해야 함.
    val mainResult = recognizeStructured(buildRecognizer(languageType), image)
    val koreanResult = recognizeStructured(TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()), image)

    // 겹치는 파편을 먼저 합친 뒤, 화면상 위치(위->아래, 왼쪽->오른쪽) 순서로 정렬해서
    // 나중에 선택된 조각들을 이어붙였을 때 원문 순서와 자연스럽게 맞도록 한다.
    val chunks = mergeOverlappingChunks(mainResult.toChunks() + koreanResult.toChunks())
        .sortedWith(compareBy({ it.box.top }, { it.box.left }))
    return bitmap to chunks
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
                    meaning  = obj.optString("meaning"),
                    variant  = obj.optString("variant").ifBlank { null }
                )
            }.filter { it.kanji.isNotBlank() || it.meaning.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        } finally {
            connection.disconnect()
        }
    }

// 사진 선택/OCR을 담은 콘텐츠 — BottomSheet에서 사용. OCR이 끝나면 onReadyForAreaSelect로
// 비트맵/인식 결과를 넘기고, 영역 선택은 별도의 전체화면(PhotoAreaSelectScreen)에서 진행한다
// (바텀시트 안에서는 손가락으로 정밀하게 칠하기 어렵기 때문).
@Composable
fun PhotoWordAddContent(
    language: String,
    onReadyForAreaSelect: (languageType: String, bitmap: Bitmap, chunks: List<OcrChunk>) -> Unit
) {
    val context = LocalContext.current
    val scope   = rememberCoroutineScope()
    val db      = remember { KanjiDatabase.getInstance(context.applicationContext) }
    val book    by db.kanjiDao().getBookByName(language).collectAsState(initial = null)
    val langType = book?.languageType ?: "영어"

    var phase       by remember { mutableStateOf<Phase>(Phase.Pick) }
    var cameraUri   by remember { mutableStateOf<Uri?>(null) }
    var errorMsg    by remember { mutableStateOf<String?>(null) }

    fun processUri(uri: Uri) {
        phase = Phase.Recognizing
        scope.launch {
            try {
                val (bitmap, chunks) = runOcr(context, uri, langType)
                if (chunks.isEmpty()) { errorMsg = "텍스트를 인식하지 못했습니다."; phase = Phase.Pick; return@launch }
                onReadyForAreaSelect(langType, bitmap, chunks)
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
        Phase.Pick        -> PickPhase(
            errorMsg  = errorMsg,
            onGallery = { errorMsg = null; galleryLauncher.launch("image/*") },
            onCamera  = { errorMsg = null; cameraPermission.launch(Manifest.permission.CAMERA) }
        )
        Phase.Recognizing -> LoadingPhase("텍스트 인식 중...")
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

// 원본 사진을 보여주고, 그 위를 손가락으로 칠한(드래그) 영역과 겹치는 인식 줄만 골라
// Gemini로 보낼 수 있게 하는 전체화면 페이지. PhotoWordReviewScreen과 동일하게 바텀시트가
// 아니라 완전히 독립된 화면으로 떠서, 손가락으로 정밀하게 칠할 수 있을 만큼 사진을 넓게 보여준다.
// 파싱까지 이 화면에서 끝내고, 끝나면 onParsed로 결과를 넘긴다.
@Composable
fun PhotoAreaSelectScreen(
    languageType: String,
    bitmap: Bitmap,
    chunks: List<OcrChunk>,
    onBack: () -> Unit,
    onParsed: (languageType: String, words: List<DraftWord>) -> Unit
) {
    BackHandler { onBack() }

    val scope = rememberCoroutineScope()
    var selected  by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var isParsing by remember { mutableStateOf(false) }
    var errorMsg  by remember { mutableStateOf<String?>(null) }

    fun confirmSelection() {
        val ocrText = chunks.filterIndexed { i, _ -> i in selected }.joinToString("\n") { it.text }
        if (ocrText.isBlank()) return
        isParsing = true
        errorMsg = null
        scope.launch {
            try {
                val words = parseWithBackend(languageType, ocrText)
                if (words.isEmpty()) { errorMsg = "단어를 파싱하지 못했습니다."; isParsing = false; return@launch }
                onParsed(languageType, words.map { DraftWord(it.kanji, it.furigana, it.meaning, it.variant) })
            } catch (e: Exception) {
                errorMsg = e.message ?: "오류가 발생했습니다."
                isParsing = false
            }
        }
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
                "영역 선택",
                color = Ink,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(14.dp))
        if (isParsing) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                LoadingPhase("단어 인식 중...")
            }
        } else {
            AreaSelectBody(
                bitmap    = bitmap,
                chunks    = chunks,
                selected  = selected,
                errorMsg  = errorMsg,
                onAddToSelection = { indices -> selected = selected + indices },
                onSelectAll = { selected = chunks.indices.toSet() },
                onConfirm   = { confirmSelection() },
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)
            )
        }
    }
}

// 사진은 ContentScale.Fit과 동일하게 가로/세로 비율을 유지한 채 축소해서 그리고,
// 칠한 좌표를 다시 원본 비트맵 좌표로 환산해 박스 히트테스트를 한다.
@Composable
private fun AreaSelectBody(
    bitmap: Bitmap,
    chunks: List<OcrChunk>,
    selected: Set<Int>,
    errorMsg: String?,
    onAddToSelection: (Set<Int>) -> Unit,
    onSelectAll: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "인식할 부분을 칠하세요.",
                color = Muted, fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onSelectAll) {
                Text("전체 선택", color = Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Line.copy(alpha = 0.15f))
        ) {
            val maxWidthPx  = with(density) { maxWidth.toPx() }
            val maxHeightPx = with(density) { maxHeight.toPx() }
            val scale = minOf(maxWidthPx / bitmap.width, maxHeightPx / bitmap.height)
            val offsetX = (maxWidthPx - bitmap.width * scale) / 2f
            val offsetY = (maxHeightPx - bitmap.height * scale) / 2f

            fun hitTest(screenX: Float, screenY: Float): Int? {
                val bx = (screenX - offsetX) / scale
                val by = (screenY - offsetY) / scale
                return chunks.indexOfFirst { it.box.contains(bx.toInt(), by.toInt()) }.takeIf { it >= 0 }
            }

            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(chunks) {
                        detectTapGestures { offset ->
                            hitTest(offset.x, offset.y)?.let { onAddToSelection(setOf(it)) }
                        }
                    }
                    .pointerInput(chunks) {
                        detectDragGestures { change, _ ->
                            hitTest(change.position.x, change.position.y)?.let { onAddToSelection(setOf(it)) }
                        }
                    }
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                chunks.forEachIndexed { i, chunk ->
                    val topLeft = Offset(offsetX + chunk.box.left * scale, offsetY + chunk.box.top * scale)
                    val size = Size(chunk.box.width() * scale, chunk.box.height() * scale)
                    if (i in selected) {
                        // 실제로 선택된 부분 — 반투명 노랑.
                        drawRect(color = Gold.copy(alpha = 0.45f), topLeft = topLeft, size = size)
                    } else {
                        // 텍스트로 인식은 됐지만 아직 선택 안 된 부분 — 반투명 하양으로
                        // 어디를 칠할 수 있는지 미리 보여준다.
                        drawRect(color = Color.White.copy(alpha = 0.3f), topLeft = topLeft, size = size)
                    }
                }
            }
        }
        if (errorMsg != null) {
            Spacer(Modifier.height(8.dp))
            Text(errorMsg, color = Red, fontSize = 13.sp)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onConfirm,
            enabled = selected.isNotEmpty(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("칠한 부분으로 계속하기", fontWeight = FontWeight.Bold) }
    }
}

// 파싱된 단어를 확인/수정하는 전체화면 페이지. 상단 '+'로 단어 추가, 카드에서 개별 삭제가 가능하다.
// 단어장 -> 단어 목록과 동일하게, 단어 목록 위에 뜨는 다이얼로그가 아니라 완전히 독립된 화면으로 동작한다.
@Composable
fun PhotoWordReviewScreen(
    language: String,
    languageType: String,
    initialWords: List<DraftWord>,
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
                editWords = editWords + DraftWord("", "", "")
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
                    .map { (w, _) -> KanjiWord(language = language, kanji = w.kanji, furigana = w.furigana, meaning = w.meaning, variant = w.variant) }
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
    word: DraftWord,
    selected: Boolean,
    label1: String,
    label2: String,
    onToggle: () -> Unit,
    onChange: (DraftWord) -> Unit,
    onDelete: () -> Unit
) {
    val isJapanese = languageType == "일본어"
    val showVariant = languageType == "한자" || languageType == "중국어"
    var readings by remember {
        mutableStateOf(
            if (isJapanese)
                word.furigana.split("|").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            else listOf(word.furigana)
        )
    }

    fun notifyReadings(newReadings: List<String>) {
        readings = newReadings
        onChange(word.copy(furigana = newReadings.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("|")))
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
            WordField(label1, word.kanji) { onChange(word.copy(kanji = it)) }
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
                WordField(label2, word.furigana) { onChange(word.copy(furigana = it)) }
            }
            WordField("뜻", word.meaning) { onChange(word.copy(meaning = it)) }
            if (showVariant) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("간/번체", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(end = 8.dp))
                    listOf("간체", "번체").forEach { label ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { onChange(word.copy(variant = if (word.variant == label) null else label)) }
                        ) {
                            Checkbox(
                                checked = word.variant == label,
                                onCheckedChange = { checked ->
                                    onChange(word.copy(variant = if (checked) label else null))
                                },
                                colors = CheckboxDefaults.colors(checkedColor = Gold, uncheckedColor = Muted)
                            )
                            Text(label, color = Ink, fontSize = 13.sp)
                        }
                    }
                }
            }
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
