@file:OptIn(ExperimentalMaterial3Api::class)

package com.shvoca.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.ui.res.painterResource
import com.shvoca.app.R
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import com.shvoca.app.data.VocabDatabase
import com.shvoca.app.data.VocabWord
import com.shvoca.app.data.VocabBook
import com.shvoca.app.ui.theme.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class HideMode { NONE, WORD, MEANING }

private fun maskOf(text: String): String = "●●●"

// 예전 버전은 HideMode.WORD가 KANJI라는 이름이었다 — 기존에 저장된 값과의 하위 호환.
private fun parseHideMode(value: String): HideMode = try {
    HideMode.valueOf(value)
} catch (e: IllegalArgumentException) {
    if (value == "KANJI") HideMode.WORD else HideMode.NONE
}

@Composable
fun WordListScreen(
    language: String,
    canWrite: Boolean,
    onBack: () -> Unit,
    onWordSelected: (startIndex: Int, wordIds: List<Int>?) -> Unit,
    onShuffle: (wordIds: List<Int>?) -> Unit,
    onTest: () -> Unit,
    onPhotoReadyForCrop: (languageType: String, bitmap: Bitmap) -> Unit,
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { VocabDatabase.getInstance(context.applicationContext) }
    val words by db.vocabDao().getByLanguage(language).collectAsState(initial = emptyList())
    val book: VocabBook? by db.vocabDao().getBookByName(language).collectAsState(initial = null)

    var showBookmarkedOnly by remember { mutableStateOf(false) }
    val displayWords = remember(words, showBookmarkedOnly) {
        if (showBookmarkedOnly) words.withIndex().filter { it.value.bookmarked }
        else words.withIndex().toList()
    }

    var hideMode by remember { mutableStateOf(HideMode.NONE) }

    LaunchedEffect(book?.hideMode) {
        book?.let { hideMode = parseHideMode(it.hideMode) }
    }

    fun selectHideMode(mode: HideMode) {
        hideMode = mode
        scope.launch { db.vocabDao().setHideMode(language, mode.name) }
    }

    var showAddDialog by remember { mutableStateOf(false) }
    var showPhotoSheet by remember { mutableStateOf(false) }
    var editMode by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<VocabWord?>(null) }
    var deleteTarget by remember { mutableStateOf<VocabWord?>(null) }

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
                "단어 목록",
                color = Ink,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
            if (book != null && canWrite) {
                IconButton(onClick = { editMode = !editMode }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_edit),
                        contentDescription = "편집 모드",
                        tint = if (editMode) Gold else Ink
                    )
                }
                IconButton(onClick = { showAddDialog = true }) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "단어 추가",
                        tint = Ink
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("${displayWords.size} 단어", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(14.dp))

        if (words.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterTab("전체 보기", selected = hideMode == HideMode.NONE) { selectHideMode(HideMode.NONE) }
                    FilterTab("원문 가리기", selected = hideMode == HideMode.WORD) { selectHideMode(HideMode.WORD) }
                    FilterTab("뜻 가리기", selected = hideMode == HideMode.MEANING) { selectHideMode(HideMode.MEANING) }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (showBookmarkedOnly) "★" else "☆",
                    color = if (showBookmarkedOnly) Gold else Muted,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.CenterVertically)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { showBookmarkedOnly = !showBookmarkedOnly }
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        if (words.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Text("단어가 없습니다", color = Muted, fontSize = 14.sp)
            }
        } else if (displayWords.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Text("북마크한 단어가 없어요.", color = Muted, fontSize = 14.sp)
            }
        } else {
            val listState = rememberLazyListState()

            // 편집 모드에서 손으로 끌어 순서를 바꾸는 동안 보여줄 화면용 목록.
            // 드래그 중에는 DB(displayWords)가 즉시 갱신되지 않으므로 로컬 상태로 들고 있다가
            // 드래그가 끝나는 시점에만 DB에 반영한다.
            var reorderList by remember { mutableStateOf(displayWords) }
            var draggingWordId by remember { mutableStateOf<Int?>(null) }
            // fingerOffsetY: 드래그 시작 이후 손가락이 실제로 움직인 총량. 절대 보정하지
            // 않는, 항상 정확한 "진실"값이다 — 화면 경계나 자리 교체와 무관하게 순수하게
            // 손가락 움직임만 누적한다.
            var fingerOffsetY by remember { mutableStateOf(0f) }
            // dragStartSlotTop: 드래그 시작 시점에 단어가 화면(스크롤 영역) 상에서 있던 위치.
            var dragStartSlotTop by remember { mutableStateOf(0f) }
            // dragOffsetY: 실제로 화면에 그릴 때/자리 교체 판정에 쓰는 값. 매번
            // (dragStartSlotTop + fingerOffsetY)를 스크롤 영역 안쪽으로 잘라낸 뒤, 지금
            // 단어가 놓인 자리(itemInfo.offset)와의 차이로 다시 계산한다.
            var dragOffsetY by remember { mutableStateOf(0f) }

            LaunchedEffect(displayWords) {
                if (draggingWordId == null) reorderList = displayWords
            }

            fun commitReorder(finalList: List<IndexedValue<VocabWord>>) {
                val filteredIds = finalList.map { it.value.id }
                // 북마크만 보기 중이면 필터링된 부분만 순서를 바꾸고, 나머지 단어들 사이
                // 원래 위치(전체 목록 기준 인덱스)에 다시 끼워 넣어 전체 순서를 유지한다.
                val newFullOrder = if (showBookmarkedOnly) {
                    val bookmarkedPositions = words.withIndex().filter { it.value.bookmarked }.map { it.index }
                    words.map { it.id }.toMutableList().also { full ->
                        bookmarkedPositions.forEachIndexed { i, pos -> full[pos] = filteredIds[i] }
                    }
                } else {
                    filteredIds
                }
                scope.launch { db.vocabDao().reorderWords(newFullOrder) }
            }

            // "몇 칸을 옮길지" 계산하지 않는다 — 지금 실제로 화면에 보이는(visibleItemsInfo)
            // 다른 단어들 중, 내(드래그 중인 단어) 중심 좌표가 그 단어의 세로 범위 안에
            // 들어와 있는 단어를 찾아 그 자리로 바로 옮긴다. 최상/하단에 닿아 일정한
            // 속도로 스크롤되는 동안에는 내 중심 좌표는 고정돼 있고 다른 단어들이 그
            // 자리를 스쳐 지나가므로, 매 프레임 자연스럽게 한 칸씩 자리가 바뀐다 — 대신
            // 실제 화면에 있는 단어만 대상으로 하므로 화면에 없는 먼 인덱스로 튀는 일도 없다.
            //
            // 단, 순서를 바꾸면 뷰포트 앵커(firstVisibleItemIndex) 자리에 다른 단어가 놓이므로
            // LazyColumn이 "그 키를 같은 화면 위치에 유지"하려고 스크롤을 자동 보정하고, 그
            // 결과 화면이 통째로 튄다. 이때 "얼마나 스크롤됐을지"를 추정해 상쇄하려 들면 안 된다:
            //   1. 상쇄 스크롤이 방금 비운 자리에 다음 단어를 밀어 넣어 다음 프레임에 또
            //      스왑을 유발한다 — 되먹임으로 폭주한다.
            //   2. 한 칸 이동을 가정하게 되는데, 여러 칸을 건너뛰거나 리스트 끝에서 스크롤이
            //      clamp되면 어긋나 카드가 손에서 벗어난다.
            // 그래서 추정하지 않고, 변경 전 앵커를 그대로 복원한다 — 몇 칸을 건너뛰든
            // 경계든 정확하고 되먹임도 없다.
            suspend fun trySwap(myCenter: Float): Float? {
                val id = draggingWordId ?: return null
                val currentIndex = reorderList.indexOfFirst { it.value.id == id }
                if (currentIndex < 0) return null
                val overlapping = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                    info.key != id && myCenter >= info.offset && myCenter < info.offset + info.size
                } ?: return null
                val targetIndex = reorderList.indexOfFirst { it.value.id == overlapping.key }
                if (targetIndex >= 0 && targetIndex != currentIndex) {
                    // 리스트를 바꾸기 전에 뷰포트 앵커를 기억해 둔다.
                    val anchorIndex = listState.firstVisibleItemIndex
                    val anchorOffset = listState.firstVisibleItemScrollOffset
                    reorderList = reorderList.toMutableList().apply {
                        add(targetIndex, removeAt(currentIndex))
                    }
                    // 인덱스 기준으로 뷰포트를 원위치 — 스왑이 앵커를 넘지 않으면 사실상 무동작이다.
                    listState.scrollToItem(anchorIndex, anchorOffset)

                    // 스왑 후 내 슬롯의 예상 top: 위/아래 어느 쪽이든 상대 단어의 자리를
                    // 넘겨받으므로 상대의 top이 곧 내 새 top이 된다. 뷰포트를 원위치시켰으니
                    // 스크롤로 인한 추가 보정은 필요 없다.
                    return overlapping.offset.toFloat()
                }
                return null
            }

            // 스크롤 영역(Box) 자체의 실측 높이. listState.layoutInfo.viewportSize 대신
            // onGloballyPositioned로 직접 재서 혹시 모를 viewportSize 관련 오차를 없앤다.
            var scrollAreaHeightPx by remember { mutableStateOf(0) }

            // 손가락이 스크롤 영역 위/아래 경계를 벗어나도 dragOffsetY(실제 렌더링 위치)는
            // 경계 안쪽으로 고정한다. fingerOffsetY는 계속 정직하게 쌓이기 때문에, 나중에
            // 손가락이 다시 단어가 있던 좌표까지 돌아와야만(coerceIn 범위 안으로 들어와야만)
            // 다시 따라 움직이기 시작한다 — 별도의 "대기" 로직 없이 clamp 하나로 해결된다.
            // 반환값은 클램프 전/후의 차이(overshoot) — 0이면 경계 안쪽, 양수면 하단을,
            // 음수면 상단을 실제로 넘어선 상태라는 뜻이며 자동 스크롤 트리거에 그대로 쓴다.
            suspend fun updateDragPosition(): Float {
                val id = draggingWordId ?: return 0f
                val itemInfo = listState.layoutInfo.visibleItemsInfo.find { it.key == id } ?: return 0f
                if (scrollAreaHeightPx <= 0) return 0f
                val myHeight = itemInfo.size.toFloat()
                val maxTop = (scrollAreaHeightPx - myHeight).coerceAtLeast(0f)
                val rawTarget = dragStartSlotTop + fingerOffsetY
                val clampedTarget = rawTarget.coerceIn(0f, maxTop)
                val myCenter = clampedTarget + myHeight / 2f
                val overshoot = rawTarget - clampedTarget

                // 스왑을 먼저 시도하고, 그 결과(바뀐 슬롯)를 반영해 dragOffsetY를 계산한다.
                // 순서가 반대면 스왑이 일어난 프레임에서 레이아웃은 새 슬롯인데 translationY는
                // 옛 슬롯 기준이라, 한 프레임 동안 카드가 한 칸만큼 어긋나 그려진다.
                val predictedTop = trySwap(myCenter)
                dragOffsetY = clampedTarget - (predictedTop ?: itemInfo.offset.toFloat())

                return overshoot
            }

            // 스크롤은 위 updateDragPosition()이 계산한 overshoot(경계를 실제로 넘어선
            // 정도)에만 반응한다 — 경계에 닿기 전 미리 정해둔 여유 구간에서부터 시작하지
            // 않는다. 그 넘어선 정도에 비례해 속도를 0~최대로 부드럽게 올린다.
            val density = LocalDensity.current
            val maxAutoScrollPx = with(density) { 7.2.dp.toPx() } // 기존 18dp의 40%
            val overshootRangePx = with(density) { 56.dp.toPx() } // 속도를 0→최대로 늘리는 기준 범위(트리거 지점 아님)
            LaunchedEffect(draggingWordId) {
                val id = draggingWordId ?: return@LaunchedEffect
                while (isActive && draggingWordId == id) {
                    withFrameNanos { }
                    val overshoot = updateDragPosition()
                    val delta = when {
                        overshoot < 0f -> maxAutoScrollPx * (overshoot / overshootRangePx).coerceIn(-1f, 0f)
                        overshoot > 0f -> maxAutoScrollPx * (overshoot / overshootRangePx).coerceIn(0f, 1f)
                        else -> 0f
                    }
                    if (delta != 0f) {
                        listState.scrollBy(delta)
                        updateDragPosition()
                    }
                }
            }

            Box(
                Modifier
                    .weight(1f)
                    .onGloballyPositioned { coords -> scrollAreaHeightPx = coords.size.height }
            ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 26.dp)
            ) {
                itemsIndexed(reorderList, key = { _, iv -> iv.value.id }) { pos, (index, word) ->
                    val isDragging = draggingWordId == word.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .zIndex(if (isDragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                                if (isDragging) {
                                    scaleX = 1.03f
                                    scaleY = 1.03f
                                    shadowElevation = 12f
                                    shape = RoundedCornerShape(10.dp)
                                    clip = true
                                }
                            }
                            .background(if (isDragging) CardBg else Color.Transparent)
                            .clickable {
                                onWordSelected(
                                    pos,
                                    if (showBookmarkedOnly) reorderList.map { it.value.id } else null
                                )
                            }
                            .padding(vertical = 10.dp, horizontal = if (isDragging) 6.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                            if (editMode) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_reorder),
                                    contentDescription = "순서 변경",
                                    tint = if (isDragging) Gold else Muted,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .pointerInput(word.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    draggingWordId = word.id
                                                    fingerOffsetY = 0f
                                                    dragOffsetY = 0f
                                                    dragStartSlotTop = listState.layoutInfo.visibleItemsInfo
                                                        .find { it.key == word.id }?.offset?.toFloat() ?: 0f
                                                },
                                                onDragCancel = {
                                                    draggingWordId = null
                                                    fingerOffsetY = 0f
                                                    dragOffsetY = 0f
                                                },
                                                onDragEnd = {
                                                    draggingWordId = null
                                                    fingerOffsetY = 0f
                                                    dragOffsetY = 0f
                                                    commitReorder(reorderList)
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    // 실제 위치/스왑 반영은 아래 LaunchedEffect의 매 프레임 루프가
                                                    // 전담한다(updateDragPosition이 스크롤 보정을 위해 suspend
                                                    // 함수가 되면서 여기서 직접 호출할 수 없다) — 최대 한 프레임
                                                    // 지연이 생기지만 체감되지 않는다.
                                                    fingerOffsetY += dragAmount.y
                                                }
                                            )
                                        }
                                )
                            } else {
                                Text(
                                    "${index + 1}",
                                    color = Muted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        val wordHidden = hideMode == HideMode.WORD
                        val meaningHidden = hideMode == HideMode.MEANING

                        Text(
                            if (wordHidden) maskOf(word.word) else word.word,
                            color = if (wordHidden) Muted else Ink,
                            fontSize = if (wordHidden) 15.sp else 17.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            if (meaningHidden) maskOf(word.meaning) else word.meaning,
                            color = Muted,
                            fontSize = if (meaningHidden) 15.sp else 13.sp,
                            fontWeight = if (meaningHidden) FontWeight.Bold else FontWeight.Normal,
                        )
                        if (editMode) {
                            Icon(
                                painter = painterResource(R.drawable.ic_edit),
                                contentDescription = "수정",
                                tint = Ink,
                                modifier = Modifier
                                    .padding(start = 10.dp)
                                    .size(18.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) { editTarget = word }
                            )
                            Icon(
                                painter = painterResource(R.drawable.ic_delete),
                                contentDescription = "삭제",
                                tint = Red,
                                modifier = Modifier
                                    .padding(start = 10.dp)
                                    .size(18.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) { deleteTarget = word }
                            )
                        } else {
                            Text(
                                if (word.bookmarked) "★" else "☆",
                                color = if (word.bookmarked) Gold else Muted,
                                fontSize = 18.sp,
                                modifier = Modifier
                                    .padding(start = 10.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        scope.launch { db.vocabDao().setBookmarked(word.id, !word.bookmarked) }
                                    }
                            )
                        }
                    }
                    if (pos < reorderList.lastIndex) {
                        HorizontalDivider(color = Line, thickness = 0.5.dp)
                    }
                }
            }
            VerticalScrollbar(listState)
            }

            Spacer(Modifier.height(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(horizontal = 20.dp)) {
                Button(
                    onClick = {
                        onShuffle(if (showBookmarkedOnly) displayWords.map { it.value.id } else null)
                    },
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
                ) {
                    Text("셔플 학습하기", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = {
                        onTest()
                    },
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Paper)
                ) {
                    Text("테스트", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = CardBg,
            title = {
                Text("단어 삭제", color = Ink, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
            },
            text = {
                Text(
                    "'${target.word}' 단어를 삭제할까요?",
                    color = Muted,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch { db.vocabDao().deleteWord(target.id) }
                        deleteTarget = null
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Paper)
                ) {
                    Text("삭제", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("취소", color = Muted)
                }
            }
        )
    }

    editTarget?.let { target ->
        AddWordDialog(
            languageType = book?.languageType ?: "일본어",
            initialWord = target.word,
            initialReading = target.reading ?: "",
            initialMeaning = target.meaning,
            initialVariant = target.variant ?: "",
            title = "단어 수정",
            confirmLabel = "수정",
            onDismiss = { editTarget = null },
            onConfirm = { word, reading, meaning, variant ->
                scope.launch {
                    db.vocabDao().updateWord(target.id, word, reading.ifBlank { null }, meaning, variant)
                }
                editTarget = null
            }
        )
    }

    if (showAddDialog && book != null) {
        AddWordDialog(
            languageType = book!!.languageType,
            onDismiss = { showAddDialog = false },
            onPhotoAdd = { showPhotoSheet = true },
            onConfirm = { word, reading, meaning, variant ->
                scope.launch {
                    val nextOrder = db.vocabDao().maxSortOrder(language) + 1
                    db.vocabDao().insertAll(
                        listOf(
                            VocabWord(
                                language = language,
                                word = word,
                                reading = reading.ifBlank { null },
                                meaning = meaning,
                                variant = variant,
                                sortOrder = nextOrder
                            )
                        )
                    )
                }
                showAddDialog = false
            }
        )
    }

    if (showPhotoSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPhotoSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Paper
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    "사진으로 단어 추가",
                    color = Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(24.dp))
                PhotoWordAddContent(
                    language = language,
                    onReadyForCrop = { langType, bitmap ->
                        showPhotoSheet = false
                        onPhotoReadyForCrop(langType, bitmap)
                    }
                )
            }
        }
    }
}

@Composable
private fun FilterTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(if (selected) Ink.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) Ink else Line, RoundedCornerShape(99.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            color = if (selected) Ink else Muted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

// ── 단어 추가 다이얼로그 ────────────────────────────────────────────────────────
// 언어별 입력 항목/순서: 영어(영어·뜻) / 일본어(원문·후리가나·뜻) / 중국어(원문·발음·뜻·간번체) / 한자(원문·발음·뜻·간번체)

@Composable
private fun AddWordDialog(
    languageType: String,
    initialWord: String = "",
    initialReading: String = "",
    initialMeaning: String = "",
    initialVariant: String = "",
    title: String = "단어 추가",
    confirmLabel: String = "추가",
    onDismiss: () -> Unit,
    onPhotoAdd: (() -> Unit)? = null,
    onConfirm: (word: String, reading: String, meaning: String, variant: String) -> Unit
) {
    var original by remember { mutableStateOf(initialWord) }
    var readings by remember {
        mutableStateOf(
            if (languageType == "일본어")
                initialReading.split("|").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            else listOf(initialReading)
        )
    }
    var meaning by remember { mutableStateOf(initialMeaning) }
    val defaultVariant = when (languageType) {
        "중국어" -> "간체"
        "한자" -> "번체"
        else -> ""
    }
    var variant by remember { mutableStateOf(initialVariant.ifBlank { defaultVariant }) }

    val originalLabel = if (languageType == "영어") "영어" else "원문"
    val readingLabel = when (languageType) {
        "일본어" -> "후리가나"
        "중국어", "한자" -> "발음"
        else -> null
    }
    val showVariant = languageType == "한자" || languageType == "중국어"
    val isJapanese = languageType == "일본어"

    // 후리가나/발음은 입력하지 않아도 저장할 수 있다 — 미기입 시 reading은 null로 저장된다.
    val canSave = original.isNotBlank() && meaning.isNotBlank() &&
            (!showVariant || variant.isNotBlank())

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardBg)
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
                Text(title, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(20.dp))

                LabeledField(originalLabel, original) { original = it }

                if (readingLabel != null) {
                    Spacer(Modifier.height(14.dp))
                    if (isJapanese) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(readingLabel, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f))
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "후리가나 추가",
                                tint = Ink,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) { readings = readings + "" }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        readings.forEachIndexed { i, value ->
                            if (i > 0) Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = value,
                                    onValueChange = { new -> readings = readings.toMutableList().also { it[i] = new } },
                                    singleLine = true,
                                    placeholder = { Text("입력", color = Muted, fontSize = 14.sp) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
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
                                if (readings.size > 1) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "×",
                                        color = Muted,
                                        fontSize = 18.sp,
                                        modifier = Modifier.clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) { readings = readings.toMutableList().also { it.removeAt(i) } }
                                    )
                                }
                            }
                        }
                    } else {
                        LabeledField(readingLabel, readings.first()) { new -> readings = listOf(new) }
                    }
                }

                Spacer(Modifier.height(14.dp))
                LabeledField("뜻", meaning) { meaning = it }

                if (showVariant) {
                    Spacer(Modifier.height(14.dp))
                    Text("간/번체", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        listOf("간체", "번체").forEach { label ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { variant = label }
                            ) {
                                Checkbox(
                                    checked = variant == label,
                                    onCheckedChange = { checked -> if (checked) variant = label },
                                    colors = CheckboxDefaults.colors(checkedColor = Gold, uncheckedColor = Muted)
                                )
                                Text(label, color = Ink, fontSize = 14.sp)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onPhotoAdd != null) {
                        IconButton(onClick = onPhotoAdd) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = "사진으로 추가",
                                tint = Muted
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text("취소", color = Muted)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = {
                            val reading = readings.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("|")
                            onConfirm(original.trim(), reading, meaning.trim(), variant.trim())
                        },
                        enabled = canSave,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
                    ) {
                        Text(confirmLabel, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun LabeledField(label: String, value: String, onChange: (String) -> Unit) {
    Text(label, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text("입력", color = Muted, fontSize = 14.sp) },
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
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
}
