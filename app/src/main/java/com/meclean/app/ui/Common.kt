package com.meclean.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.meclean.app.model.Category
import com.meclean.app.model.MediaImage
import java.io.File
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.meclean.app.R
import com.meclean.app.ui.theme.LocalPalette
import com.meclean.app.ui.theme.MeCleanTheme

object Permissions {
    /** Permissions to request from the system dialog (photos, videos, notifications). */
    fun required(): Array<String> {
        val list = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.READ_MEDIA_IMAGES)
            list.add(Manifest.permission.READ_MEDIA_VIDEO)
            if (Build.VERSION.SDK_INT >= 34) list.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= 29) list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return list.toTypedArray()
    }

    private fun ok(context: Context, p: String) =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    /** True when the app can read (and on API<=29, delete) the user's photos. */
    fun mediaGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ok(context, Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            ok(context, Manifest.permission.READ_EXTERNAL_STORAGE) &&
                (Build.VERSION.SDK_INT > 29 || ok(context, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    /** Android 14+: the user allowed only some photos. Duplicates cannot be found that way. */
    fun onlySelectedPhotos(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 && !ok(context, Manifest.permission.READ_MEDIA_IMAGES) &&
            ok(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    /** MeClean's page in the system settings (used once Android no longer shows the dialog). */
    fun openAppSettings(context: Context) {
        try {
            context.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + context.packageName),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            // no such page on this device
        }
    }

    /** Videos need their own permission on Android 13+; older versions share the storage one. */
    fun videoGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33) ok(context, Manifest.permission.READ_MEDIA_VIDEO) else mediaGranted(context)

    /** Documents and empty folders: "All files access" on Android 11+, storage permissions before. */
    fun filesGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            android.os.Environment.isExternalStorageManager()
        } else {
            ok(context, Manifest.permission.READ_EXTERNAL_STORAGE) &&
                (Build.VERSION.SDK_INT > 29 || ok(context, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }

    /**
     * Opens the page where the user grants storage access for documents / folders.
     * Android 11+: the "All files access" switch for MeClean (falls back to the general list).
     * Returns false below Android 11: the caller uses the normal permission dialog with [required].
     */
    fun openFilesSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val pkg = android.net.Uri.parse("package:" + context.packageName)
        val intents = listOf(
            android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg),
            android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg),
        )
        for (i in intents) {
            try {
                if (context !is android.app.Activity) i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return true
            } catch (e: Exception) {
                // try the next one
            }
        }
        return false
    }
}

/** Full-screen background picture from the sketches + system-bar padding. */
@Composable
fun ScreenBackground(content: @Composable BoxScope.() -> Unit) {
    val dark = isSystemInDarkTheme()
    MeCleanTheme(dark = dark) {
        Box(Modifier.fillMaxSize()) {
            Image(
                painter = painterResource(if (dark) R.drawable.bg_dark else R.drawable.bg_light),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(Modifier.fillMaxSize().systemBarsPadding(), content = content)
        }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    corner: Dp = 20.dp,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(corner)
    Column(
        modifier = modifier
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .padding(padding),
        content = content,
    )
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(p.ctaBrush)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(18.dp)
    val color = if (danger) p.danger else p.accent
    Box(
        modifier = modifier
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, color), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun Thumb(model: Any, modifier: Modifier = Modifier, sizePx: Int = 360) {
    val ctx = LocalContext.current
    val p = LocalPalette.current
    AsyncImage(
        model = ImageRequest.Builder(ctx).data(model).size(sizePx).crossfade(true).build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.background(p.track),
    )
}

fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.clickable(role = Role.Button, onClick = onClick)

@Composable
fun Badge(text: String, background: Color, foreground: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = foreground,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

class TabDef(val route: String, val label: String, val icon: ImageVector)

val Tabs = listOf(
    TabDef("home", "หน้าหลัก", Icons.Outlined.Home),
    TabDef("groups", "ผลสแกน", Icons.Outlined.GridView),
    TabDef("trash", "ถังขยะ", Icons.Outlined.Delete),
    TabDef("settings", "ตั้งค่า", Icons.Outlined.Settings),
)

/** Screen with the bottom tab bar (home / groups / trash / settings). */
@Composable
fun TabScaffold(
    currentRoute: String,
    onTab: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    ScreenBackground {
        val p = LocalPalette.current
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            val shape = RoundedCornerShape(24.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .clip(shape)
                    .background(p.card)
                    .border(BorderStroke(1.dp, p.cardBorder), shape)
                    .height(68.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (t in Tabs) {
                    val selected = t.route == currentRoute
                    val color = if (selected) p.accent else p.muted
                    Column(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Tab) { onTab(t.route) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(t.icon, contentDescription = null, tint = color)
                        Text(
                            t.label,
                            color = color,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

/** Opens a photo / video / document in another app (system viewer, player, PDF reader ...). */
fun openExternally(context: Context, item: MediaImage) {
    try {
        val uri: Uri
        val type: String
        if (item.category == Category.FILE) {
            uri = FileProvider.getUriForFile(context, context.packageName + ".files", File(item.path ?: item.uri))
            type = item.mime.ifBlank { "*/*" }
        } else {
            uri = Uri.parse(item.uri)
            type = item.mime.ifBlank { if (item.category == Category.VIDEO) "video/*" else "image/*" }
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "ไม่มีแอปที่เปิดไฟล์นี้ได้", Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(context, "ไม่มีแอปที่เปิดไฟล์นี้ได้", Toast.LENGTH_SHORT).show()
    }
}
