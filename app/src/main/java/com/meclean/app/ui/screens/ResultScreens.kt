package com.meclean.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.data.formatBytes
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.MatchKind
import com.meclean.app.ui.Badge
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScreenBackground
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.Thumb
import com.meclean.app.ui.theme.LocalPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun kindMatches(filter: MatchKind?, kind: MatchKind): Boolean = when (filter) {
    null -> true
    MatchKind.SIMILAR -> kind == MatchKind.SIMILAR || kind == MatchKind.AI_SIMILAR
    else -> kind == filter
}

private fun groupTitle(g: DuplicateGroup): String = when (g.kind) {
    MatchKind.EXACT -> "ซ้ำตรงกัน ${g.items.size} รูป"
    MatchKind.SIMILAR -> "คล้ายกัน ${g.items.size} รูป · ${g.similarityPercent}%"
    MatchKind.AI_SIMILAR -> "คล้ายกัน (AI) ${g.items.size} รูป · ${g.similarityPercent}%"
    MatchKind.BLURRY -> "ภาพเบลอ/มืด"
}

@Composable
fun GroupsScreen(
    vm: MainViewModel,
    onTab: (String) -> Unit,
    onReview: (Long) -> Unit,
) {
    val result by vm.result.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val selectedBytes by vm.selectedBytes.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()

    TabScaffold(currentRoute = "groups", onTab = onTab) {
        val p = LocalPalette.current
        val all = result?.groups.orEmpty()
        val shown = all.filter { kindMatches(filter, it.kind) }
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(16.dp))
            Text("ผลสแกน", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                if (result == null) "ยังไม่มีผลสแกน" else "พบ ${all.size} กลุ่ม · ล้างได้ ${formatBytes(all.sumOf { it.savableBytes })}",
                color = p.muted, fontSize = 13.sp,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChipItem("ทั้งหมด", filter == null) { vm.setFilter(null) }
                FilterChipItem("ตรงกัน", filter == MatchKind.EXACT) { vm.setFilter(MatchKind.EXACT) }
                FilterChipItem("คล้ายกัน", filter == MatchKind.SIMILAR) { vm.setFilter(MatchKind.SIMILAR) }
                FilterChipItem("เบลอ/มืด", filter == MatchKind.BLURRY) { vm.setFilter(MatchKind.BLURRY) }
            }
            Spacer(Modifier.height(12.dp))
            if (shown.isEmpty()) {
                GlassCard(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Text(
                        if (result == null) "กลับไปหน้าหลักแล้วกด \"สแกนรูปซ้ำ\" เพื่อเริ่ม" else "ไม่พบรายการในหมวดนี้",
                        color = p.text, fontSize = 15.sp,
                    )
                }
                Spacer(Modifier.weight(1f))
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(shown, key = { it.id }) { g ->
                        GroupCard(g, selected, onToggle = vm::toggleSelect, onOpen = { onReview(g.id) })
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton("เลือกอัตโนมัติ", onClick = vm::autoSelect, modifier = Modifier.weight(1f), enabled = all.isNotEmpty() && !busy)
                PrimaryButton(
                    if (selected.isEmpty()) "ย้ายเข้าถังขยะ" else "ย้ายเข้าถังขยะ (${selected.size}) · ${formatBytes(selectedBytes)}",
                    onClick = { vm.moveSelectionToTrash() },
                    modifier = Modifier.weight(1.4f),
                    enabled = selected.isNotEmpty() && !busy,
                )
            }
        }
    }
}

@Composable
private fun FilterChipItem(text: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(20.dp)
    Text(
        text,
        color = if (selected) Color.White else p.accent,
        fontSize = 14.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (selected) p.accent else p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    )
}

@Composable
private fun GroupCard(
    g: DuplicateGroup,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onOpen: () -> Unit,
) {
    val p = LocalPalette.current
    GlassCard(Modifier.fillMaxWidth(), corner = 22.dp, padding = 14.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val shownItems = g.items.take(3)
            for ((i, item) in shownItems.withIndex()) {
                val isSel = item.image.id in selected
                Box(
                    Modifier
                        .weight(1f)
                        .height(96.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Checkbox) { onToggle(item.image.id) },
                ) {
                    Thumb(item.image.uri, Modifier.fillMaxSize(), sizePx = 300)
                    if (item.recommendedKeep) {
                        Badge("เก็บไว้", p.accent, Color.White, Modifier.align(Alignment.BottomStart).padding(6.dp))
                    }
                    if (isSel) {
                        Badge("ลบ", Color(0xFFF0ABFC), Color(0xFF3B0764), Modifier.align(Alignment.TopEnd).padding(6.dp))
                    }
                    if (i == 2 && g.items.size > 3) {
                        Badge("+${g.items.size - 3}", Color(0xCC000000), Color.White, Modifier.align(Alignment.BottomEnd).padding(6.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(groupTitle(g), color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                val bucket = (g.items.firstOrNull { it.recommendedKeep } ?: g.items.first()).image.bucket
                Text("$bucket · ประหยัด ${formatBytes(g.savableBytes)}", color = p.muted, fontSize = 12.sp)
            }
            OutlineButton("ตรวจสอบ", onClick = onOpen, modifier = Modifier.heightIn(min = 44.dp))
        }
    }
}

@Composable
fun ReviewScreen(
    vm: MainViewModel,
    groupId: Long,
    onOpenViewer: (Int) -> Unit,
    onBack: () -> Unit,
    onNext: (Long?) -> Unit,
) {
    val result by vm.result.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()

    val groups = result?.groups.orEmpty()
    val index = groups.indexOfFirst { it.id == groupId }
    val group = groups.getOrNull(index)

    ScreenBackground {
        val p = LocalPalette.current
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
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
                Column {
                    Text("เทียบรูป", color = p.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (group != null) {
                        Text("กลุ่ม ${index + 1} / ${groups.size} · ${groupTitle(group)}", color = p.muted, fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (group == null) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("กลุ่มนี้ถูกจัดการแล้ว", color = p.text, fontSize = 15.sp)
                }
            } else {
                val pickedInGroup = group.items.filter { it.image.id in selected }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(group.items, key = { it.image.id }) { item ->
                        ReviewTile(
                            item = item,
                            willDelete = item.image.id in selected,
                            onOpen = { onOpenViewer(group.items.indexOf(item).coerceAtLeast(0)) },
                            onToggle = { vm.toggleSelect(item.image.id) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 12.dp) {
                    Text("แตะรูปเพื่อดูเต็มจอ · ปุ่มใต้รูปสลับ \"เก็บ\" / \"ลบ\"", color = p.muted, fontSize = 13.sp)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "เลือกลบ ${pickedInGroup.size} รูป · ประหยัด ${formatBytes(pickedInGroup.sumOf { it.image.sizeBytes })}",
                            color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        OutlineButton(
                            "ตามคำแนะนำ",
                            onClick = { vm.autoSelectGroup(group) },
                            modifier = Modifier.heightIn(min = 44.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlineButton(
                        "ข้ามกลุ่มนี้",
                        onClick = {
                            vm.clearGroupSelection(group)
                            val next = if (groups.size > 1) groups[(index + 1) % groups.size].id else null
                            onNext(next)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    PrimaryButton(
                        "ย้ายเข้าถังขยะ",
                        onClick = { vm.moveSelectionToTrash(group.id) },
                        modifier = Modifier.weight(1.4f),
                        enabled = pickedInGroup.isNotEmpty() && !busy,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReviewTile(item: GroupItem, willDelete: Boolean, onOpen: () -> Unit, onToggle: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(20.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .clip(shape)
                .border(BorderStroke(if (willDelete) 1.dp else 2.dp, if (willDelete) p.cardBorder else p.accent), shape)
                .clickable(role = Role.Image, onClick = onOpen),
        ) {
            Thumb(item.image.uri, Modifier.fillMaxSize(), sizePx = 720)
            if (willDelete) {
                Badge("ลบ", Color(0xFFF0ABFC), Color(0xFF3B0764), Modifier.align(Alignment.TopStart).padding(10.dp))
            } else {
                Badge(
                    if (item.recommendedKeep) "เก็บไว้ · แนะนำ" else "เก็บไว้",
                    Color(0xFF7C3AED), Color.White, Modifier.align(Alignment.TopStart).padding(10.dp),
                )
            }
        }
        if (willDelete) {
            OutlineButton("เปลี่ยนเป็นเก็บ", onClick = onToggle, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp))
        } else {
            OutlineButton("เปลี่ยนเป็นลบ", onClick = onToggle, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp), danger = true)
        }
        Text(item.image.displayName, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        val date = if (item.image.dateTakenMs > 0) SimpleDateFormat("d MMM yy HH:mm", Locale("th", "TH")).format(Date(item.image.dateTakenMs)) else ""
        Text(
            "${item.image.width}×${item.image.height} · ${formatBytes(item.image.sizeBytes)}\n${item.image.bucket}${if (date.isNotEmpty()) " · $date" else ""}",
            color = p.muted, fontSize = 12.sp, lineHeight = 17.sp,
        )
    }
}

@Composable
fun DoneScreen(vm: MainViewModel, onHome: () -> Unit, onTrash: () -> Unit) {
    val last by vm.lastBatch.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    ScreenBackground {
        val p = LocalPalette.current
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Spacer(Modifier.height(32.dp))
            Box(
                Modifier.size(96.dp).clip(CircleShape).background(p.ctaBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
            }
            Text("ย้ายเข้าถังขยะสำเร็จ", color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (last != null) {
                Text(
                    "ย้าย ${last!!.count} รูป (${formatBytes(last!!.bytes)}) เข้าถังขยะแล้ว\n" +
                        "พื้นที่จะว่างจริงเมื่อลบถาวรจากถังขยะ หรือครบ 30 วัน",
                    color = p.muted, fontSize = 15.sp, textAlign = TextAlign.Center, lineHeight = 22.sp,
                )
            }
            GlassCard(Modifier.fillMaxWidth(), corner = 22.dp) {
                val remain = result?.groups?.size ?: 0
                Text("เหลืออีก $remain กลุ่มที่ยังไม่ได้จัดการ", color = p.text, fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Text("กู้คืนรูปได้ในหน้าถังขยะภายใน 30 วัน", color = p.muted, fontSize = 12.sp)
            }
            if (last != null) {
                GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 12.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (last!!.undone) "กู้คืนแล้ว" else "ย้าย ${last!!.count} รูปเข้าถังขยะ",
                            color = p.text, fontSize = 14.sp,
                        )
                        OutlineButton("เลิกทำ", onClick = { vm.undoLast() }, enabled = !last!!.undone && !busy)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            PrimaryButton("กลับหน้าหลัก", onClick = onHome, modifier = Modifier.fillMaxWidth().height(56.dp))
            OutlineButton("ดูถังขยะ", onClick = onTrash, modifier = Modifier.fillMaxWidth().height(52.dp))
        }
    }
}
