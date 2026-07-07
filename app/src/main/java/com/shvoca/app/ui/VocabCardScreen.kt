package com.shvoca.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.res.painterResource
import com.shvoca.app.R
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shvoca.app.data.VocabDatabase
import com.shvoca.app.data.VocabWord
import com.shvoca.app.tts.rememberVocabTts
import com.shvoca.app.ui.theme.*
import com.shvoca.app.util.CardPlaybackPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val indexOrderSaver = Saver<List<Int>, IntArray>(
    save = { it.toIntArray() },
    restore = { it.toList() }
)

@Composable
fun VocabCardScreen(language: String, startIndex: Int = 0, shuffled: Boolean = false, wordIds: List<Int>? = null, onBack: () -> Unit) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ttsState = rememberVocabTts()
    val tts = ttsState.tts
    val db = remember { VocabDatabase.getInstance(context.applicationContext) }
    // `language`는 실제로 단어장 이름(book.name)이라 TTS용 언어 종류(languageType)를 책에서 조회한다.
    val book by db.vocabDao().getBookByName(language).collectAsState(initial = null)
    val languageType = book?.languageType ?: language
    val allWords by db.vocabDao().getByLanguage(language).collectAsState(initial = emptyList())
    val baseWords = remember(allWords, wordIds) {
        if (wordIds == null) allWords
        else wordIds.mapNotNull { id -> allWords.find { it.id == id } }
    }

    var indexOrder by rememberSaveable(stateSaver = indexOrderSaver) {
        mutableStateOf(emptyList<Int>())
    }
    var pos by rememberSaveable { mutableStateOf(startIndex) }
    var flipped by rememberSaveable { mutableStateOf(false) }
    var backPos by remember { mutableStateOf(pos) }
    var prevFlipped by remember { mutableStateOf(false) }
    var pendingFlip by remember { mutableStateOf(false) }
    var moveDirection by remember { mutableStateOf(1) }
    var autoPlay by remember { mutableStateOf(false) }
    val intervalValues = floatArrayOf(0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f)
    // 기기(예: 삼성)가 AudioTrack 배속을 1.5x 근처로 하드 캡하는 경우가 있어, 슬라이더는 1.5x까지만
    // 두고 대신 0.25 간격으로 세분화한다. 0.25x는 발음이 뭉개져 제외. 기본값은 1.0x(index 2).
    val speedValues    = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f)
    // 배속/간격은 화면을 나갔다 들어와도 마지막으로 쓰던 값이 유지되도록 저장해 둔다.
    var intervalIndex by remember {
        mutableStateOf(CardPlaybackPrefs.getIntervalIndex(context, 3).coerceIn(0, intervalValues.lastIndex))
    }
    var speedIndex by remember {
        mutableStateOf(CardPlaybackPrefs.getSpeedIndex(context, 2).coerceIn(0, speedValues.lastIndex))
    }
    LaunchedEffect(intervalIndex) { CardPlaybackPrefs.setIntervalIndex(context, intervalIndex) }
    LaunchedEffect(speedIndex) { CardPlaybackPrefs.setSpeedIndex(context, speedIndex) }

    LaunchedEffect(baseWords.size) {
        if (baseWords.isNotEmpty() && indexOrder.isEmpty()) {
            indexOrder = if (shuffled) List(baseWords.size) { it }.shuffled()
                         else List(baseWords.size) { it }
        }
    }

    LaunchedEffect(pos) {
        if (pendingFlip) {
            delay(500L)
            pendingFlip = false
        }
        backPos = pos
    }

    // 배속/간격 변경 시 재생 중인 음성을 끊고 처음부터 다시 읽지 않도록, 이 이펙트는
    // intervalIndex/speedIndex가 바뀌어도 재시작되지 않는다. 대신 매 호출 시점에 최신 값을
    // 읽어서 다음 발화/대기부터 바로 반영한다. 배속은 setSpeed()가 재생 중인 오디오에도
    // 즉시 적용해 준다.
    LaunchedEffect(autoPlay, pos) {
        if (!autoPlay) return@LaunchedEffect
        if (baseWords.isEmpty() || indexOrder.isEmpty() || pos !in indexOrder.indices) return@LaunchedEffect
        val word = baseWords[indexOrder[pos]]

        tts?.speakWordAndAwaitDone(word.word, word.reading, languageType, speedValues[speedIndex])
        delay((intervalValues[intervalIndex] * 1000).toLong())
        flipped = true
        tts?.speakMeaningAndAwaitDone(word.meaning, speedValues[speedIndex])
        delay((intervalValues[intervalIndex] * 1000).toLong())
        if (pos < indexOrder.size - 1) {
            moveDirection = 1
            pendingFlip = true
            flipped = false
            pos += 1
        } else {
            autoPlay = false
            flipped = false
        }
    }

    // 배속 슬라이더를 바꾸면, 지금 재생 중인 음성이 있어도 멈추지 않고 그 자리에서 바로 속도만 바뀐다.
    LaunchedEffect(tts, speedIndex) {
        tts?.setSpeed(speedValues[speedIndex])
    }

    if (baseWords.isEmpty() || indexOrder.isEmpty()) return

    val frontWord = baseWords[indexOrder[pos]]
    val frontNumber = indexOrder[pos] + 1
    val backWord = baseWords[indexOrder[backPos]]
    val backNumber = indexOrder[backPos] + 1

    fun move(delta: Int) {
        val next = pos + delta
        if (next in indexOrder.indices) {
            moveDirection = delta
            pendingFlip = flipped
            prevFlipped = flipped
            flipped = false
            pos = next
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Paper)
            .statusBarsPadding()
            .padding(top = 32.dp, bottom = 36.dp)
    ) {
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            Header(language = language, onBack = onBack)
        }

        Spacer(Modifier.height(18.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            ProgressBar(current = pos + 1, total = indexOrder.size)
        }

        // 이 기기에서 음성 엔진을 아예 못 쓰거나, 특정 단어 발음 합성/재생이 실패했을 때
        // 아무 소리도 안 나고 끝나지 않도록 짧게 안내 문구를 띄운다.
        val ttsBannerMessage = when {
            ttsState.unavailable -> "이 기기에서는 발음 재생을 사용할 수 없습니다"
            ttsState.lastError != null -> ttsState.lastError
            else -> null
        }
        LaunchedEffect(ttsState.lastError) {
            if (ttsState.lastError != null) {
                delay(2500L)
                ttsState.clearError()
            }
        }
        if (ttsBannerMessage != null) {
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    ttsBannerMessage,
                    color = Red,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(pos) {
                    var dragX = 0f
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (dragX < -60) move(1)
                            else if (dragX > 60) move(-1)
                            dragX = 0f
                        },
                        onHorizontalDrag = { _, amount -> dragX += amount }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = pos,
                transitionSpec = {
                    if (moveDirection > 0) {
                        slideInHorizontally(tween(300)) { it } togetherWith
                        slideOutHorizontally(tween(300)) { -it }
                    } else {
                        slideInHorizontally(tween(300)) { -it } togetherWith
                        slideOutHorizontally(tween(300)) { it }
                    }
                },
                label = "cardSlide",
                modifier = Modifier.fillMaxSize()
            ) { currentPos ->
                val word = baseWords[indexOrder[currentPos]]
                val number = indexOrder[currentPos] + 1
                Box(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) { FlipCard(
                    frontWord = word,
                    frontNumber = number,
                    backWord = if (currentPos == pos) backWord else word,
                    backNumber = if (currentPos == pos) backNumber else number,
                    flipped = if (currentPos == pos) flipped else prevFlipped,
                    onClick = { if (currentPos == pos) flipped = !flipped },
                    onSaveMemo = { memo ->
                        scope.launch { db.vocabDao().setMemo(word.id, memo) }
                    },
                    onToggleBookmark = {
                        scope.launch { db.vocabDao().setBookmarked(word.id, !word.bookmarked) }
                    },
                    onSpeakWord = { tts?.speakWord(word.word, word.reading, languageType, speedValues[speedIndex]) },
                    showGoogleTtsHint = ttsState.usingFallbackEngine
                ) }
            }
        }

        Spacer(Modifier.height(20.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 20.dp)
        ) {
            OutlinedButton(
                onClick = { move(-1) },
                enabled = pos > 0,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) { Text("← 이전", color = Ink, fontWeight = FontWeight.Bold) }

            Button(
                onClick = { move(1) },
                enabled = pos < indexOrder.size - 1,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
            ) { Text("다음 →", fontWeight = FontWeight.Bold) }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 간격
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { intervalIndex = (intervalIndex + 1) % intervalValues.size },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("간격 ", color = Muted, fontSize = 13.sp)
                Text(
                    intervalValues[intervalIndex].let { if (it % 1f == 0f) "${it.toInt()}초" else "${it}초" },
                    color = Ink, fontSize = 13.sp
                )
            }

            // 재생/일시정지 버튼
            val spinTransition = rememberInfiniteTransition(label = "spin")
            val spinAngle by spinTransition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "spinAngle"
            )
            Box(modifier = Modifier.size(70.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.size(70.dp)) {
                    if (autoPlay) {
                        val stroke = 3.5.dp.toPx()
                        val inset = stroke / 2
                        rotate(spinAngle - 90f) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    colorStops = arrayOf(
                                        0.00f to Color.Transparent,
                                        0.30f to Gold.copy(alpha = 0.45f),
                                        0.68f to Gold,
                                        0.86f to Red,
                                        0.93f to Color.White.copy(alpha = 0.92f),
                                        1.00f to Color.Transparent
                                    )
                                ),
                                startAngle = 0f,
                                sweepAngle = 320f,
                                useCenter = false,
                                style = Stroke(width = stroke, cap = StrokeCap.Round),
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - stroke, size.height - stroke)
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Ink)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!autoPlay) flipped = false else tts?.stop()
                            autoPlay = !autoPlay
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(if (autoPlay) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = if (autoPlay) "일시 정지" else "재생",
                        tint = Paper,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            // 배속
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { speedIndex = (speedIndex + 1) % speedValues.size },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("배속 ", color = Muted, fontSize = 13.sp)
                Text(
                    speedValues[speedIndex].let { if (it % 1f == 0f) "x${it.toInt()}" else "x${it}" },
                    color = Ink, fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun Header(language: String, onBack: () -> Unit) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                "단어카드",
                color = Ink,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ProgressBar(current: Int, total: Int) {
    val fraction by animateFloatAsState(
        targetValue = current.toFloat() / total,
        animationSpec = tween(300),
        label = "progress"
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.weight(1f).height(6.dp)) {
            val r = size.height / 2f
            drawRoundRect(color = Line, size = size, cornerRadius = CornerRadius(r))
            if (fraction > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(Gold, Red), endX = size.width),
                    size = Size(size.width * fraction, size.height),
                    cornerRadius = CornerRadius(r)
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text("$current / $total", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun FlipCard(
    frontWord: VocabWord,
    frontNumber: Int,
    backWord: VocabWord,
    backNumber: Int,
    flipped: Boolean,
    onClick: () -> Unit,
    onSaveMemo: (String) -> Unit,
    onToggleBookmark: () -> Unit,
    onSpeakWord: () -> Unit,
    showGoogleTtsHint: Boolean = false
) {
    val rotation by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = tween(500),
        label = "flip"
    )
    val showingBack = rotation > 90f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .graphicsLayer {
                rotationY = rotation
                cameraDistance = 14f * density
            }
            .clip(RoundedCornerShape(18.dp))
            .background(CardBg)
            .border(1.dp, Line, RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (!showingBack) {
            Text(
                "No.$frontNumber",
                color = Muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(18.dp)
            )
            FrontFace(frontWord.word)
            Text(
                "탭하여 확인",
                color = Muted,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
            )
            BookmarkButton(
                bookmarked = frontWord.bookmarked,
                onToggle = onToggleBookmark,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
            ) {
                if (showGoogleTtsHint) {
                    Text(
                        "Google TTS 설치 시 더 정확한 발음",
                        color = Muted,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
                SpeakerButton(onClick = onSpeakWord)
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationY = 180f },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "No.$backNumber",
                    color = Muted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(18.dp)
                )
                BackFace(backWord, onSaveMemo)
                BookmarkButton(
                    bookmarked = backWord.bookmarked,
                    onToggle = onToggleBookmark,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                )
            }
        }
    }
}

@Composable
private fun FrontFace(word: String) {
    val size = when (word.length) {
        1, 2 -> 84.sp
        3 -> 64.sp
        4 -> 52.sp
        else -> 40.sp
    }
    Text(
        word,
        color = Ink,
        fontSize = size,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun BackFace(word: VocabWord, onSaveMemo: (String) -> Unit) {
    var memo by remember(word.id) { mutableStateOf(word.memo) }
    val dirty = memo != word.memo

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(word.word, color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            if (!word.reading.isNullOrBlank()) {
                Text(
                    word.reading,
                    color = Red,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
            Box(
                Modifier
                    .width(44.dp)
                    .height(2.dp)
                    .background(Line)
            )
            Text(
                word.meaning,
                color = Ink,
                fontSize = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = memo,
                onValueChange = { memo = it },
                placeholder = { Text("메모를 입력하세요", color = Muted, fontSize = 12.sp) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 3,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Gold,
                    unfocusedBorderColor = Line,
                    focusedTextColor = Ink,
                    unfocusedTextColor = Ink,
                    cursorColor = Gold,
                    focusedContainerColor = Paper,
                    unfocusedContainerColor = Paper
                )
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onSaveMemo(memo) },
                enabled = dirty,
                modifier = Modifier.fillMaxWidth().height(38.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Gold,
                    contentColor = Paper,
                    disabledContainerColor = Line,
                    disabledContentColor = Muted
                )
            ) {
                Text("메모 저장", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun BookmarkButton(bookmarked: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        if (bookmarked) "★" else "☆",
        color = if (bookmarked) Gold else Muted,
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onToggle() }
    )
}

@Composable
private fun SpeakerButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            painter = painterResource(R.drawable.ic_volume),
            contentDescription = "발음 듣기",
            tint = Muted,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(99.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Muted)
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
