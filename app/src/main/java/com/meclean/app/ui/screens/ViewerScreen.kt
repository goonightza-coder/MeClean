package com.meclean.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.meclean.app.data.formatBytes
import com.meclean.app.ui.Badge
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScreenBackground
import com.meclean.app.ui.Thumb
import com.meclean.app.ui.theme.LocalPalette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val MAX_ZOOM = 8f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** Keeps the zoomed image from being dragged past its own edges. */
private fun clampOffset(o: Offset, scale: Float, w: Float, h: Float): Offset {
    val maxX = (scale - 1f) * w / 2f
    val maxY = (scale - 1f) * h / 2f
    return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
}

/**
 * Full-screen compare. Pinch to zoom, drag to pan, double-tap to zoom in/out.
 * The zoom level and position are SHARED between the images of the group, so switching with the
 * arrows or thumbnails shows the same spot of the next image for a direct comparison.
 */
@Composable
fun ViewerScreen(vm: MainViewModel, groupId: Long, startIndex: Int, onBack: () -> Unit) {
    val result by vm.result.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val group = result?.groups?.firstOrNull { it.id == groupId }

    var index by rememberSaveable { mutableIntStateOf(startIndex) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val ctx = LocalContext.current
    val countState = rememberUpdatedState(group?.items?.size ?: 0)
    var showHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(2000)
        showHint = false
    }

    ScreenBackground {
        val p = LocalPalette.current
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            val items = group?.items.orEmpty()
            val i = if (items.isEmpty()) 0 else index.coerceIn(0, items.lastIndex)
            val item = items.getOrNull(i)

            // ---- top bar
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.card)
                        .clickable(role = Role.Button, onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "ย้อนกลับ", tint = p.text)
                }
                Column(Modifier.weight(1f)) {
                    Text(item?.image?.displayName ?: "", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    if (item != null) {
                        Text(
                            "รูปที่ ${i + 1} / ${items.size} · ${item.image.width}×${item.image.height} · ${formatBytes(item.image.sizeBytes)}",
                            color = p.muted, fontSize = 12.sp, maxLines = 1,
                        )
                    }
                }
                if (item != null) {
                    val del = item.image.id in selected
                    Badge(
                        if (del) "ลบ" else if (item.recommendedKeep) "เก็บไว้ · แนะนำ" else "เก็บไว้",
                        if (del) Color(0xFFF0ABFC) else Color(0xFF7C3AED),
                        if (del) Color(0xFF3B0764) else Color.White,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            if (item == null) {
                Text("กลุ่มนี้ถูกจัดการแล้ว", color = p.text, fontSize = 15.sp, modifier = Modifier.padding(16.dp))
                return@Column
            }

            // ---- zoomable image
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black),
            ) {
                val w = constraints.maxWidth.toFloat()
                val h = constraints.maxHeight.toFloat()
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(w, h) {
                            val swipePx = 80.dp.toPx()
                            var lastTapTime = 0L
                            var lastTapPos = Offset.Zero
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val slop = viewConfiguration.touchSlop
                                var accumZoom = 1f
                                var totalPan = Offset.Zero
                                var pastSlop = false
                                var multi = false
                                var lastTime = down.uptimeMillis
                                do {
                                    val event = awaitPointerEvent()
                                    if (event.changes.count { it.pressed } >= 2) multi = true
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    event.changes.forEach { if (it.uptimeMillis > lastTime) lastTime = it.uptimeMillis }
                                    accumZoom *= zoom
                                    totalPan += pan
                                    if (!pastSlop && (abs(1f - accumZoom) > 0.03f || totalPan.getDistance() > slop)) pastSlop = true
                                    if (pastSlop) {
                                        if (multi || scale > 1.05f) {
                                            val newScale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                                            scale = newScale
                                            offset = if (newScale <= 1.001f) Offset.Zero else clampOffset(offset + pan, newScale, w, h)
                                        }
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })

                                if (!pastSlop && !multi) {
                                    // a tap: two quick taps near each other = double tap
                                    if (lastTime - lastTapTime <= viewConfiguration.doubleTapTimeoutMillis &&
                                        (down.position - lastTapPos).getDistance() < 120f
                                    ) {
                                        lastTapTime = 0L
                                        if (scale > 1.05f) {
                                            scale = 1f
                                            offset = Offset.Zero
                                        } else {
                                            val center = Offset(w / 2f, h / 2f)
                                            val target = (center - down.position) * (DOUBLE_TAP_ZOOM - 1f)
                                            scale = DOUBLE_TAP_ZOOM
                                            offset = clampOffset(target, DOUBLE_TAP_ZOOM, w, h)
                                        }
                                    } else {
                                        lastTapTime = lastTime
                                        lastTapPos = down.position
                                    }
                                } else if (pastSlop && !multi && scale <= 1.05f &&
                                    abs(totalPan.x) > swipePx && abs(totalPan.x) > abs(totalPan.y)
                                ) {
                                    // single-finger horizontal swipe while not zoomed: change image
                                    val cur = index.coerceIn(0, (countState.value - 1).coerceAtLeast(0))
                                    if (totalPan.x < 0f) {
                                        if (cur < countState.value - 1) index = cur + 1
                                    } else if (cur > 0) {
                                        index = cur - 1
                                    }
                                }
                            }
                        },
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(ctx).data(item.image.uri).size(2048).build(),
                        contentDescription = item.image.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }
                if (showHint && scale <= 1.05f) {
                    Text(
                        "ปัดซ้าย-ขวาเพื่อเปลี่ยนรูป",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x8C000000))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Text(
                    if (scale > 1.05f) "ซูม ${(scale * 100).roundToInt()}% · แตะสองครั้งเพื่อย่อกลับ" else "บีบนิ้วเพื่อซูม · แตะสองครั้งเพื่อขยาย",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x8C000000))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(10.dp))

            // ---- switch image (zoom is kept, so the same spot is compared)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ArrowButton(left = true, enabled = i > 0) { index = i - 1 }
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(items, key = { _, g -> g.image.id }) { idx, g ->
                        val shape = RoundedCornerShape(12.dp)
                        Box(
                            Modifier
                                .size(60.dp)
                                .clip(shape)
                                .border(BorderStroke(if (idx == i) 3.dp else 1.dp, if (idx == i) p.accent else p.cardBorder), shape)
                                .clickable(role = Role.Tab) { index = idx },
                        ) {
                            Thumb(g.image.uri, Modifier.fillMaxSize().alpha(if (g.image.id in selected) 0.55f else 1f), sizePx = 200)
                        }
                    }
                }
                ArrowButton(left = false, enabled = i < items.lastIndex) { index = i + 1 }
            }
            Spacer(Modifier.height(10.dp))

            // ---- keep / delete this image
            val del = item.image.id in selected
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton(
                    "เก็บรูปนี้",
                    onClick = { if (del) vm.toggleSelect(item.image.id) },
                    modifier = Modifier.weight(1f),
                    enabled = del,
                )
                PrimaryButton(
                    "ลบรูปนี้",
                    onClick = { if (!del) vm.toggleSelect(item.image.id) },
                    modifier = Modifier.weight(1f),
                    enabled = !del,
                )
            }
        }
    }
}

@Composable
private fun ArrowButton(left: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier
            .size(44.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(RoundedCornerShape(14.dp))
            .background(p.card)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (left) Icons.AutoMirrored.Outlined.KeyboardArrowLeft else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = if (left) "รูปก่อนหน้า" else "รูปถัดไป",
            tint = p.text,
        )
    }
}
