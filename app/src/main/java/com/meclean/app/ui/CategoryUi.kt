package com.meclean.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.meclean.app.model.Category
import com.meclean.app.ui.theme.LocalPalette

fun Category.icon(): ImageVector = when (this) {
    Category.IMAGE -> Icons.Rounded.Image
    Category.VIDEO -> Icons.Rounded.Videocam
    Category.FILE -> Icons.Rounded.Description
    Category.FOLDER -> Icons.Rounded.Folder
}

fun Category.label(): String = when (this) {
    Category.IMAGE -> "รูปภาพ"
    Category.VIDEO -> "วิดีโอ"
    Category.FILE -> "ไฟล์"
    Category.FOLDER -> "โฟลเดอร์ว่าง"
}

/** "mm:ss" (or "h:mm:ss" for long videos). */
fun formatDuration(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%02d:%02d", m, s)
}

private fun extColor(ext: String): Color = when (ext) {
    "pdf" -> Color(0xFFDC2626)
    "doc", "docx" -> Color(0xFF2563EB)
    "xls", "xlsx" -> Color(0xFF16A34A)
    "ppt", "pptx" -> Color(0xFFEA580C)
    else -> Color(0xFF6B7280)
}

/** Coloured square with the file extension (PDF red, DOC blue, XLS green, PPT orange, others grey). */
@Composable
fun ExtTile(fileName: String, modifier: Modifier = Modifier, corner: androidx.compose.ui.unit.Dp = 10.dp, fontSize: Int = 11) {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    Box(
        modifier = modifier.clip(RoundedCornerShape(corner)).background(extColor(ext)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (ext.isEmpty()) "FILE" else ext.uppercase().take(4),
            color = Color.White, fontSize = fontSize.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        )
    }
}

/** Round dark play button drawn over a video thumbnail. */
@Composable
fun BoxScopePlay(modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 32.dp) {
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(Color(0x99000000)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.65f))
    }
}

/** Yellow warning note used by the file / folder / done screens. */
@Composable
fun NoteBox(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Text(
        text,
        color = if (p.dark) Color(0xFFFCD34D) else Color(0xFF854D0E),
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (p.dark) Color(0x26FACC15) else Color(0x33FACC15))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

/** Runs [block] every time the screen comes back to the foreground (ON_RESUME). */
@Composable
fun OnResume(block: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current by rememberUpdatedState(block)
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) current() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}
