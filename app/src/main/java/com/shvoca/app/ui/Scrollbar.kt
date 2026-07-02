package com.shvoca.app.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shvoca.app.ui.theme.Line
import kotlinx.coroutines.launch

// 단어장 / 단어 목록 / 단어 확인 화면에서 공통으로 쓰는 오른쪽 여백 스크롤바.
// LazyColumn 자체에 pointerInput을 얹으면 LazyColumn의 내장 스크롤 제스처가 먼저 터치를
// 가로채서 드래그 감지가 발동하지 않는다 (Compose의 Main pass는 leaf -> root 순서로 처리되어,
// LazyColumn 내부 스크롤 감지가 바깥쪽 커스텀 pointerInput보다 항상 먼저 이벤트를 consume함).
// 그래서 리스트와 겹치지 않는 별도의 얇은 오버레이 컴포저블로 분리해서 우측 여백(marginWidth)
// 영역만 자체적으로 터치를 처리한다. LazyColumn을 감싼 Box 안에서 이 컴포저블과 나란히 써야 한다:
//
//   Box(Modifier.weight(1f)) {
//       LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 26.dp), ...) { ... }
//       VerticalScrollbar(listState)
//   }
@Composable
fun BoxScope.VerticalScrollbar(
    state: LazyListState,
    width: Dp = 5.dp,
    color: Color = Line,
    minThumbHeight: Dp = 32.dp,
    marginWidth: Dp = 26.dp,
    rightMargin: Dp = 10.dp
) {
    val scope = rememberCoroutineScope()
    val info = remember { ScrollbarHitInfo() }
    val density = LocalDensity.current
    val hitPaddingPx = with(density) { 10.dp.toPx() }

    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .fillMaxHeight()
            .width(marginWidth)
            .pointerInput(state) {
                detectDragGestures(
                    onDragStart = { offset ->
                        info.dragging = info.contains(offset.x, offset.y, hitPaddingPx)
                    },
                    onDragEnd = { info.dragging = false },
                    onDragCancel = { info.dragging = false },
                    onDrag = { change, dragAmount ->
                        if (!info.dragging) return@detectDragGestures
                        change.consume()
                        val delta = info.toScrollDelta(dragAmount.y)
                        if (delta != 0f) {
                            scope.launch { state.scrollBy(delta) }
                        }
                    }
                )
            }
            .drawWithContent {
                drawContent()

                val layoutInfo = state.layoutInfo
                val totalItemsCount = layoutInfo.totalItemsCount
                val visibleItemsInfo = layoutInfo.visibleItemsInfo
                if (totalItemsCount == 0 || visibleItemsInfo.isEmpty()) {
                    info.scrollable = false
                    return@drawWithContent
                }

                val avgItemHeight = visibleItemsInfo.sumOf { it.size } / visibleItemsInfo.size.toFloat()
                val estimatedTotalHeight = avgItemHeight * totalItemsCount
                val viewportHeight = layoutInfo.viewportSize.height.toFloat()
                if (estimatedTotalHeight <= viewportHeight) {
                    info.scrollable = false
                    return@drawWithContent
                }

                val first = visibleItemsInfo.first()
                val scrollOffset = first.index * avgItemHeight - first.offset
                val maxScroll = estimatedTotalHeight - viewportHeight
                val scrollFraction = (scrollOffset / maxScroll).coerceIn(0f, 1f)

                val thumbHeightPx = ((viewportHeight / estimatedTotalHeight) * size.height)
                    .coerceAtLeast(minThumbHeight.toPx())
                    .coerceAtMost(size.height)
                val thumbOffsetY = scrollFraction * (size.height - thumbHeightPx)
                val thumbRight = size.width - rightMargin.toPx()
                val thumbLeft = thumbRight - width.toPx()

                info.scrollable = true
                info.left = thumbLeft
                info.right = thumbRight
                info.top = thumbOffsetY
                info.bottom = thumbOffsetY + thumbHeightPx
                info.trackHeight = size.height
                info.thumbHeight = thumbHeightPx
                info.maxScroll = maxScroll

                drawRoundRect(
                    color = color,
                    topLeft = Offset(thumbLeft, thumbOffsetY),
                    size = Size(width.toPx(), thumbHeightPx),
                    cornerRadius = CornerRadius(width.toPx() / 2f, width.toPx() / 2f)
                )
            }
    )
}

// drawWithContent(그리는 시점)에서 계산한 막대 위치/크기를 pointerInput(입력 처리 시점)에서
// 그대로 참조하기 위한 저장소. 두 콜백 모두 같은 remember 인스턴스를 클로저로 붙잡는다.
private class ScrollbarHitInfo {
    var scrollable = false
    var dragging = false
    var left = 0f
    var right = 0f
    var top = 0f
    var bottom = 0f
    var trackHeight = 0f
    var thumbHeight = 0f
    var maxScroll = 0f

    fun contains(x: Float, y: Float, hitPadding: Float): Boolean {
        if (!scrollable) return false
        return x >= left - hitPadding && x <= right + hitPadding &&
            y >= top - hitPadding && y <= bottom + hitPadding
    }

    fun toScrollDelta(dragY: Float): Float {
        if (!scrollable) return 0f
        val trackRange = (trackHeight - thumbHeight).coerceAtLeast(1f)
        return dragY / trackRange * maxScroll
    }
}
