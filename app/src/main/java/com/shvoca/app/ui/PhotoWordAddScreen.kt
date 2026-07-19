package com.shvoca.app.ui

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.shvoca.app.BuildConfig
import com.shvoca.app.R
import com.shvoca.app.data.VocabDatabase
import com.shvoca.app.data.VocabWord
import com.shvoca.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

// 사진 자체를 Gemini에 직접 보내 파싱하는 파이프라인. 온디바이스 OCR(ML Kit)을 거치지 않고,
// 사용자가 자른 이미지를 그대로 백엔드로 올려서 Gemini가 이미지를 보고 바로 구조화된 단어
// 목록을 뽑아준다. 이전 OCR 기반 파이프라인은 ui/legacyocr/LegacyOcrPhotoAddScreen.kt에
// 보존되어 있다(현재는 어디에서도 연결하지 않음).

private data class ParsedWord(val word: String, val reading: String, val meaning: String, val variant: String? = null)

// 검토 화면에서 편집 중인 단어 한 건. variant(간체/번체)는 Gemini가 판단해서 채워주고,
// 구분이 없거나 애매한 경우 null로 둔다 — MainActivity가 화면 간 상태로 들고 있어야 해서 private로 두지 않는다.
data class DraftWord(val word: String, val reading: String, val meaning: String, val variant: String? = null)

private fun createImageUri(context: Context): Uri {
    val dir = File(context.cacheDir, "images").also { it.mkdirs() }
    val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "com.shvoca.app.fileprovider", file)
}

// 카메라로 찍은 사진은 EXIF에 회전 정보만 담고 픽셀 자체는 센서 방향 그대로인 경우가 많아,
// BitmapFactory로 그냥 디코드하면 자르기 화면에서 사진이 돌아간 채로 보인다. EXIF 태그를
// 읽어 실제 픽셀을 회전시켜서 눈에 보이는 그대로의 비트맵을 돌려준다.
private fun loadBitmapWithExifOrientation(context: Context, uri: Uri): Bitmap? {
    val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        ?: return null
    val orientation = context.contentResolver.openInputStream(uri)?.use { stream ->
        ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } ?: ExifInterface.ORIENTATION_NORMAL
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (degrees == 0f) return bitmap
    val matrix = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

// 업로드 용량/Gemini 이미지 토큰을 줄이기 위해 긴 변 기준으로 축소한다. 단어장 사진은
// 어차피 작은 글자를 읽는 용도라 이 정도 해상도면 충분하다.
private fun downscaleForUpload(bitmap: Bitmap, maxDimension: Int = 1600): Bitmap {
    val longSide = maxOf(bitmap.width, bitmap.height)
    if (longSide <= maxDimension) return bitmap
    val scale = maxDimension.toFloat() / longSide
    val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
    val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, w, h, true)
}

// 프롬프트 구성과 Gemini 호출은 백엔드(HF Space)로 옮겼다 — 클라이언트에 API 키를 두지 않기 위함.
// 텍스트 대신 이미지를 base64로 실어 보낸다.
private suspend fun parseImageWithBackend(languageType: String, bitmap: Bitmap): List<ParsedWord> =
    withContext(Dispatchers.IO) {
        val url = URL("${BuildConfig.BACKEND_BASE_URL}/api/v1/parse-words-image")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("X-App-Secret", BuildConfig.BACKEND_APP_SECRET)
        }
        try {
            val jpegBytes = ByteArrayOutputStream().use { stream ->
                downscaleForUpload(bitmap).compress(Bitmap.CompressFormat.JPEG, 85, stream)
                stream.toByteArray()
            }
            val body = JSONObject().apply {
                put("languageType", languageType)
                put("imageBase64", Base64.encodeToString(jpegBytes, Base64.NO_WRAP))
                put("mimeType", "image/jpeg")
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext emptyList()

            val raw = connection.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("words")
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val readingArr = obj.optJSONArray("reading")
                val reading = (0 until (readingArr?.length() ?: 0))
                    .mapNotNull { readingArr?.optString(it)?.takeIf { s -> s.isNotBlank() } }
                    .joinToString("|")
                ParsedWord(
                    word    = obj.optString("word"),
                    reading = reading,
                    meaning = obj.optString("meaning"),
                    variant = obj.optString("variant").ifBlank { null }
                )
            }.filter { it.word.isNotBlank() || it.meaning.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        } finally {
            connection.disconnect()
        }
    }

// 사진 선택을 담은 콘텐츠 — BottomSheet에서 사용. 사진을 고르면(OCR 없이) 바로 onReadyForCrop으로
// 넘기고, 자르기는 별도의 전체화면(PhotoCropScreen)에서 진행한다(바텀시트 안에서는 손가락으로
// 정밀하게 자르기 어렵기 때문).
@Composable
fun PhotoWordAddContent(
    language: String,
    onReadyForCrop: (languageType: String, bitmap: Bitmap) -> Unit
) {
    val context = LocalContext.current
    val scope   = rememberCoroutineScope()
    val db      = remember { VocabDatabase.getInstance(context.applicationContext) }
    val book    by db.vocabDao().getBookByName(language).collectAsState(initial = null)
    val langType = book?.languageType ?: "영어"

    var isLoading by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var errorMsg  by remember { mutableStateOf<String?>(null) }

    fun processUri(uri: Uri) {
        isLoading = true
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                loadBitmapWithExifOrientation(context, uri)
            }
            if (bitmap == null) {
                errorMsg = "사진을 불러오지 못했습니다."
                isLoading = false
                return@launch
            }
            onReadyForCrop(langType, bitmap)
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

    if (isLoading) {
        LoadingPhase("사진 불러오는 중...")
    } else {
        PickPhase(
            errorMsg  = errorMsg,
            onGallery = { errorMsg = null; galleryLauncher.launch("image/*") },
            onCamera  = { errorMsg = null; cameraPermission.launch(Manifest.permission.CAMERA) }
        )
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

private enum class CropDragMode { NONE, MOVE, TL, TR, BL, BR }
private const val MIN_CROP_SIZE_PX = 120

// 드래그 한 번(dx, dy, 비트맵 픽셀 단위)을 모드에 맞게 cropRect에 반영한다. 코너를 끌면 그
// 코너만, 안쪽을 끌면 전체를 이동시키고, 항상 최소 크기·이미지 경계 안으로 clamp한다.
private fun applyCropDrag(rect: Rect, mode: CropDragMode, dx: Float, dy: Float, maxW: Int, maxH: Int): Rect =
    when (mode) {
        CropDragMode.MOVE -> {
            val w = rect.width(); val h = rect.height()
            val newLeft = (rect.left + dx).toInt().coerceIn(0, maxOf(0, maxW - w))
            val newTop = (rect.top + dy).toInt().coerceIn(0, maxOf(0, maxH - h))
            Rect(newLeft, newTop, newLeft + w, newTop + h)
        }
        CropDragMode.TL -> Rect(
            (rect.left + dx).toInt().coerceIn(0, maxOf(0, rect.right - MIN_CROP_SIZE_PX)),
            (rect.top + dy).toInt().coerceIn(0, maxOf(0, rect.bottom - MIN_CROP_SIZE_PX)),
            rect.right, rect.bottom
        )
        CropDragMode.TR -> Rect(
            rect.left,
            (rect.top + dy).toInt().coerceIn(0, maxOf(0, rect.bottom - MIN_CROP_SIZE_PX)),
            (rect.right + dx).toInt().coerceIn(minOf(maxW, rect.left + MIN_CROP_SIZE_PX), maxW),
            rect.bottom
        )
        CropDragMode.BL -> Rect(
            (rect.left + dx).toInt().coerceIn(0, maxOf(0, rect.right - MIN_CROP_SIZE_PX)),
            rect.top,
            rect.right,
            (rect.bottom + dy).toInt().coerceIn(minOf(maxH, rect.top + MIN_CROP_SIZE_PX), maxH)
        )
        CropDragMode.BR -> Rect(
            rect.left,
            rect.top,
            (rect.right + dx).toInt().coerceIn(minOf(maxW, rect.left + MIN_CROP_SIZE_PX), maxW),
            (rect.bottom + dy).toInt().coerceIn(minOf(maxH, rect.top + MIN_CROP_SIZE_PX), maxH)
        )
        CropDragMode.NONE -> rect
    }

// 원본 사진을 보여주고, 사용자가 자른 사각형 영역만 잘라서 Gemini(이미지 입력)로 보낼 수
// 있게 하는 전체화면 페이지. 기존 OCR 파이프라인의 PhotoAreaSelectScreen과 같은 자리에서,
// 줄 단위로 칠하는 대신 자유 사각형으로 자르는 형태로 동작한다. 파싱까지 이 화면에서 끝내고,
// 끝나면 onParsed로 결과를 넘긴다.
@Composable
fun PhotoCropScreen(
    languageType: String,
    bitmap: Bitmap,
    onBack: () -> Unit,
    onParsed: (languageType: String, words: List<DraftWord>) -> Unit
) {
    BackHandler { onBack() }

    val scope = rememberCoroutineScope()
    var isParsing by remember { mutableStateOf(false) }
    var errorMsg  by remember { mutableStateOf<String?>(null) }

    fun confirmCrop(cropRect: Rect) {
        isParsing = true
        errorMsg = null
        scope.launch {
            try {
                val cropped = withContext(Dispatchers.Default) {
                    Bitmap.createBitmap(bitmap, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
                }
                val words = parseImageWithBackend(languageType, cropped)
                if (words.isEmpty()) { errorMsg = "단어를 파싱하지 못했습니다."; isParsing = false; return@launch }
                onParsed(languageType, words.map { DraftWord(it.word, it.reading, it.meaning, it.variant) })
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
                "영역 자르기",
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
            CropBody(
                bitmap = bitmap,
                errorMsg = errorMsg,
                onConfirm = { rect -> confirmCrop(rect) },
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)
            )
        }
    }
}

// 뷰(화면에 보여줄 범위)가 작아질수록 그만큼 화면이 확대되어 보이도록, "고정된 전체 사진
// 배율"이 아니라 매번 뷰 사각형 크기 기준으로 배율/오프셋을 계산한다 — 그 사각형이 뷰포트를
// 가득 채우도록 맞추고, 중심이 화면 중앙에 오도록 정렬한다.
private fun computeCropTransform(rect: ComposeRect, viewportW: Float, viewportH: Float): Triple<Float, Float, Float> {
    val w = rect.width.coerceAtLeast(1f)
    val h = rect.height.coerceAtLeast(1f)
    val scale = minOf(viewportW / w, viewportH / h)
    val centerX = rect.left + w / 2f
    val centerY = rect.top + h / 2f
    val offsetX = viewportW / 2f - centerX * scale
    val offsetY = viewportH / 2f - centerY * scale
    return Triple(scale, offsetX, offsetY)
}

private fun Rect.toComposeRectF(): ComposeRect =
    ComposeRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

private fun ComposeRect.unionWith(other: ComposeRect): ComposeRect = ComposeRect(
    left = minOf(left, other.left),
    top = minOf(top, other.top),
    right = maxOf(right, other.right),
    bottom = maxOf(bottom, other.bottom)
)

// Animatable로 뷰 사각형을 다루기 위한 변환기 — Compose Rect에는 기본 제공 VectorConverter가
// 없어서 left/top/right/bottom 4개를 AnimationVector4D로 직접 매핑한다.
private val ComposeRectVectorConverter: TwoWayConverter<ComposeRect, AnimationVector4D> = TwoWayConverter(
    convertToVector = { rect -> AnimationVector4D(rect.left, rect.top, rect.right, rect.bottom) },
    convertFromVector = { vector -> ComposeRect(vector.v1, vector.v2, vector.v3, vector.v4) }
)

private fun cropModeAt(
    point: Offset,
    rect: Rect,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    cornerRadiusPx: Float
): CropDragMode {
    fun toScreen(x: Int, y: Int) = Offset(offsetX + x * scale, offsetY + y * scale)
    val tl = toScreen(rect.left, rect.top)
    val tr = toScreen(rect.right, rect.top)
    val bl = toScreen(rect.left, rect.bottom)
    val br = toScreen(rect.right, rect.bottom)
    fun near(a: Offset, b: Offset, radius: Float): Boolean {
        val dx = a.x - b.x; val dy = a.y - b.y
        return dx * dx + dy * dy <= radius * radius
    }
    return when {
        near(point, tl, cornerRadiusPx) -> CropDragMode.TL
        near(point, tr, cornerRadiusPx) -> CropDragMode.TR
        near(point, bl, cornerRadiusPx) -> CropDragMode.BL
        near(point, br, cornerRadiusPx) -> CropDragMode.BR
        else -> CropDragMode.MOVE
    }
}

// 자르기 사각형(cropRect, 실제 선택 영역)과 화면에 보여줄 뷰 사각형(viewRect)을 분리했다.
// 코너를 끌어 영역을 "늘릴" 때는 viewRect를 그 자리에서 바로 cropRect를 덮도록 넓혀서
// 실시간으로 줌아웃되고, "줄일" 때는 viewRect를 그대로 두어(줄어든 cropRect는 이미 그 안에
// 포함되므로) 화면이 즉시 확대되지 않는다. 손을 떼고 0.5초 뒤에도 다른 드래그가 없으면
// viewRect를 cropRect 크기로 애니메이션으로 좁혀서(줌인) "쫙 딸려오는" 느낌을 만든다.
@Composable
private fun CropBody(
    bitmap: Bitmap,
    errorMsg: String?,
    onConfirm: (Rect) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var cropRect by remember(bitmap) { mutableStateOf(Rect(0, 0, bitmap.width, bitmap.height)) }
    val viewRect = remember(bitmap) {
        Animatable(
            Rect(0, 0, bitmap.width, bitmap.height).toComposeRectF(),
            ComposeRectVectorConverter
        )
    }
    var pendingSnapJob by remember { mutableStateOf<Job?>(null) }

    // 화면이 좁아서 손가락이 화면 가장자리에 닿으면 더 이상 드래그로는 crop 영역을 키울 수
    // 없다. 그래서 핸들을 잡은 채 화면 가장자리 부근에 손가락을 대고 있으면, 움직이지 않아도
    // 그 방향으로 계속 영역이 커지도록(동시에 뷰도 계속 줌아웃되도록) 아래 dragMode/pointerPos를
    // 별도의 프레임 루프가 폴링한다.
    var dragMode by remember { mutableStateOf(CropDragMode.NONE) }
    var pointerPos by remember { mutableStateOf(Offset.Zero) }

    fun growViewToFit(rect: Rect) {
        pendingSnapJob?.cancel()
        val target = viewRect.value.unionWith(rect.toComposeRectF())
        scope.launch { viewRect.snapTo(target) }
    }

    fun scheduleZoomInToFit(rect: Rect) {
        pendingSnapJob = scope.launch {
            delay(500)
            viewRect.animateTo(rect.toComposeRectF(), animationSpec = tween(350))
        }
    }

    Column(modifier = modifier) {
        Text(
            "학습할 부분만 남기고 잘라내세요.",
            color = Muted, fontSize = 12.sp
        )
        Spacer(Modifier.height(12.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Line.copy(alpha = 0.15f))
        ) {
            val maxWidthPx  = with(density) { maxWidth.toPx() }
            val maxHeightPx = with(density) { maxHeight.toPx() }
            val cornerRadiusPx = with(density) { 10.dp.toPx() }
            val (scale, offsetX, offsetY) = computeCropTransform(viewRect.value, maxWidthPx, maxHeightPx)

            val edgeMarginPx = with(density) { 36.dp.toPx() }
            val autoExpandStepPx = with(density) { (500 * 0.7f).dp.toPx() } * (16f / 1000f)

            // 크롭 박스는 화면에 고정한 채, 사진(뷰) 쪽을 손가락 방향으로 옮기거나 확대/축소한다.
            // prevCentroidScreen이 가리키던 비트맵 좌표(focal point)가 curCentroidScreen 위치로
            // 오도록 viewRect를 다시 계산하고, cropRect는 "박스의 화면상 위치가 그대로 유지되도록"
            // 옛 화면 좌표를 새 변환의 역변환으로 풀어서 구한다. 손가락 하나(zoomFactor=1)면 순수
            // 이동, 두 손가락이면 그 중심점 기준 핀치 확대/축소가 된다.
            fun applyPanZoom(prevCentroidScreen: Offset, curCentroidScreen: Offset, rawZoomFactor: Float) {
                pendingSnapJob?.cancel()
                val v = viewRect.value
                val (oldScale, oldOx, oldOy) = computeCropTransform(v, maxWidthPx, maxHeightPx)

                val screenLeft = oldOx + cropRect.left * oldScale
                val screenTop = oldOy + cropRect.top * oldScale
                val screenRight = oldOx + cropRect.right * oldScale
                val screenBottom = oldOy + cropRect.bottom * oldScale

                val focalBmpX = (prevCentroidScreen.x - oldOx) / oldScale
                val focalBmpY = (prevCentroidScreen.y - oldOy) / oldScale

                val minZoom = maxOf(v.width / bitmap.width.toFloat(), v.height / bitmap.height.toFloat())
                val maxZoom = minOf(v.width / MIN_CROP_SIZE_PX.toFloat(), v.height / MIN_CROP_SIZE_PX.toFloat())
                val z = rawZoomFactor.coerceIn(minOf(minZoom, maxZoom), maxOf(minZoom, maxZoom))

                val newScale = oldScale * z
                val newW = v.width / z
                val newH = v.height / z
                var newCenterX = focalBmpX + (maxWidthPx / 2f - curCentroidScreen.x) / newScale
                var newCenterY = focalBmpY + (maxHeightPx / 2f - curCentroidScreen.y) / newScale

                // 사진을 이 스케일로 그렸을 때 "크롭 박스" 화면 영역(screenLeft~Right, Top~Bottom)을
                // 완전히 덮으려면 중심점이 있어야 할 범위 — 뷰포트 전체가 아니라 박스 기준이다.
                // 박스 바깥의 빈 배경은 원래 어둡게 칠해지는 영역이라 사진이 안 닿아도 상관없고,
                // 박스가 세로로 길쭉한 등 뷰포트를 다 채우지 못하는 비율이어도 팬/줌이 막히지 않는다.
                val minCenterX = (maxWidthPx / 2f - screenLeft) / newScale
                val maxCenterX = bitmap.width + (maxWidthPx / 2f - screenRight) / newScale
                val minCenterY = (maxHeightPx / 2f - screenTop) / newScale
                val maxCenterY = bitmap.height + (maxHeightPx / 2f - screenBottom) / newScale
                newCenterX = if (minCenterX <= maxCenterX) {
                    newCenterX.coerceIn(minCenterX, maxCenterX)
                } else (minCenterX + maxCenterX) / 2f
                newCenterY = if (minCenterY <= maxCenterY) {
                    newCenterY.coerceIn(minCenterY, maxCenterY)
                } else (minCenterY + maxCenterY) / 2f

                val newViewRect = ComposeRect(
                    newCenterX - newW / 2f, newCenterY - newH / 2f,
                    newCenterX + newW / 2f, newCenterY + newH / 2f
                )

                val (finalScale, finalOx, finalOy) = computeCropTransform(newViewRect, maxWidthPx, maxHeightPx)
                var newCropLeft = (screenLeft - finalOx) / finalScale
                var newCropTop = (screenTop - finalOy) / finalScale
                val newCropW = ((screenRight - finalOx) / finalScale - newCropLeft)
                    .coerceIn(MIN_CROP_SIZE_PX.toFloat(), bitmap.width.toFloat())
                val newCropH = ((screenBottom - finalOy) / finalScale - newCropTop)
                    .coerceIn(MIN_CROP_SIZE_PX.toFloat(), bitmap.height.toFloat())
                newCropLeft = newCropLeft.coerceIn(0f, (bitmap.width - newCropW).coerceAtLeast(0f))
                newCropTop = newCropTop.coerceIn(0f, (bitmap.height - newCropH).coerceAtLeast(0f))

                cropRect = Rect(
                    newCropLeft.roundToInt(), newCropTop.roundToInt(),
                    (newCropLeft + newCropW).roundToInt(), (newCropTop + newCropH).roundToInt()
                )
                scope.launch { viewRect.snapTo(newViewRect) }
            }

            LaunchedEffect(bitmap) {
                while (isActive) {
                    delay(16)
                    val mode = dragMode
                    if (mode == CropDragMode.NONE || mode == CropDragMode.MOVE) continue
                    val pos = pointerPos
                    val nearLeft = pos.x <= edgeMarginPx
                    val nearRight = pos.x >= maxWidthPx - edgeMarginPx
                    val nearTop = pos.y <= edgeMarginPx
                    val nearBottom = pos.y >= maxHeightPx - edgeMarginPx
                    var dxScreen = 0f
                    var dyScreen = 0f
                    when (mode) {
                        CropDragMode.TL -> {
                            if (nearLeft) dxScreen -= autoExpandStepPx
                            if (nearTop) dyScreen -= autoExpandStepPx
                        }
                        CropDragMode.TR -> {
                            if (nearRight) dxScreen += autoExpandStepPx
                            if (nearTop) dyScreen -= autoExpandStepPx
                        }
                        CropDragMode.BL -> {
                            if (nearLeft) dxScreen -= autoExpandStepPx
                            if (nearBottom) dyScreen += autoExpandStepPx
                        }
                        CropDragMode.BR -> {
                            if (nearRight) dxScreen += autoExpandStepPx
                            if (nearBottom) dyScreen += autoExpandStepPx
                        }
                        else -> {}
                    }
                    if (dxScreen == 0f && dyScreen == 0f) continue
                    val (s, _, _) = computeCropTransform(viewRect.value, maxWidthPx, maxHeightPx)
                    cropRect = applyCropDrag(cropRect, mode, dxScreen / s, dyScreen / s, bitmap.width, bitmap.height)
                    growViewToFit(cropRect)
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(bitmap) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            pendingSnapJob?.cancel()
                            val (s0, ox0, oy0) = computeCropTransform(viewRect.value, maxWidthPx, maxHeightPx)
                            val mode = cropModeAt(down.position, cropRect, s0, ox0, oy0, cornerRadiusPx)
                            dragMode = mode
                            pointerPos = down.position
                            down.consume()

                            if (mode != CropDragMode.MOVE) {
                                // 코너 리사이즈: 잡은 손가락 하나만 추적한다.
                                val pointerId = down.id
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) break
                                    val delta = change.positionChange()
                                    if (delta != Offset.Zero) {
                                        change.consume()
                                        pointerPos = change.position
                                        val (s, _, _) = computeCropTransform(viewRect.value, maxWidthPx, maxHeightPx)
                                        cropRect = applyCropDrag(cropRect, mode, delta.x / s, delta.y / s, bitmap.width, bitmap.height)
                                        growViewToFit(cropRect)
                                    }
                                }
                            } else {
                                // 배경(사진) 팬 + 핀치 확대·축소: 눌린 손가락들의 중심점과 퍼짐 정도
                                // 변화를 매 프레임 반영한다. 손가락이 하나면 순수 이동이 된다.
                                var prevCentroid = down.position
                                var prevSpread = 0f
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    pressed.forEach { it.consume() }
                                    val centroid = pressed.fold(Offset.Zero) { acc, c -> acc + c.position } / pressed.size.toFloat()
                                    val spread = if (pressed.size >= 2) {
                                        pressed.fold(0f) { acc, c -> acc + (c.position - centroid).getDistance() } / pressed.size
                                    } else 0f
                                    val zoomFactor = if (prevSpread > 0f && spread > 0f) spread / prevSpread else 1f
                                    pointerPos = centroid
                                    applyPanZoom(prevCentroid, centroid, zoomFactor)
                                    prevCentroid = centroid
                                    if (spread > 0f) prevSpread = spread
                                }
                            }

                            if (dragMode != CropDragMode.NONE) scheduleZoomInToFit(cropRect)
                            dragMode = CropDragMode.NONE
                        }
                    }
            ) {
                // 사진만 캔버스 영역 안으로 잘라 그린다 — 크롭 박스(어둡게 칠한 바깥 영역, 테두리,
                // 모서리 핸들)는 이 clip 밖이라, 사진을 당기거나 확대해도 헤더 쪽을 침범하지 않으면서
                // 크롭 박스 자체는 캔버스 경계에서 잘리지 않고 배경 영역 위로 그대로 그려진다.
                clipRect {
                    drawImage(
                        image = bitmap.asImageBitmap(),
                        dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt()),
                        dstSize = IntSize((bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
                    )
                }

                fun toScreen(x: Int, y: Int) = Offset(offsetX + x * scale, offsetY + y * scale)
                val cropTopLeft = toScreen(cropRect.left, cropRect.top)
                val cropBottomRight = toScreen(cropRect.right, cropRect.bottom)
                val dim = Color.Black.copy(alpha = 0.5f)
                // 자를 영역 바깥을 어둡게 — 위/아래/좌/우 네 조각으로 나눠 그린다.
                drawRect(color = dim, topLeft = Offset(0f, 0f), size = Size(size.width, cropTopLeft.y))
                drawRect(color = dim, topLeft = Offset(0f, cropBottomRight.y), size = Size(size.width, size.height - cropBottomRight.y))
                drawRect(color = dim, topLeft = Offset(0f, cropTopLeft.y), size = Size(cropTopLeft.x, cropBottomRight.y - cropTopLeft.y))
                drawRect(color = dim, topLeft = Offset(cropBottomRight.x, cropTopLeft.y), size = Size(size.width - cropBottomRight.x, cropBottomRight.y - cropTopLeft.y))
                drawRect(
                    color = Gold,
                    topLeft = cropTopLeft,
                    size = Size(cropBottomRight.x - cropTopLeft.x, cropBottomRight.y - cropTopLeft.y),
                    style = Stroke(width = 2.dp.toPx())
                )
                listOf(cropTopLeft, Offset(cropBottomRight.x, cropTopLeft.y), Offset(cropTopLeft.x, cropBottomRight.y), cropBottomRight)
                    .forEach { corner -> drawCircle(color = Gold, radius = 6.dp.toPx(), center = corner) }
            }
        }
        if (errorMsg != null) {
            Spacer(Modifier.height(8.dp))
            Text(errorMsg, color = Red, fontSize = 13.sp)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { onConfirm(cropRect) },
            enabled = cropRect.width() > 0 && cropRect.height() > 0,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("이 부분으로 계속하기", fontWeight = FontWeight.Bold) }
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
    val db      = remember { VocabDatabase.getInstance(context.applicationContext) }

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
                    .map { (w, _) -> w }
                scope.launch {
                    val base = db.vocabDao().maxSortOrder(language) + 1
                    db.vocabDao().insertAll(
                        toInsert.mapIndexed { i, w ->
                            VocabWord(language = language, word = w.word, reading = w.reading.ifBlank { null }, meaning = w.meaning, variant = w.variant, sortOrder = base + i)
                        }
                    )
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
                word.reading.split("|").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            else listOf(word.reading)
        )
    }

    fun notifyReadings(newReadings: List<String>) {
        readings = newReadings
        onChange(word.copy(reading = newReadings.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("|")))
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
            WordField(label1, word.word) { onChange(word.copy(word = it)) }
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
                WordField(label2, word.reading) { onChange(word.copy(reading = it)) }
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
