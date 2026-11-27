package com.meclean.app.ui.screens

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.meclean.app.clean.AppEntry
import com.meclean.app.clean.AppScanner
import com.meclean.app.data.formatBytes
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.NoteBox
import com.meclean.app.ui.OnResume
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.agoText
import com.meclean.app.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class AppSort(val label: String) { SIZE("ใหญ่สุด"), IDLE("ไม่ได้ใช้นาน"), CACHE("แคชเยอะ") }

private const val IDLE_DAYS_MS = 30L * 86_400_000L

@Composable
fun AppsScreen(vm: MainViewModel, onTab: (String) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val p = LocalPalette.current
    val st by vm.apps.collectAsStateWithLifecycle()
    var sort by rememberSaveable { mutableStateOf(AppSort.SIZE) }
    // after "ถอนการติดตั้ง" / "ล้างแคช" the sizes change: reload when the user comes back
    var reload by remember { mutableStateOf(false) }
    OnResume {
        vm.refreshApps(force = reload)
        reload = false
    }
    val list = st.apps
    val now = System.currentTimeMillis()
    val shown = when (sort) {
        AppSort.SIZE -> list?.sortedByDescending { it.totalBytes }
        AppSort.IDLE -> list?.filter { now - it.lastUsedMs > IDLE_DAYS_MS }?.sortedBy { it.lastUsedMs }
        AppSort.CACHE -> list?.filter { it.cacheBytes > 0L }?.sortedByDescending { it.cacheBytes }
    }

    TabScaffold(currentRoute = "home", onTab = onTab) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader(
                "แอปในเครื่อง",
                when {
                    !st.hasAccess -> "ต้องเปิดสิทธิ์ก่อน"
                    list == null -> "กำลังอ่านขนาดแอป..."
                    else -> "${list.size} แอป · รวม ${formatBytes(list.sumOf { it.totalBytes })}"
                },
                onBack,
            )
            if (!st.hasAccess) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text("ต้องเปิดสิทธิ์ \"การเข้าถึงข้อมูลการใช้งาน\"", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "ใช้อ่านขนาดแอป ขนาดแคช และวันที่ใช้ล่าสุด เพื่อบอกว่าแอปไหนกินพื้นที่และไม่ได้ใช้นาน แอปไม่ส่งข้อมูลออกนอกเครื่อง",
                            color = p.muted, fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("ในหน้าตั้งค่า เลือก MeClean แล้วเปิดสวิตช์", color = p.muted, fontSize = 13.sp)
                    }
                    PrimaryButton(
                        "เปิดสิทธิ์",
                        onClick = { AppScanner.openUsageSettings(ctx) },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    )
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (s in AppSort.values()) {
                    val on = s == sort
                    val shape = RoundedCornerShape(18.dp)
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(shape)
                            .background(if (on) p.accent else p.card)
                            .border(BorderStroke(1.dp, if (on) p.accent else p.cardBorder), shape)
                            .clickable(role = Role.Tab) { sort = s }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            s.label,
                            color = if (on) (if (p.dark) Color(0xFF052E1C) else Color.White) else p.text,
                            fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            if (st.error != null) NoteBox("อ่านรายการแอปไม่สำเร็จ: ${st.error}", Modifier.fillMaxWidth().padding(bottom = 8.dp))
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                if (shown == null) {
                    item(key = "loading") { Text("กำลังอ่านขนาดแอป...", color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp)) }
                } else {
                    if (shown.isEmpty()) {
                        item(key = "none") {
                            Text(
                                if (sort == AppSort.IDLE) "ทุกแอปถูกใช้ภายใน 30 วันที่ผ่านมา" else "ไม่มีแอปในหมวดนี้",
                                color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                    items(shown, key = { it.packageName }) { a ->
                        AppRow(
                            a,
                            onCache = {
                                reload = true
                                try {
                                    ctx.startActivity(AppScanner.detailsIntent(a.packageName))
                                } catch (e: Exception) {
                                    reload = false
                                }
                            },
                            onUninstall = {
                                reload = true
                                try {
                                    ctx.startActivity(AppScanner.uninstallIntent(a.packageName))
                                } catch (e: Exception) {
                                    try {
                                        ctx.startActivity(AppScanner.detailsIntent(a.packageName))
                                    } catch (x: Exception) {
                                        reload = false
                                    }
                                }
                            },
                        )
                    }
                }
                item(key = "note") {
                    Text(
                        "ปุ่มจะเปิดหน้าของ Android แล้วกดยืนยันเอง เพราะ Android ไม่ให้แอปล้างแคชหรือถอนแอปอื่นเอง · \"ล้างแคช\" อยู่ในหัวข้อ \"พื้นที่เก็บข้อมูล\"",
                        color = p.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppRow(a: AppEntry, onCache: () -> Unit, onUninstall: () -> Unit) {
    val ctx = LocalContext.current
    val p = LocalPalette.current
    val icon by produceState<Drawable?>(null, a.packageName) {
        value = withContext(Dispatchers.IO) {
            try {
                ctx.packageManager.getApplicationIcon(a.packageName)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            } catch (e: Exception) {
                null
            }
        }
    }
    val idle = System.currentTimeMillis() - a.lastUsedMs > IDLE_DAYS_MS
    GlassCard(Modifier.fillMaxWidth(), padding = 12.dp, corner = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(p.track)) {
                val d = icon
                if (d != null) {
                    AsyncImage(model = d, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }
            Column(Modifier.weight(1f)) {
                Text(a.label, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (a.lastUsedMs > 0L) "ใช้ล่าสุด ${agoText(a.lastUsedMs)}" else "ไม่ได้ใช้นานกว่า 1 ปี หรือไม่มีข้อมูล",
                    color = if (idle) (if (p.dark) Color(0xFFFCD34D) else Color(0xFF854D0E)) else p.muted,
                    fontSize = 11.sp, maxLines = 1,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(if (a.appBytes >= 0) formatBytes(a.totalBytes) else "—", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(if (a.cacheBytes >= 0) "แคช ${formatBytes(a.cacheBytes)}" else "แคช —", color = p.muted, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("ล้างแคช", p.accent, Modifier.weight(1f), onCache)
            SmallButton("ถอนการติดตั้ง", if (p.dark) Color(0xFFF9A8D4) else Color(0xFFBE185D), Modifier.weight(1f), onUninstall)
        }
    }
}

@Composable
private fun SmallButton(text: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .border(BorderStroke(1.dp, color), shape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
