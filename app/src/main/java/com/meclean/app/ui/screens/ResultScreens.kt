package com.meclean.app.ui.screens

import com.meclean.app.model.bulkByDefault
import com.meclean.app.model.bulkSelectable
import com.meclean.app.model.singleItems
import android.os.Build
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.data.formatBytes
import com.meclean.app.model.Category
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.ui.Badge
import com.meclean.app.ui.BoxScopePlay
import com.meclean.app.ui.ExtTile
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.BatchKind
import com.meclean.app.ui.GroupFilter
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.NoteBox
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScreenBackground
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.Thumb
import com.meclean.app.ui.formatDuration
import com.meclean.app.ui.icon
import com.meclean.app.ui.label
import com.meclean.app.ui.openExternally
import com.meclean.app.ui.theme.LocalPalette
import com.meclean.app.ui.visibleGroups
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val PinkBadgeBg = Color(0xFFFDA4AF)
private val PinkBadgeFg = Color(0xFF4C0519)

private fun unitOf(c: Category): String = when (c) {
    Category.IMAGE -> "รูป"
    Category.VIDEO -> "คลิป"
    Category.FILE -> "ไฟล์"
    Category.FOLDER -> "โฟลเดอร์"
}

private fun groupTitle(g: DuplicateGroup): String {
    val n = g.items.size
    val u = unitOf(g.category)
    return when (g.kind) {
        MatchKind.EXACT -> if (g.category == Category.FILE) "ซ้ำเป๊ะ $n $u" else "ซ้ำตรงกัน $n $u"
        MatchKind.SIMILAR -> "คล้ายกัน $n $u · ${g.similarityPercent}%"
        MatchKind.AI_SIMILAR -> "คล้ายกัน (AI) $n $u · ${g.similarityPercent}%"
        MatchKind.EDITED -> "แต่งภาพ/ต่างบางจุด $n $u"
        MatchKind.BLURRY -> "ภาพเบลอ/มืด"
        MatchKind.CONTENT -> "เนื้อหาเหมือนกัน $n $u · ข้อความตรงกัน"
        MatchKind.NEAR -> "เวอร์ชันใกล้เคียง $n $u · ${g.similarityPercent}%"
        MatchKind.EMPTY -> "โฟลเดอร์ว่าง"
        MatchKind.HIDDEN_ONLY -> "โฟลเดอร์ที่มีแต่ไฟล์ซ่อน"
    }
}

private fun filtersFor(tab: Category): List<Pair<GroupFilter, String>> = when (tab) {
    Category.IMAGE -> listOf(
        GroupFilter.ALL to "ทั้งหมด",
        GroupFilter.SCREENSHOTS to "ภาพหน้าจอ",
        GroupFilter.CHAT to "แอปแชท",
        GroupFilter.EXACT to "ตรงกัน",
        GroupFilter.SIMILAR to "คล้ายกัน",
        GroupFilter.BLURRY to "เบลอ",
    )
    Category.VIDEO -> listOf(
        GroupFilter.ALL to "ทั้งหมด",
        GroupFilter.EXACT to "ตรงกัน",
        GroupFilter.SIMILAR to "คล้ายกัน",
        GroupFilter.CHAT to "แอปแชท",
    )
    Category.FILE -> listOf(
        GroupFilter.ALL to "ทั้งหมด",
        GroupFilter.EXACT to "ซ้ำเป๊ะ",
        GroupFilter.CONTENT to "เนื้อหาเหมือน",
        GroupFilter.NEAR to "ใกล้เคียง",
    )
    Category.FOLDER -> emptyList()
}

private fun savedLabel(ms: Long): String {
    val day = SimpleDateFormat("yyyyMMdd", Locale.US)
    val d = Date(ms)
    return if (day.format(d) == day.format(Date())) {
        SimpleDateFormat("HH:mm", Locale("th", "TH")).format(d) + " วันนี้"
    } else {
        SimpleDateFormat("d MMM HH:mm", Locale("th", "TH")).format(d)
    }
}

@Composable
fun GroupsScreen(
    vm: MainViewModel,
    onTab: (String) -> Unit,
    onReview: (Long) -> Unit,
) {
    val result by vm.result.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val selectedInTab by vm.selectedInTab.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val bulk by vm.bulk.collectAsStateWithLifecycle()
    var askKinds by remember { mutableStateOf(false) }
    var confirmFolders by remember { mutableStateOf(false) }
    var folderCount by remember { mutableIntStateOf(0) }

    TabScaffold(currentRoute = "groups", onTab = onTab) {
        val p = LocalPalette.current
        val all = result?.groups.orEmpty()
        val counts = Category.values().associateWith { c -> all.count { it.category == c } }
        val shown = visibleGroups(result, tab, filter)
        // picks of this tab that the current filter hides: they are never moved from here
        val hiddenPicks = if (filter == GroupFilter.ALL || selected.isEmpty()) 0 else {
            val shownIds = shown.map { it.id }.toHashSet()
            all.filter { it.category == tab && it.id !in shownIds }.sumOf { g -> g.items.count { it.image.id in selected } }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(14.dp))
            Text("ผลสแกน", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                result?.let { "บันทึกไว้แล้ว · ${savedLabel(it.finishedAtMs)}" } ?: "ยังไม่มีผลสแกน",
                color = p.muted, fontSize = 13.sp,
            )
            Spacer(Modifier.height(10.dp))
            CategoryTabBar(tab, counts, onSelect = { vm.setTab(it) })
            val chips = filtersFor(tab)
            if (chips.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((f, label) in chips) FilterChipItem(label, filter == f) { vm.setFilter(f) }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (shown.isNotEmpty()) {
                Text(
                    if (tab == Category.FOLDER) "${shown.sumOf { it.items.size }} โฟลเดอร์"
                    else "${shown.size} กลุ่ม · ล้างได้ ${formatBytes(shown.sumOf { it.savableBytes })}",
                    color = p.muted, fontSize = 13.sp,
                )
                Spacer(Modifier.height(8.dp))
            }
            if (shown.isEmpty()) {
                val scanned = result?.categories?.contains(tab) == true
                GlassCard(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Text(
                        if (scanned) "ไม่พบรายการซ้ำ" else "ยังไม่ได้สแกนหมวดนี้",
                        color = p.text, fontSize = 15.sp,
                    )
                    if (!scanned) {
                        Text("กลับไปหน้าหลัก เลือกหมวดนี้แล้วกดสแกน", color = p.muted, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (tab) {
                        Category.IMAGE, Category.VIDEO -> items(shown, key = { "g${it.id}" }) { g ->
                            MediaGroupCard(g, selected, onToggle = vm::toggleSelect, onOpen = { onReview(g.id) })
                        }
                        Category.FILE -> items(shown, key = { "g${it.id}" }) { g ->
                            FileGroupCard(g, selected, onToggle = vm::toggleSelect)
                        }
                        Category.FOLDER -> {
                            val empty = shown.filter { it.kind != MatchKind.HIDDEN_ONLY }.flatMap { it.items }
                            val hidden = shown.filter { it.kind == MatchKind.HIDDEN_ONLY }.flatMap { it.items }
                            if (empty.isNotEmpty()) {
                                item(key = "h_empty") {
                                    SectionHeader("ว่างจริง ${empty.size} โฟลเดอร์", "ไม่มีไฟล์ซ่อน · เลือกทั้งหมดได้")
                                }
                                items(empty, key = { "f${it.image.id}" }) { gi ->
                                    FolderRow(gi, selected, onToggle = vm::toggleSelect)
                                }
                            }
                            if (hidden.isNotEmpty()) {
                                item(key = "h_hidden") {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        SectionHeader("ดูว่างแต่มีไฟล์ซ่อน ${hidden.size} โฟลเดอร์", null)
                                        NoteBox("ต้องเลือกเอง ลบแล้วไฟล์ซ่อนหายด้วย")
                                    }
                                }
                                items(hidden, key = { "f${it.image.id}" }) { gi ->
                                    FolderRow(gi, selected, onToggle = vm::toggleSelect)
                                }
                            }
                            item(key = "foot") {
                                Text(
                                    "ข้ามโฟลเดอร์ระบบ (DCIM, Pictures, Download, Android) และโฟลเดอร์ขึ้นต้นด้วยจุดเสมอ",
                                    color = p.muted, fontSize = 12.sp, lineHeight = 17.sp,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (hiddenPicks > 0) {
                Spacer(Modifier.height(8.dp))
                NoteBox("เลือกไว้อีก $hiddenPicks รายการในตัวกรองอื่น จะไม่ถูกย้ายในครั้งนี้", Modifier.fillMaxWidth())
            }
            val kinds = shown.mapTo(LinkedHashSet()) { it.kind }.filterTo(LinkedHashSet()) { it.bulkSelectable }
            // "select all" was used on this very list: the button takes it back
            val undo = selectedInTab > 0 && bulk == (tab to filter)
            if (undo && tab != Category.FOLDER) {
                val taken = shown.filter { g -> g.kind != MatchKind.EXACT && g.items.any { it.image.id in selected } }.mapTo(HashSet()) { it.kind }
                val note = when {
                    MatchKind.EDITED in taken -> (if (MatchKind.BLURRY in taken) "ภาพเบลอ/มืดไม่มีใบสำรอง · " else "") + "กลุ่มแต่งภาพ/ต่างบางจุด แต่ละใบไม่เหมือนกันทั้งหมด (สลิปอาจต่างกันแค่ตัวเลข) กด \"ตรวจสอบ\" ก่อนลบ กู้คืนจากถังขยะได้ประมาณ 30 วัน"
                    MatchKind.BLURRY in taken -> "ภาพเบลอ/มืดที่เลือกไม่มีใบสำรอง แตะรูปเพื่อเก็บไว้ได้ กู้คืนจากถังขยะได้ประมาณ 30 วัน"
                    taken.isEmpty() -> null
                    tab == Category.FILE -> "ไฟล์ที่แค่คล้ายกันอาจมีเนื้อหาต่างกัน แตะ \"ลบ\" เพื่อเก็บไว้ได้ กู้คืนจากถังขยะได้ประมาณ 30 วัน"
                    else -> "${unitOf(tab)}ที่แค่คล้ายกันอาจเป็นคนละจังหวะ แตะเพื่อเก็บไว้ได้ กลุ่มที่มีเกิน 3 ${unitOf(tab)}กด \"ตรวจสอบ\" เพื่อดูครบ กู้คืนจากถังขยะได้ประมาณ 30 วัน"
                }
                if (note != null) {
                    Spacer(Modifier.height(8.dp))
                    NoteBox(note, Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton(
                    if (undo) "ยกเลิกที่เลือก" else "เลือกทั้งหมด",
                    onClick = {
                        when {
                            undo -> vm.unselectShown()
                            // the filter already says what is meant, unless edited copies are among them
                            (filter in KIND_FILTERS && MatchKind.EDITED !in kinds) || (kinds.size == 1 && kinds.first().bulkByDefault) -> vm.selectAll(kinds)
                            else -> askKinds = true
                        }
                    },
                    modifier = Modifier.weight(1f), enabled = kinds.isNotEmpty() && !busy,
                )
                if (tab == Category.FOLDER) {
                    PrimaryButton(
                        "ลบโฟลเดอร์ ($selectedInTab)",
                        onClick = {
                            folderCount = vm.pickedFolderCount()
                            confirmFolders = true
                        },
                        modifier = Modifier.weight(1.4f),
                        enabled = selectedInTab > 0 && !busy,
                    )
                } else {
                    PrimaryButton(
                        "ย้ายเข้าถังขยะ ($selectedInTab)",
                        onClick = { vm.moveSelectionToTrash() },
                        modifier = Modifier.weight(1.4f),
                        enabled = selectedInTab > 0 && !busy,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        if (askKinds) {
            KindSheet(tab, shown, selected, onDismiss = { askKinds = false }) { kinds ->
                askKinds = false
                vm.selectAll(kinds)
            }
        }
        if (confirmFolders) {
            AlertDialog(
                onDismissRequest = { confirmFolders = false },
                title = { Text("ลบ $folderCount โฟลเดอร์ว่าง?") },
                text = { Text("โฟลเดอร์จะไม่ผ่านถังขยะ และกู้คืนไม่ได้อีก (ถ้ามีไฟล์ซ่อนอยู่ข้างใน จะถูกลบไปด้วย)") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmFolders = false
                        vm.deleteSelectedFolders()
                    }) { Text("ลบ") }
                },
                dismissButton = { TextButton(onClick = { confirmFolders = false }) { Text("ยกเลิก") } },
            )
        }
    }
}

/** Chips that already say which kind is meant: "select all" does not ask again. */
private val KIND_FILTERS = setOf(GroupFilter.EXACT, GroupFilter.SIMILAR, GroupFilter.BLURRY, GroupFilter.CONTENT, GroupFilter.NEAR)

/** "เลือกอะไรบ้าง?": which kinds of groups "select all" takes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KindSheet(tab: Category, groups: List<DuplicateGroup>, selected: Set<Long>, onDismiss: () -> Unit, onPick: (Set<MatchKind>) -> Unit) {
    val p = LocalPalette.current
    val unit = unitOf(tab)
    val byKind = remember(groups) { groups.filter { it.kind.bulkSelectable }.groupBy { it.kind }.toSortedMap() }
    var ticked by remember { mutableStateOf(byKind.keys.filter { it.bulkByDefault }.toSet()) }
    fun count(l: List<DuplicateGroup>) = l.sumOf { if (it.kind.singleItems) it.items.size else it.items.size - 1 }
    val chosen = byKind.filterKeys { it in ticked }.values.flatten()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text("เลือกอะไรบ้าง?", color = p.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text("กลุ่มที่ซ้ำหรือคล้ายกันเก็บไว้ 1 ${unit}เสมอ", color = p.muted, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            for ((kind, l) in byKind) {
                val on = kind in ticked
                val (name, hint) = when (kind) {
                    MatchKind.EXACT -> "ตรงกันทุกไบต์" to "${l.size} กลุ่ม"
                    MatchKind.SIMILAR -> "คล้ายกัน" to "${l.size} กลุ่ม · อาจเป็นคนละจังหวะ"
                    MatchKind.AI_SIMILAR -> "คล้ายกัน (AI)" to "${l.size} กลุ่ม · อาจเป็นคนละจังหวะ"
                    MatchKind.EDITED -> "แต่งภาพ/ต่างบางจุด" to "${l.size} กลุ่ม · สี ครอป หรือข้อความต่างกัน ดูก่อนลบ"
                    MatchKind.BLURRY -> "ภาพเบลอ/มืด" to "ไม่มีใบสำรอง จะถูกเลือกทุกรูป"
                    MatchKind.CONTENT -> "เนื้อหาเหมือนกัน" to "${l.size} กลุ่ม · รูปในไฟล์อาจต่างกัน"
                    MatchKind.NEAR -> "เวอร์ชันใกล้เคียง" to "${l.size} กลุ่ม · อาจเป็นคนละฉบับ เปิดดูก่อนลบ"
                    MatchKind.EMPTY, MatchKind.HIDDEN_ONLY -> "โฟลเดอร์ว่าง" to "${l.size} โฟลเดอร์"
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .toggleable(value = on, role = Role.Checkbox) { ticked = if (on) ticked - kind else ticked + kind }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    CheckMark(on)
                    Column(Modifier.weight(1f)) {
                        Text(name, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(hint, color = p.muted, fontSize = 12.sp)
                    }
                    Text("${count(l)} $unit", color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            // picks made before stay, also those of a kind that is not ticked here
            val before = groups.filter { it.kind !in ticked }.sumOf { g ->
                val n = g.items.count { it.image.id in selected }
                if (!g.kind.singleItems && n == g.items.size) n - 1 else n
            }
            if (before > 0) NoteBox("ที่เลือกไว้ก่อนหน้านี้อีก $before ${unit}ยังเลือกอยู่", Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton("ยกเลิก", onClick = onDismiss, modifier = Modifier.weight(0.6f))
                PrimaryButton(
                    if (chosen.isEmpty()) "ยังไม่ได้เลือก" else "เลือก ${count(chosen)} $unit · ${formatBytes(chosen.sumOf { it.savableBytes })}",
                    onClick = { onPick(ticked) }, modifier = Modifier.weight(1f), enabled = chosen.isNotEmpty(),
                )
            }
        }
    }
}

@Composable
private fun CheckMark(on: Boolean) {
    val p = LocalPalette.current
    Box(
        Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (on) p.accent else Color.Transparent)
            .border(BorderStroke(1.5.dp, if (on) p.accent else p.muted), RoundedCornerShape(7.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (on) Icon(Icons.Rounded.Check, contentDescription = null, tint = if (p.dark) Color(0xFF052E1C) else Color.White, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun CategoryTabBar(current: Category, counts: Map<Category, Int>, onSelect: (Category) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    val selFg = if (p.dark) Color(0xFF052E1C) else Color.White
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (c in Category.values()) {
            val sel = c == current
            val n = counts[c] ?: 0
            Row(
                Modifier
                    .weight(if (sel) 2.3f else 1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (sel) p.accent else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(c) }
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(c.icon(), contentDescription = c.label(), tint = if (sel) selFg else p.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(4.dp))
                Text(
                    if (sel) "${c.label()} $n" else "$n",
                    color = if (sel) selFg else p.muted,
                    fontSize = 12.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
        color = if (selected) (if (p.dark) Color(0xFF052E1C) else Color.White) else p.accent,
        fontSize = 14.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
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
private fun SectionHeader(title: String, sub: String?) {
    val p = LocalPalette.current
    Column(Modifier.padding(top = 4.dp)) {
        Text(title, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (sub != null) Text(sub, color = p.muted, fontSize = 12.sp)
    }
}

/** IMAGE and VIDEO groups: a row of thumbnails + title + review button. */
@Composable
private fun MediaGroupCard(
    g: DuplicateGroup,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onOpen: () -> Unit,
) {
    val p = LocalPalette.current
    val video = g.category == Category.VIDEO
    GlassCard(Modifier.fillMaxWidth(), corner = 22.dp, padding = 14.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val shownItems = g.items.take(3)
            for ((i, item) in shownItems.withIndex()) {
                val isSel = item.image.id in selected
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(96.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Checkbox) { onToggle(item.image.id) },
                    ) {
                        Thumb(item.image.uri, Modifier.fillMaxSize(), sizePx = 300)
                        if (video) {
                            BoxScopePlay(Modifier.align(Alignment.Center), size = 30.dp)
                            Badge(formatDuration(item.image.durationMs), Color(0xCC000000), Color.White, Modifier.align(Alignment.BottomEnd).padding(6.dp))
                        }
                        if (item.recommendedKeep) {
                            Badge("เก็บไว้", p.accent, if (p.dark) Color(0xFF052E1C) else Color.White, Modifier.align(Alignment.BottomStart).padding(6.dp))
                        }
                        if (isSel) {
                            Badge("ลบ", PinkBadgeBg, PinkBadgeFg, Modifier.align(Alignment.TopEnd).padding(6.dp))
                        }
                        if (!video && i == 2 && g.items.size > 3) {
                            Badge("+${g.items.size - 3}", Color(0xCC000000), Color.White, Modifier.align(Alignment.BottomEnd).padding(6.dp))
                        }
                    }
                    if (video) {
                        Text(
                            "${item.image.width}×${item.image.height} · ${formatBytes(item.image.sizeBytes)}",
                            color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    groupTitle(g) + if (video && g.items.size > 3) " (แสดง 3)" else "",
                    color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                )
                val bucket = (g.items.firstOrNull { it.recommendedKeep } ?: g.items.first()).image.bucket
                Text("$bucket · ประหยัด ${formatBytes(g.savableBytes)}", color = p.muted, fontSize = 12.sp, maxLines = 1)
            }
            OutlineButton("ตรวจสอบ", onClick = onOpen, modifier = Modifier.heightIn(min = 44.dp))
        }
    }
}

@Composable
private fun FileGroupCard(g: DuplicateGroup, selected: Set<Long>, onToggle: (Long) -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth(), corner = 22.dp, padding = 14.dp) {
        Text(groupTitle(g), color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (g.kind == MatchKind.NEAR) {
            Spacer(Modifier.height(6.dp))
            NoteBox("คล้ายกันมาก แต่อาจเป็นคนละฉบับ · เปิดดูก่อนลบ", Modifier.fillMaxWidth())
        }
        if (g.kind == MatchKind.CONTENT) {
            Spacer(Modifier.height(6.dp))
            NoteBox("เทียบเฉพาะข้อความ รูปในไฟล์อาจต่างกัน · เปิดดูก่อนลบ", Modifier.fillMaxWidth())
        }
        val rows = if (expanded) g.items else g.items.take(3)
        for (item in rows) {
            val img = item.image
            val isSel = img.id in selected
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtTile(img.displayName, Modifier.size(42.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        img.displayName,
                        color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(role = Role.Button) { openExternally(ctx, img) },
                    )
                    val date = if (img.dateModifiedSec > 0) SimpleDateFormat("d MMM yy", Locale("th", "TH")).format(Date(img.dateModifiedSec * 1000L)) else ""
                    Text(
                        listOf(img.bucket, formatBytes(img.sizeBytes), date).filter { it.isNotEmpty() }.joinToString(" · "),
                        color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    Modifier.heightIn(min = 40.dp).clickable(role = Role.Checkbox) { onToggle(img.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSel) Badge("ลบ", PinkBadgeBg, PinkBadgeFg)
                    else Badge("เก็บไว้", p.accent, if (p.dark) Color(0xFF052E1C) else Color.White)
                }
            }
        }
        if (!expanded && g.items.size > 3) {
            Text(
                "+ อีก ${g.items.size - 3} ไฟล์",
                color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .heightIn(min = 40.dp)
                    .clickable(role = Role.Button) { expanded = true }
                    .padding(vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun FolderRow(gi: GroupItem, selected: Set<Long>, onToggle: (Long) -> Unit) {
    val p = LocalPalette.current
    val img = gi.image
    val isSel = img.id in selected
    GlassCard(
        Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { onToggle(img.id) },
        corner = 16.dp, padding = 12.dp,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (isSel) p.accent else Color.Transparent)
                    .border(BorderStroke(1.5.dp, if (isSel) p.accent else p.muted), RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (isSel) Icon(Icons.Rounded.Check, contentDescription = null, tint = if (p.dark) Color(0xFF052E1C) else Color.White, modifier = Modifier.size(16.dp))
            }
            Icon(Icons.Rounded.Folder, contentDescription = null, tint = p.accent, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(img.displayName, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val path = img.relativePath?.takeIf { it.isNotBlank() } ?: img.path ?: img.uri
                Text(path, color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val info = if (img.hiddenFiles.isNotEmpty()) {
                    "มีไฟล์ซ่อน ${img.hiddenFiles.size} ไฟล์ (${img.hiddenFiles.take(2).joinToString(", ")}${if (img.hiddenFiles.size > 2) " ..." else ""})"
                } else if (img.dateModifiedSec > 0) {
                    "ว่าง · แก้ไขล่าสุด " + SimpleDateFormat("d MMM yy", Locale("th", "TH")).format(Date(img.dateModifiedSec * 1000L))
                } else "ว่าง"
                Text(info, color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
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
    val ctx = LocalContext.current

    val allGroups = result?.groups.orEmpty()
    val group = allGroups.firstOrNull { it.id == groupId }
    // "next group" walks the groups of the same category only
    val groups = if (group == null) allGroups else allGroups.filter { it.category == group.category }
    val index = groups.indexOfFirst { it.id == groupId }
    val isVideo = group?.category == Category.VIDEO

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
                    Text(if (isVideo) "เทียบวิดีโอ" else "เทียบรูป", color = p.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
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
                val nextId = if (groups.size > 1) groups[(index + 1) % groups.size].id else null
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
                            onOpen = {
                                if (item.image.category == Category.VIDEO) openExternally(ctx, item.image)
                                else onOpenViewer(group.items.indexOf(item).coerceAtLeast(0))
                            },
                            onToggle = { vm.toggleSelect(item.image.id) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 12.dp) {
                    Text(
                        if (isVideo) "แตะวิดีโอเพื่อเปิดดู · ปุ่มใต้คลิปสลับ \"เก็บ\" / \"ลบ\""
                        else "แตะรูปเพื่อดูเต็มจอ · ปุ่มใต้รูปสลับ \"เก็บ\" / \"ลบ\"",
                        color = p.muted, fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "เลือกลบ ${pickedInGroup.size} ${if (isVideo) "คลิป" else "รูป"} · ประหยัด ${formatBytes(pickedInGroup.sumOf { it.image.sizeBytes })}",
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
                // "Not a duplicate": keep everything, never show this group again
                val npShape = RoundedCornerShape(18.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(npShape)
                        .background(p.card)
                        .border(BorderStroke(1.dp, p.accent), npShape)
                        .clickable(role = Role.Button) {
                            vm.markNotDuplicate(group)
                            onNext(nextId)
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val blurry = group.kind == MatchKind.BLURRY
                    Text(if (blurry) "เก็บไว้" else "ไม่ใช่ภาพซ้ำ", color = p.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (blurry) "ตั้งใจเก็บรูปนี้ ไม่แจ้งว่าเบลอ/มืดอีก" else "เก็บทั้งกลุ่ม และไม่แสดงอีกในการสแกนครั้งหน้า",
                        color = p.muted, fontSize = 12.sp, textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlineButton(
                        "ข้ามกลุ่มนี้",
                        onClick = {
                            vm.clearGroupSelection(group)
                            onNext(nextId)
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
    val video = item.image.category == Category.VIDEO
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .clip(shape)
                .border(BorderStroke(if (willDelete) 1.dp else 2.dp, if (willDelete) p.cardBorder else p.accent), shape)
                .clickable(role = if (video) Role.Button else Role.Image, onClick = onOpen),
        ) {
            Thumb(item.image.uri, Modifier.fillMaxSize(), sizePx = 720)
            if (video) {
                BoxScopePlay(Modifier.align(Alignment.Center), size = 48.dp)
                Badge(formatDuration(item.image.durationMs), Color(0xCC000000), Color.White, Modifier.align(Alignment.BottomEnd).padding(10.dp))
            }
            if (willDelete) {
                Badge("ลบ", PinkBadgeBg, PinkBadgeFg, Modifier.align(Alignment.TopStart).padding(10.dp))
            } else {
                Badge(
                    if (item.recommendedKeep) "เก็บไว้ · แนะนำ" else "เก็บไว้",
                    Color(0xFF059669), Color.White, Modifier.align(Alignment.TopStart).padding(10.dp),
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
    val storage by vm.storage.collectAsStateWithLifecycle()
    ScreenBackground {
        val p = LocalPalette.current
        val b = last
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier.size(88.dp).clip(CircleShape).background(p.ctaBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(44.dp))
            }
            Text("ล้างสำเร็จ", color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (b != null) {
                val what = if (b.kind == BatchKind.FOLDER) "ลบ ${b.label} แล้ว" else "ย้าย ${b.label} เข้าถังขยะแล้ว"
                Text(what, color = p.text, fontSize = 15.sp, textAlign = TextAlign.Center)
                Text(
                    if (b.kind == BatchKind.FOLDER) "ได้พื้นที่คืน ${formatBytes(b.bytes)}"
                    else if (b.undone) "กู้คืนกลับที่เดิมแล้ว"
                    else "รอคืน ${formatBytes(b.bytes)} เมื่อลบถาวร",
                    color = p.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                )

                val before = b.spaceBefore ?: storage
                val after = b.spaceAfter ?: storage
                GlassCard(Modifier.fillMaxWidth(), corner = 22.dp) {
                    Text("พื้นที่ว่างของเครื่อง", color = p.muted, fontSize = 13.sp)
                    Text(
                        "${gbText(before.freeBytes)} → ${gbText(after.freeBytes)} GB",
                        color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(10.dp))
                    val usedFrac = if (after.totalBytes > 0) (after.usedBytes.toFloat() / after.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(p.track)) {
                        if (usedFrac > 0f) Box(Modifier.fillMaxWidth(usedFrac).height(8.dp).clip(RoundedCornerShape(4.dp)).background(p.accent))
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("ใช้ ${gbText(after.usedBytes)} GB", color = p.muted, fontSize = 12.sp)
                        Text("ทั้งหมด ${gbText(after.totalBytes)} GB", color = p.muted, fontSize = 12.sp)
                    }
                }
                if (b.kind != BatchKind.FOLDER && !b.undone) {
                    NoteBox(
                        "ไฟล์ในถังขยะยังกินพื้นที่อยู่ จะได้พื้นที่คืนเมื่อลบถาวรในหน้าถังขยะ หรือเมื่อครบ 30 วัน",
                        Modifier.fillMaxWidth(),
                    )
                }
            }
            GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 14.dp) {
                val remain = result?.groups?.size ?: 0
                Text("เหลืออีก $remain กลุ่มที่ยังไม่ได้จัดการ", color = p.text, fontSize = 15.sp)
            }
            if (b != null && b.canUndo) {
                GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 12.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("ย้าย ${b.label} เข้าถังขยะ", color = p.text, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                        OutlineButton("เลิกทำ", onClick = { vm.undoLast() }, enabled = !busy)
                    }
                }
            } else if (b != null && b.undone) {
                Text("กู้คืนแล้ว", color = p.muted, fontSize = 14.sp)
            }
            Spacer(Modifier.height(4.dp))
            PrimaryButton("กลับหน้าหลัก", onClick = onHome, modifier = Modifier.fillMaxWidth().height(56.dp))
            OutlineButton("ดูถังขยะ", onClick = onTrash, modifier = Modifier.fillMaxWidth().height(52.dp))
        }
    }
}

private fun gbText(bytes: Long): String {
    val v = bytes / 1_000_000_000.0
    return if (v < 10.0) String.format(Locale.US, "%.1f", v) else String.format(Locale.US, "%.0f", v)
}
