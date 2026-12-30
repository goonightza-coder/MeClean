package com.meclean.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.MeCleanApp
import com.meclean.app.face.FaceRow
import com.meclean.app.face.PeopleData
import com.meclean.app.face.PeoplePhase
import com.meclean.app.face.PeopleProgress
import com.meclean.app.face.Person
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.NoteBox
import com.meclean.app.ui.OnResume
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.PeopleViewModel
import com.meclean.app.ui.Permissions
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScreenBackground
import com.meclean.app.ui.Thumb
import com.meclean.app.ui.openExternally
import com.meclean.app.ui.theme.LocalPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun num(n: Int): String = String.format(Locale.US, "%,d", n)

/** The name inside a Thai sentence: "คนที่ 3" needs its spaces, a name does not. */
private val Person.inText: String get() = name ?: " $label "

/** Round picture of one face, cut from its photo. */
@Composable
fun FaceAvatar(face: FaceRow?, size: Dp, modifier: Modifier = Modifier, selected: Boolean = false) {
    val p = LocalPalette.current
    val crops = (LocalContext.current.applicationContext as MeCleanApp).people.crops
    // key: never show the previous face while the next one loads
    val bitmap by key(face?.id) { produceState(face?.let { crops.cached(it.id) }) { value = face?.let { crops.load(it) } } }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(p.track)
            .border(BorderStroke(if (selected) 3.dp else 1.dp, if (selected) p.accent else p.cardBorder), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        if (b != null) {
            Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.Face, contentDescription = null, tint = p.muted, modifier = Modifier.size(size * 0.5f))
        }
    }
}

/** Overlapping faces, as on the home row. */
@Composable
fun FaceStack(faces: List<FaceRow>, size: Dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(-size / 3)) { for (f in faces) FaceAvatar(f, size) }
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (on) p.accent else p.card)
            .border(BorderStroke(1.dp, if (on) p.accent else p.cardBorder), shape)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (on) (if (p.dark) Color(0xFF052E1C) else Color.White) else p.text,
            fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
        )
    }
}

@Composable
private fun RowCard(onClick: () -> Unit, highlight: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(shape)
            .background(if (highlight) (if (p.dark) Color(0x26FACC15) else Color(0x33FACC15)) else p.card)
            .border(BorderStroke(1.dp, if (highlight) Color(0x66FACC15) else p.cardBorder), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun Line(title: String, sub: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Column(modifier) {
        Text(title, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(sub, color = p.muted, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun ProgressCard(pr: PeopleProgress, onStop: () -> Unit) {
    val p = LocalPalette.current
    GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 14.dp) {
        val f = if (pr.total > 0) (pr.done.toFloat() / pr.total).coerceIn(0f, 1f) else 0f
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val left = remember(pr.done) {
                val spent = System.currentTimeMillis() - pr.startedMs
                if (pr.phase == PeoplePhase.FACES && pr.done >= 20 && pr.startedMs > 0) spent * (pr.total - pr.done) / pr.done else -1L
            }
            Line(
                when (pr.phase) {
                    PeoplePhase.GROUPING -> "กำลังแยกแต่ละคน"
                    PeoplePhase.WAITING -> "กำลังเตรียมข้อมูล"
                    else -> "กำลังหาใบหน้า ${num(pr.done)} / ${num(pr.total)} รูป"
                },
                buildString {
                    append("พบ ${num(pr.faces)} ใบหน้า")
                    if (left >= 0) append(" · เหลือประมาณ " + if (left < 60_000) "ไม่ถึง 1 นาที" else "${left / 60_000 + 1} นาที")
                    append("\nปิดหน้านี้ได้ ทำงานต่อเบื้องหลัง")
                },
                Modifier.weight(1f),
            )
            if (pr.phase != PeoplePhase.GROUPING) OutlineButton("หยุด", onClick = onStop, modifier = Modifier.heightIn(min = 44.dp))
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(p.track)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (pr.phase == PeoplePhase.GROUPING) 1f else f).clip(CircleShape).background(p.ctaBrush))
        }
    }
}

private enum class PeopleTab { MOST, NAMED, TOGETHER }

/** "คนในรูป": the introduction until it is turned on, then everyone found. */
@Composable
fun PeopleScreen(
    vm: PeopleViewModel,
    onBack: () -> Unit,
    onPeople: (List<Long>) -> Unit,
    onAsk: () -> Unit,
    onUnsure: () -> Unit,
    onRequestPermission: () -> Unit,
) {
    val enabled by vm.enabled.collectAsStateWithLifecycle()
    val data by vm.data.collectAsStateWithLifecycle()
    val pr by vm.progress.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(Permissions.mediaGranted(ctx)) }
    var tab by rememberSaveable { mutableStateOf(PeopleTab.MOST) }
    var picked by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var fresh by remember { mutableStateOf(false) }

    OnResume {
        allowed = Permissions.mediaGranted(ctx)
        vm.refresh()
    }
    // new photos since the last visit
    LaunchedEffect(data) {
        if (!fresh && data.loaded && enabled && allowed) {
            fresh = true
            vm.startIfFewNew()
        }
    }

    ScreenBackground {
        val p = LocalPalette.current
        if (!enabled || !allowed) {
            Intro(allowed, onBack) { if (allowed) vm.start() else onRequestPermission() }
            return@ScreenBackground
        }
        val shown = if (tab == PeopleTab.NAMED) data.people.filter { it.name != null } else data.people
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader("คนในรูป", if (data.loaded) "${data.people.size} คน · ตรวจแล้ว ${num(data.checked)} รูป" else "กำลังโหลด", onBack)
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
            ) {
                val wide: (String, @Composable () -> Unit) -> Unit = { key, c -> item(key = key, span = { GridItemSpan(maxLineSpan) }) { c() } }
                if (pr.running) {
                    wide("progress") { ProgressCard(pr, onStop = { vm.stop() }) }
                } else {
                    if (pr.phase == PeoplePhase.ERROR) wide("error") {
                        RowCard(onClick = { vm.start() }, highlight = true) {
                            Line("ค้นหาไม่สำเร็จ แตะเพื่อลองใหม่", pr.message ?: "", Modifier.weight(1f))
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                        }
                    } else if (data.waiting > 0) wide("new") {
                        RowCard(onClick = { vm.start() }) {
                            Line(
                                if (data.outdated * 2 > data.waiting) "จำหน้าได้แม่นขึ้นแล้ว · รออ่าน ${num(data.waiting)} รูป" else "ยังไม่ได้ตรวจ ${num(data.waiting)} รูป",
                                if (data.outdated * 2 > data.waiting) "แตะเพื่อเริ่ม ชื่อและคำตอบที่ให้ไว้ไม่หาย" else "แตะเพื่อหาคนในรูปเหล่านี้", Modifier.weight(1f))
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                        }
                    }
                }
                if (data.questions.isNotEmpty()) wide("ask") {
                    RowCard(onClick = onAsk, highlight = true) {
                        FaceStack(listOf(data.questions[0].a.cover, data.questions[0].b.cover), 40.dp)
                        Line("ช่วยยืนยัน ${data.questions.size} ข้อ", "คนเดียวกันหรือเปล่า? ตอบแล้วแม่นขึ้น", Modifier.weight(1f))
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                    }
                }
                if (data.people.isNotEmpty()) wide("tabs") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("มีรูปมากสุด", tab == PeopleTab.MOST) { tab = PeopleTab.MOST }
                        Chip("ตั้งชื่อแล้ว", tab == PeopleTab.NAMED) { tab = PeopleTab.NAMED }
                        Chip("อยู่ด้วยกัน", tab == PeopleTab.TOGETHER) { tab = PeopleTab.TOGETHER }
                    }
                }
                if (tab == PeopleTab.TOGETHER && data.people.isNotEmpty()) wide("hint") {
                    Text("เลือกตั้งแต่ 2 คน เพื่อดูรูปที่อยู่ด้วยกัน", color = p.muted, fontSize = 13.sp)
                }
                items(shown, key = { it.id }) { who ->
                    val on = tab == PeopleTab.TOGETHER && who.id in picked
                    PersonCell(who, on) {
                        if (tab != PeopleTab.TOGETHER) onPeople(listOf(who.id))
                        else picked = if (who.id in picked) picked - who.id else picked + who.id
                    }
                }
                if (shown.isEmpty() && data.loaded && !pr.running) wide("none") {
                    Text(
                        if (data.people.isEmpty() && vm.leftUnsorted) "กำลังแยกแต่ละคน"
                        else if (data.people.isEmpty()) "ยังไม่พบคนที่อยู่ในรูปอย่างน้อย 3 รูป" else "ยังไม่ได้ตั้งชื่อใคร แตะที่คน แล้วแตะ \"แก้ชื่อ\"",
                        color = p.muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    )
                }
                if (data.unsure.isNotEmpty() && tab == PeopleTab.MOST) wide("unsure") {
                    RowCard(onClick = onUnsure) {
                        Line("ยังไม่แน่ใจว่าเป็นใคร", "${num(data.unsure.size)} ใบหน้า · " + data.guesses.sumOf { it.faces.size }.let { if (it > 0) "${num(it)} หน้าน่าจะเป็นคนที่รู้จัก" else "เจอแค่ 1–2 รูป เล็ก เบลอ หรือหันข้าง" }, Modifier.weight(1f))
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                    }
                }
            }
            if (tab == PeopleTab.TOGETHER) {
                val real = remember(data, picked) { picked.filter { id -> data.people.any { it.id == id } } }
                val n = remember(data, real) { if (real.size < 2) 0 else data.whoIsIn.count { (_, w) -> w.containsAll(real) } }
                PrimaryButton(
                    if (real.size < 2) "เลือกอย่างน้อย 2 คน" else "ดูรูปที่อยู่ด้วยกัน $n รูป",
                    onClick = { onPeople(real) }, enabled = n > 0,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun PersonCell(who: Person, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            FaceAvatar(who.cover, 88.dp, selected = selected)
            if (selected) Tick(Modifier.align(Alignment.BottomEnd))
        }
        Spacer(Modifier.height(5.dp))
        Text(
            who.label, color = if (who.name != null) p.text else p.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (who.name != null) FontWeight.SemiBold else FontWeight.Normal,
        )
        Text("${num(who.photos.size)} รูป", color = p.muted, fontSize = 12.sp)
    }
}

@Composable
private fun Tick(modifier: Modifier) {
    val p = LocalPalette.current
    Box(modifier.size(24.dp).clip(CircleShape).background(p.accent), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Check, contentDescription = "เลือกแล้ว", tint = if (p.dark) Color(0xFF052E1C) else Color.White, modifier = Modifier.size(17.dp))
    }
}

@Composable
private fun Intro(allowed: Boolean, onBack: () -> Unit, onStart: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        BackHeader("คนในรูป", "แยกรูปตามใบหน้า", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy((-14).dp)) {
                for (c in listOf(Color(0xFF0EA5E9), Color(0xFFF59E0B), Color(0xFFA78BFA), Color(0xFFF472B6))) {
                    Box(
                        Modifier.size(76.dp).clip(CircleShape).background(c).border(BorderStroke(2.dp, Color.White), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Face, contentDescription = null, tint = Color.White, modifier = Modifier.size(44.dp)) }
                }
            }
            Text(
                "ดูว่าใครอยู่ในรูปไหนบ้าง", color = p.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 6.dp),
            )
            for ((t, s) in listOf(
                "ทำงานในเครื่องเท่านั้น" to "ไม่ส่งรูปหรือข้อมูลใบหน้าออกไปไหน",
                "ปิดและลบได้ทุกเมื่อ" to "ลบข้อมูลใบหน้าทั้งหมดได้ในตั้งค่า รูปของคุณไม่หาย",
                "ครั้งแรกใช้เวลานาน" to "ควรเสียบชาร์จไว้ ครั้งต่อไปตรวจเฉพาะรูปใหม่ ปิดหน้านี้ได้ ทำงานต่อเบื้องหลัง",
            )) GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 14.dp) { Line(t, s) }
        }
        PrimaryButton(
            if (allowed) "เปิดใช้และเริ่มค้นหา" else "อนุญาตให้เข้าถึงรูปภาพก่อน",
            onClick = onStart, modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
        )
    }
}

/** Photos of one person, or the photos several people share. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PersonScreen(vm: PeopleViewModel, ids: List<Long>, onBack: () -> Unit, onGuess: (Long) -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val who = ids.mapNotNull { id -> data.people.firstOrNull { it.id == id } }
    val one = if (ids.size == 1) who.firstOrNull() else null
    // filter: 0 = all, -1 = alone, else together with that person
    var filter by rememberSaveable { mutableStateOf(0L) }
    var picked by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var renaming by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }

    OnResume { vm.refresh() }
    // merged away or emptied by the user
    LaunchedEffect(data) { if (data.loaded && who.size < ids.size) onBack() }

    ScreenBackground {
        val p = LocalPalette.current
        if (who.isEmpty() || who.size < ids.size) return@ScreenBackground
        val all = remember(data, ids) { who[0].photos.filter { ph -> data.whoIsIn[ph]?.containsAll(ids) == true } }
        val alone = remember(all) { all.filter { it in data.alone } }
        val friends = remember(all) {
            val n = HashMap<Long, Int>()
            for (ph in all) for (o in data.whoIsIn[ph].orEmpty()) if (o !in ids) n.merge(o, 1, Int::plus)
            n.entries.sortedByDescending { it.value }.take(12).mapNotNull { e -> data.people.firstOrNull { it.id == e.key }?.let { it to e.value } }
        }
        val photos = remember(all, filter) {
            when (filter) {
                0L -> all
                -1L -> alone
                else -> all.filter { data.whoIsIn[it]?.contains(filter) == true }
            }
        }
        val months = remember(photos) {
            val f = SimpleDateFormat("LLLL yyyy", Locale("th", "TH"))
            photos.groupBy { f.format(Date(data.photos[it]?.dateTakenMs ?: 0L)) }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader(who.joinToString(" + ") { it.label }, "${num(all.size)} รูป" + years(all, data), onBack) {
                if (one != null) FaceAvatar(one.cover, 56.dp)
            }
            val guess = if (one != null) data.guesses.firstOrNull { it.person.id == one.id } else null
            if (guess != null) Box(Modifier.padding(bottom = 10.dp)) {
                RowCard(onClick = { onGuess(guess.person.id) }, highlight = true) {
                    FaceStack(guess.faces.take(2), 40.dp)
                    val told = data.told[guess.person.id] ?: 0
                    Line(
                        "น่าจะเป็น${guess.person.inText}อีก ${num(guess.faces.size)} หน้า",
                        if (told > 0) "เจอเพิ่มจาก ${num(told)} หน้าที่เพิ่งบอก" else "ยืนยันทีเดียวได้ทั้งหมด", Modifier.weight(1f),
                    )
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Chip("ทั้งหมด", filter == 0L) { filter = 0L }
                if (alone.isNotEmpty() && one != null) Chip("เดี่ยว ${num(alone.size)}", filter == -1L) { filter = -1L }
                for ((f, n) in friends) Chip("กับ ${f.label} ${num(n)}", filter == f.id) { filter = f.id }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                for ((month, list) in months) {
                    item(key = month, span = { GridItemSpan(maxLineSpan) }) {
                        Text(month, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                    }
                    items(list, key = { it }) { ph ->
                        val image = data.photos[ph]
                        val on = ph in picked
                        val shape = RoundedCornerShape(13.dp)
                        Box(
                            Modifier
                                .aspectRatio(1f)
                                .clip(shape)
                                .border(BorderStroke(if (on) 3.dp else 0.dp, if (on) p.accent else Color.Transparent), shape)
                                .combinedClickable(
                                    onLongClick = { picked = if (on) picked - ph else picked + ph },
                                    onClick = {
                                        if (picked.isNotEmpty()) picked = if (on) picked - ph else picked + ph
                                        else if (image != null) openExternally(ctx, image)
                                    },
                                ),
                        ) {
                            if (image != null) Thumb(image.uri, Modifier.fillMaxSize(), sizePx = 300)
                            if (on) Tick(Modifier.align(Alignment.TopEnd).padding(6.dp))
                        }
                    }
                }
            }
            Text(
                if (picked.isEmpty()) "กดค้างที่รูปเพื่อเลือก" else "เลือกแล้ว ${picked.size} รูป · แตะที่นี่เพื่อยกเลิก",
                color = p.muted, fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clickable(enabled = picked.isNotEmpty()) { picked = emptySet() }.padding(vertical = 6.dp),
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (one != null && picked.isEmpty()) {
                    OutlineButton("แก้ชื่อ", onClick = { renaming = true }, modifier = Modifier.weight(1f))
                    OutlineButton("รวมกับคนอื่น", onClick = { merging = true }, modifier = Modifier.weight(1.4f), enabled = data.people.size > 1)
                }
                if (one != null && picked.isNotEmpty()) {
                    OutlineButton("ไม่ใช่คนนี้", onClick = {
                        vm.notThisPerson(one.id, picked)
                        Toast.makeText(ctx, "เอาออก ${picked.size} รูปแล้ว", Toast.LENGTH_SHORT).show()
                        picked = emptySet()
                    }, modifier = Modifier.weight(1f))
                }
                if (picked.isNotEmpty() || one == null) {
                    PrimaryButton("แชร์", onClick = { vm.share(ctx, picked) }, modifier = Modifier.weight(1f), enabled = picked.isNotEmpty())
                }
            }
        }

        if (renaming && one != null) {
            NameDialog(one, data, onDismiss = { renaming = false }, onName = { vm.rename(one.id, it) },
                onMerge = { other -> vm.merge(one.id, other.id) }, onDifferent = { other -> vm.different(one.id, other.id) })
        }
        if (merging && one != null) {
            PickPersonDialog(
                "\"${one.label}\" คือคนเดียวกับใคร?", data.people.filter { it.id != one.id }, onDismiss = { merging = false },
            ) { other ->
                merging = false
                // the open screen stays valid when the other one joins this person
                vm.merge(other.id, one.id)
                Toast.makeText(ctx, "รวมกับ ${other.label} แล้ว", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private fun years(photos: List<Long>, data: PeopleData): String {
    val f = SimpleDateFormat("yyyy", Locale.US)
    val y = photos.mapNotNull { data.photos[it]?.dateTakenMs }.filter { it > 0 }
    if (y.isEmpty()) return ""
    val a = f.format(Date(y.min()))
    val b = f.format(Date(y.max()))
    return if (a == b) " · $a" else " · $a – $b"
}

@Composable
private fun NameDialog(who: Person, data: PeopleData, onDismiss: () -> Unit, onName: (String) -> Unit, onMerge: (Person) -> Unit, onDifferent: (Person) -> Unit) {
    var text by remember { mutableStateOf(who.name.orEmpty()) }
    var twin by remember { mutableStateOf<Person?>(null) }
    val other = twin
    if (other != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("มี \"${other.label}\" อยู่แล้ว") },
            text = { Text("เป็นคนเดียวกันไหม? ถ้าใช่ แอปจะรวมรูปไว้ด้วยกัน") },
            confirmButton = { TextButton(onClick = { onMerge(other); onDismiss() }) { Text("ใช่ รวมเลย") } },
            dismissButton = { TextButton(onClick = { onName(text); onDifferent(other); onDismiss() }) { Text("คนละคน") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ชื่อของคนนี้") },
        text = { OutlinedTextField(text, onValueChange = { text = it.take(40) }, singleLine = true, placeholder = { Text("เช่น แม่") }) },
        confirmButton = {
            TextButton(onClick = {
                val name = text.trim()
                val same = data.people.firstOrNull { it.id != who.id && name.isNotEmpty() && it.name.equals(name, ignoreCase = true) }
                if (same != null) twin = same else { onName(name); onDismiss() }
            }) { Text("บันทึก") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ยกเลิก") } },
    )
}

@Composable
private fun PickPersonDialog(title: String, people: List<Person>, onDismiss: () -> Unit, onPick: (Person) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 18.sp) },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3), modifier = Modifier.fillMaxWidth().heightIn(max = 330.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(people, key = { it.id }) { who ->
                    Column(
                        Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { onPick(who) }.padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        FaceAvatar(who.cover, 62.dp)
                        Text(who.label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("ยกเลิก") } },
    )
}

/** "คนเดียวกันไหม?" one pair after the other. */
@Composable
fun AskPeopleScreen(vm: PeopleViewModel, onBack: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    var total by rememberSaveable { mutableIntStateOf(0) }
    var answered by rememberSaveable { mutableIntStateOf(0) }
    val q = data.questions.firstOrNull()
    var ready by remember { mutableStateOf(false) }
    OnResume { vm.refresh() }
    // the answer buttons wait until both faces can be seen
    LaunchedEffect(q?.a?.cover?.id, q?.b?.cover?.id) {
        ready = false
        if (q != null) {
            // a photo that cannot be opened any more: nobody can judge this pair
            if (vm.crops.load(q.a.cover) == null || vm.crops.load(q.b.cover) == null) vm.skip(q.a.id, q.b.id) else ready = true
        }
    }
    LaunchedEffect(data.questions.size) { total = maxOf(total, answered + data.questions.size) }

    ScreenBackground {
        val p = LocalPalette.current
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader("ช่วยยืนยัน", if (!data.loaded) "" else if (q == null) "ครบแล้ว" else "ข้อ ${answered + 1} จาก ${maxOf(total, answered + 1)}", onBack)
            if (q == null && !data.loaded) {
                Text("กำลังโหลด", color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(24.dp))
                return@Column
            }
            if (q == null) {
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("ยืนยันครบแล้ว ขอบคุณครับ", color = p.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text("แอปกำลังใช้คำตอบจัดคนให้แม่นขึ้น", color = p.muted, fontSize = 14.sp)
                }
                PrimaryButton("กลับไปหน้าคนในรูป", onClick = onBack, modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp))
                return@Column
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(4.dp))
                Text("คนเดียวกันไหม?", color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    for (who in listOf(q.a, q.b)) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        FaceAvatar(who.cover, 138.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            who.name ?: if (who.number > 0) who.label else "ยังไม่มีชื่อ",
                            color = if (who.name != null) p.text else p.muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        )
                        Text("${num(who.photos.size)} รูป", color = p.muted, fontSize = 13.sp)
                    }
                }
                GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 14.dp) {
                    Text(
                        "เหมือนกัน ${q.percent}%", color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "อาจเป็นคนเดียวกันคนละช่วงวัย หรือเป็นพี่น้องกัน", color = p.muted, fontSize = 13.sp,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                }
                val next = { answered++ }
                PrimaryButton("ใช่ คนเดียวกัน", onClick = { next(); vm.merge(q.b.id, q.a.id) }, modifier = Modifier.fillMaxWidth(), enabled = ready)
                OutlineButton("ไม่ใช่ คนละคน", onClick = { next(); vm.different(q.a.id, q.b.id) }, modifier = Modifier.fillMaxWidth(), enabled = ready)
                Text(
                    "ไม่แน่ใจ ข้ามไป", color = p.muted, fontSize = 15.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { next(); vm.skip(q.a.id, q.b.id) }.padding(12.dp),
                )
                NoteBox("แอปจำคำตอบไว้ สแกนครั้งหน้าไม่รวมหรือแยกผิดซ้ำ", Modifier.fillMaxWidth())
            }
        }
    }
}

/** A face that can be ticked. [off] = the user said it is not this person. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PickFace(face: FaceRow, size: Dp, on: Boolean, onOpen: () -> Unit, off: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.semantics { selected = on }.clip(RoundedCornerShape(size / 2))
            .combinedClickable(role = Role.Checkbox, onLongClickLabel = "ดูรูปเต็ม", onLongClick = onOpen, onClick = onClick),
    ) {
        FaceAvatar(face, size, Modifier.alpha(if (off) 0.35f else 1f), selected = on)
        if (on) Tick(Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun TextLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
}

/** Faces that belong to nobody shown, in piles: first those one tap can settle. */
@Composable
fun UnsurePeopleScreen(vm: PeopleViewModel, onBack: () -> Unit, onGuess: (Long) -> Unit, onPick: (String) -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val sorting by vm.sorting.collectAsStateWithLifecycle()
    var all by rememberSaveable { mutableStateOf(false) }
    OnResume { vm.refresh() }
    ScreenBackground {
        val p = LocalPalette.current
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader("ยังไม่แน่ใจว่าเป็นใคร", "${num(data.unsure.size)} ใบหน้า · " + if (sorting) "กำลังจัดกองใหม่" else "แยกกองให้แล้ว", onBack)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                val guesses = data.guesses
                if (guesses.isNotEmpty()) GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 14.dp) {
                    Line("น่าจะเป็นคนที่รู้จัก", "ยืนยันทีเดียวได้ทั้งคน")
                    for (g in if (all) guesses else guesses.take(FEW)) Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FaceAvatar(g.person.cover, 46.dp)
                        Line(g.person.label, "อีก ${num(g.faces.size)} หน้า", Modifier.weight(1f))
                        OutlineButton("ตรวจ", onClick = { onGuess(g.person.id) })
                    }
                    if (!all && guesses.size > FEW) TextLink("ดูอีก ${guesses.size - FEW} คน", { all = true }, Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp))
                }
                if (data.piles.isNotEmpty()) RowCard(onClick = { onPick("piles") }) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Line("จับกลุ่มได้ ยังไม่มีชื่อ", "${num(data.piles.size)} กลุ่ม · ${num(data.piles.sumOf { it.size })} หน้า")
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { for (l in data.piles.take(4)) FaceAvatar(l[0], 52.dp) }
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                }
                if (data.once.isNotEmpty()) RowCard(onClick = { onPick("once") }) {
                    Line("เจอครั้งเดียว", "${num(data.once.size)} หน้า · มักเป็นคนแปลกหน้า", Modifier.weight(1f))
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                }
                if (data.weak.isNotEmpty()) RowCard(onClick = { onPick("weak") }) {
                    Line("เล็กหรือเบลอมาก", "${num(data.weak.size)} หน้า · ไม่ต้องทำอะไรก็ได้", Modifier.weight(1f))
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
                }
                if (data.unsure.isEmpty()) Text(if (data.loaded) "ไม่มีแล้ว" else "กำลังโหลด", color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(24.dp))
            }
        }
    }
}

private const val FEW = 3

/** Below this a face is not even a little like anybody known. */
private const val HINT = 0.24f

/** "น่าจะเป็นแม่อีก 14 หน้า": everything is ticked, the user takes out what is wrong. */
@Composable
fun GuessPeopleScreen(vm: PeopleViewModel, person: Long, onBack: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    // what is on the screen stays, also when the faces are sorted again meanwhile
    var ids by rememberSaveable { mutableStateOf<List<Long>?>(null) }
    var off by rememberSaveable { mutableStateOf(listOf<Long>()) }
    val now = data.guesses.firstOrNull { it.person.id == person }
    OnResume { vm.refresh() }
    LaunchedEffect(data.loaded, now == null) {
        if (ids == null && data.loaded) if (now == null) onBack() else ids = now.faces.map { it.id }
    }
    val faces = remember(data, ids) {
        val open = data.unsure.associateBy { it.id }
        ids.orEmpty().mapNotNull { open[it] }
    }
    val who = data.people.firstOrNull { it.id == person }
    var sent by remember { mutableStateOf(false) }
    // the person was joined to another one, or somebody else got all these faces
    val ready = ids != null // of this composition, like [faces]
    LaunchedEffect(data, ready) { if (ready && data.loaded && (who == null || faces.isEmpty())) onBack() }
    ScreenBackground {
        val p = LocalPalette.current
        if (who == null || ids == null) return@ScreenBackground
        val yes = faces.filter { it.id !in off }
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader("น่าจะเป็น${who.inText}อีก ${num(faces.size)} หน้า", "แตะหน้าที่ไม่ใช่ออก แล้วกดยืนยัน", onBack)
            LazyVerticalGrid(
                columns = GridCells.Fixed(4), modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(faces, key = { it.id }) { f ->
                    val on = f.id !in off
                    Box(contentAlignment = Alignment.Center) {
                        PickFace(f, 78.dp, on, { data.photos[f.photo]?.let { openExternally(ctx, it) } }, off = !on) { off = if (on) off + f.id else off - f.id }
                    }
                }
                item(key = "note", span = { GridItemSpan(maxLineSpan) }) {
                    NoteBox("หน้าที่แตะออก แอปจะจำว่าไม่ใช่${who.inText.trimEnd()} หน้าที่ยืนยัน แอปจะใช้เป็นตัวอย่างหา${who.inText}รอบต่อไป กดค้างที่หน้าเพื่อดูรูปเต็ม", Modifier.fillMaxWidth())
                }
            }
            PrimaryButton(
                if (yes.isEmpty()) "ไม่ใช่${who.inText}สักหน้า" else if (yes.size == faces.size) "ใช่ทั้ง ${num(yes.size)} หน้า" else "ใช่ ${num(yes.size)} หน้านี้",
                onClick = {
                    sent = true
                    vm.confirm(person, yes, faces.filter { it.id in off })
                    if (yes.isNotEmpty()) Toast.makeText(ctx, "เพิ่มให้${who.inText.trimEnd()} ${yes.size} หน้าแล้ว แอปจะใช้หาเพิ่มให้", Toast.LENGTH_SHORT).show()
                    onBack()
                },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp), enabled = faces.isNotEmpty() && !sent,
            )
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                Text(
                    "ไว้ทีหลัง", color = p.muted, fontSize = 15.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onBack).padding(12.dp),
                )
            }
        }
    }
}

/** Choose any number of faces, or a whole pile at once, then say who it is. [which] = piles, once or weak. */
@Composable
fun PickFacesScreen(vm: PeopleViewModel, which: String, onBack: () -> Unit, onWho: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var picked by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var open by rememberSaveable { mutableStateOf(listOf<Long>()) } // long piles shown whole, by their first face
    OnResume { vm.refresh() }
    val piles = if (which == "piles") data.piles else emptyList()
    val others = when (which) {
        "piles" -> data.once + data.weak
        "once" -> data.once
        else -> data.weak
    }
    val set = remember(picked) { picked.toHashSet() }
    val chosen = remember(data, picked) { data.unsure.filter { it.id in set } }
    fun toggle(f: FaceRow) { picked = if (f.id in set) picked - f.id else picked + f.id }
    val show: (FaceRow) -> Unit = { f -> data.photos[f.photo]?.let { openExternally(ctx, it) } }

    ScreenBackground {
        val p = LocalPalette.current
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader(
                when (which) { "piles" -> "จับกลุ่มได้ ยังไม่มีชื่อ"; "once" -> "เจอครั้งเดียว"; else -> "เล็กหรือเบลอมาก" },
                (if (which == "piles") "${num(piles.size)} กลุ่ม" else "${num(others.size)} หน้า") + " · แตะเลือกได้หลายหน้า · กดค้างดูรูปเต็ม", onBack,
            )
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(11.dp), contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
                items(piles, key = { "g${it[0].id}" }) { l ->
                    GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 12.dp) {
                        val whole = l.all { it.id in set }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Line("น่าจะเป็นคนเดียวกัน", "${num(l.size)} หน้า", Modifier.weight(1f))
                            TextLink(if (whole) "ยกเลิกกลุ่ม" else "เลือกทั้งกลุ่ม", {
                                val here = l.mapTo(HashSet()) { it.id }
                                picked = picked.filter { it !in here } + if (whole) emptyList() else l.map { it.id }
                            })
                        }
                        val long = l.size > ROWS * 4 && l[0].id !in open
                        for (row in (if (long) l.take(ROWS * 4) else l).chunked(4)) FaceLine(row, set, show, ::toggle)
                        if (long) TextLink("ดูอีก ${num(l.size - ROWS * 4)} หน้า", { open = open + l[0].id }, Modifier.align(Alignment.CenterHorizontally))
                    }
                }
                if (piles.isNotEmpty() && others.isNotEmpty()) item(key = "others") {
                    Text("ใบหน้าอื่นๆ", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                }
                items(others.chunked(4), key = { "o${it[0].id}" }) { row -> FaceLine(row, set, show, ::toggle) }
                if (piles.isEmpty() && others.isEmpty()) item(key = "none") {
                    Text(if (data.loaded) "ไม่มีแล้ว" else "กำลังโหลด", color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(24.dp))
                }
            }
            if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton("ยกเลิก", onClick = { picked = emptyList() }, modifier = Modifier.weight(1f))
                PrimaryButton("${num(chosen.size)} หน้านี้คือใคร?", onClick = {
                    vm.chosen = chosen
                    onWho()
                }, modifier = Modifier.weight(1.5f))
            }
        }
    }
}

private const val ROWS = 3

@Composable
private fun FaceLine(row: List<FaceRow>, picked: Set<Long>, onOpen: (FaceRow) -> Unit, onClick: (FaceRow) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        for (f in row) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            PickFace(f, 70.dp, f.id in picked, { onOpen(f) }) { onClick(f) }
        }
        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** "5 หน้านี้คือใคร?" for the faces chosen on the screen before. */
@Composable
fun WhoIsScreen(vm: PeopleViewModel, onBack: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val faces = remember { vm.chosen }
    var sent by remember { mutableStateOf(false) } // a second tap while the screen closes counts for nothing
    var name by rememberSaveable { mutableStateOf("") }
    // the app was closed in between: there is nothing to ask about any more
    LaunchedEffect(Unit) { if (faces.isEmpty()) onBack() }
    ScreenBackground {
        val p = LocalPalette.current
        if (faces.isEmpty()) return@ScreenBackground
        fun done(who: Person?, called: String = "") {
            if (sent) return
            sent = true
            vm.assign(faces, who?.id, called)
            Toast.makeText(ctx, "เพิ่มให้${who?.inText?.trimEnd() ?: called.trim()} ${faces.size} หน้าแล้ว แอปจะใช้หาเพิ่มให้", Toast.LENGTH_SHORT).show()
            onBack()
        }
        val best = remember(data.people) {
            val votes = HashMap<Long, Float>()
            if (faces.any { it.likely >= HINT }) for (f in faces) if (f.guess > 0) votes.merge(f.guess, f.likely, Float::plus)
            votes.entries.sortedByDescending { it.value }.firstNotNullOfOrNull { e -> data.people.firstOrNull { it.id == e.key && e.value > 0f } }
        }
        val rest = remember(data.people, best) { data.people.filter { it.id != best?.id }.sortedBy { it.name == null } }
        Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 18.dp)) {
            BackHeader("${num(faces.size)} หน้านี้คือใคร?", "เลือกคน หรือพิมพ์ชื่อใหม่", onBack)
            LazyVerticalGrid(
                columns = GridCells.Fixed(3), modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
            ) {
                val wide: (String, @Composable () -> Unit) -> Unit = { key, c -> item(key = key, span = { GridItemSpan(maxLineSpan) }) { c() } }
                wide("faces") {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        FaceStack(faces.take(6), 62.dp)
                        if (faces.size == 1) TextButton(onClick = { data.photos[faces[0].photo]?.let { openExternally(ctx, it) } }) { Text("ดูรูปเต็ม") }
                    }
                }
                if (best != null) {
                    wide("t1") { Heading("อาจจะเป็น") }
                    wide("best") {
                        val shape = RoundedCornerShape(18.dp)
                        Row(
                            Modifier.fillMaxWidth().clip(shape).background(p.card).border(BorderStroke(2.dp, p.accent), shape).padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FaceAvatar(best.cover, 56.dp)
                            Line(best.label, "${num(best.photos.size)} รูป · คล้ายที่สุด", Modifier.weight(1f))
                            PrimaryButton("ใช่", onClick = { done(best) })
                        }
                    }
                }
                if (rest.isNotEmpty()) wide("t2") { Heading(if (best != null) "คนอื่น" else "คนที่รู้จัก") }
                items(rest, key = { it.id }) { who -> PersonCell(who, false) { done(who) } }
            }
            Heading("คนใหม่")
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    name, onValueChange = { name = it.take(40) }, singleLine = true, placeholder = { Text("พิมพ์ชื่อ...") },
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.weight(1f),
                )
                OutlineButton("บันทึก", enabled = name.isNotBlank(), onClick = {
                    done(data.people.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }, name)
                })
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, color = LocalPalette.current.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
}
