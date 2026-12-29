package dev.mailflow.m3

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

@Composable
internal fun M3ContactAvatar(
    api: MailApi,
    email: String,
    hasPhoto: Boolean,
    name: String,
    prefs: JSONObject,
    etag: String = "",
    size: Dp = 40.dp
) {
    val paths = avatarPaths(email, hasPhoto, prefs)
    val image by produceState<Bitmap?>(null, api, email, paths, etag) {
        if (api.demo || paths.isEmpty()) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            for (path in paths) {
                try {
                    val output = object : ByteArrayOutputStream() {
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            require(size() + len <= 2 * 1024 * 1024)
                            super.write(b, off, len)
                        }
                    }
                    api.download(path, output)
                    val bytes = output.toByteArray()
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    val side = maxOf(options.outWidth, options.outHeight)
                    require(side in 1..32768)
                    options.inJustDecodeBounds = false
                    options.inSampleSize = (side / 160).coerceAtLeast(1)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { return@withContext it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            null
        }
    }
    val tint = Color(m3ContactAvatarColor(m3ContactAvatarSeed(name, email)))
    val bitmap = image
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Surface(
            Modifier.size(size).clearAndSetSemantics {},
            shape = CircleShape,
            color = tint.copy(alpha = .16f),
            contentColor = tint,
            border = BorderStroke(1.dp, tint.copy(alpha = .35f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    initial(name.ifBlank { email }),
                    style = if (size > 48.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    maxLines = 1
                )
            }
        }
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(), null,
                Modifier.size(size).clip(CircleShape),
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
internal fun M3DirectoryEmptyContactDetail(onAdd: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Outlined.PersonAdd, null, Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(12.dp))
        Text(
            tr("세부정보를 보려면 연락처를 선택하세요."),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        FilledTonalButton(onClick = onAdd) {
            Icon(Icons.Outlined.PersonAdd, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("연락처 추가"))
        }
    }
}

@Composable
internal fun M3AccountCategorization(
    globalEnabled: Boolean,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    DirectorySection(tr("이메일 분류"))
    DirectorySwitch(
        tr("받은 편지함 분류 활성화"),
        globalEnabled || checked,
        enabled && !globalEnabled
    ) { onChange(it) }
    Text(
        if (globalEnabled) tr("전체에서 활성화됨")
        else tr("수신 이메일을 카테고리 탭으로 분류하세요. 기본적으로 비활성화되어 있습니다."),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
