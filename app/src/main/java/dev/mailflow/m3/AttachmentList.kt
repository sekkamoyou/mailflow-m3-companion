package dev.mailflow.m3

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val ATTACHMENT_COLLAPSE_ABOVE = 6
internal const val ATTACHMENT_SHOWN_COLLAPSED = 4

internal fun attachmentIsRisky(file: AttachmentFile): Boolean =
    file.risk.level == AttachmentRiskLevel.BLOCK || file.risk.level == AttachmentRiskLevel.WARN

// A long list starts collapsed: more than six files show the first four plus every risky one
// wherever it sits in the list, so a dangerous file is never hidden behind the toggle.
internal fun attachmentCollapsed(files: List<AttachmentFile>): List<AttachmentFile> =
    files.filterIndexed { index, file -> index < ATTACHMENT_SHOWN_COLLAPSED || attachmentIsRisky(file) }

internal fun attachmentVisible(files: List<AttachmentFile>, expanded: Boolean): List<AttachmentFile> =
    if (files.size > ATTACHMENT_COLLAPSE_ABOVE && !expanded) attachmentCollapsed(files) else files

private val archiveExtensions = setOf("zip", "rar", "7z", "gz", "tgz", "tar", "bz2", "xz", "z", "cab", "arj", "ace", "lz", "lzh")

private fun attachmentIcon(file: AttachmentFile): ImageVector {
    val type = file.mimeType.lowercase()
    val ext = classifyAttachmentRisk(file.name, file.mimeType).ext
    return when {
        type.startsWith("image/") || file.kind == AttachmentKind.IMAGE -> Icons.Outlined.Image
        type.startsWith("application/pdf") || ext == "pdf" -> Icons.Outlined.PictureAsPdf
        type.contains("word") || type.contains("document") -> Icons.Outlined.Description
        type.contains("sheet") || type.contains("excel") || type.contains("csv") -> Icons.Outlined.TableChart
        type.contains("zip") || type.contains("compressed") || type.contains("archive") || ext in archiveExtensions -> Icons.Outlined.FolderZip
        type.startsWith("video/") -> Icons.Outlined.Videocam
        type.startsWith("audio/") -> Icons.Outlined.MusicNote
        file.kind == AttachmentKind.TEXT -> Icons.Outlined.Description
        else -> Icons.Outlined.AttachFile
    }
}

internal fun attachmentFiles(id: String, body: JSONObject): List<AttachmentFile> =
    body.optJSONArray("attachments")?.objects().orEmpty().mapNotNull { entry ->
        val part = entry.str("part")
        if (part.isBlank() || part == "." || part == "..") return@mapNotNull null
        AttachmentFile(readerFilename(entry.str("filename")), "/mail/messages/${encode(id)}/attachments/${encode(part)}",
            entry.str("type"), entry.optLong("size").coerceAtLeast(0))
    }

@Composable
internal fun attachmentSaveAction(
    api: MailApi, files: List<AttachmentFile>
): Pair<Boolean, (String, String) -> Unit> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val path = pending
        pending = null
        if (uri != null && path != null) scope.launch {
            saving = true
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri) ?: throw IOException()
                    stream.use { output ->
                        if (api.demo && path.endsWith("/attachments.zip")) {
                            ZipOutputStream(output).use { zip ->
                                files.forEachIndexed { i, file ->
                                    zip.putNextEntry(ZipEntry("${i + 1}-${file.name}"))
                                    api.download(file.path, zip)
                                    zip.closeEntry()
                                }
                            }
                        } else api.download(path, output)
                    }
                }
                Toast.makeText(context, tr("파일을 저장했습니다."), Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(context, tr("파일을 저장하지 못했습니다."), Toast.LENGTH_LONG).show()
            } finally { saving = false }
        }
    }
    fun save(path: String, name: String) {
        if (saving || pending != null) return
        pending = path
        try { create.launch(readerFilename(name)) }
        catch (_: ActivityNotFoundException) {
            pending = null
            Toast.makeText(context, tr("파일 선택기를 찾을 수 없습니다."), Toast.LENGTH_LONG).show()
        }
    }
    return (saving || pending != null) to ::save
}

@Composable
internal fun AttachmentList(
    api: MailApi, id: String, files: List<AttachmentFile>, canSave: Boolean, save: (String, String) -> Unit
) {
    val context = LocalContext.current
    var confirm by remember(files) { mutableStateOf<AttachmentFile?>(null) }
    var preview by remember(files) { mutableStateOf<AttachmentFile?>(null) }
    var expanded by remember(files) { mutableStateOf(false) }
    var zipRisk by remember(files) { mutableStateOf<List<AttachmentFile>?>(null) }
    val collapsible = files.size > ATTACHMENT_COLLAPSE_ABOVE
    val shown = attachmentVisible(files, expanded)

    fun zipPath() = "/mail/messages/${encode(id)}/attachments.zip"
    fun saveZip() {
        if (id.isBlank() || files.size < 2) return
        save(zipPath(), "attachments.zip")
    }

    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("첨부 파일 {1}개", files.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (id.isNotBlank() && files.size > 1) TextButton({
                val risky = files.filter(::attachmentIsRisky)
                if (risky.isNotEmpty()) zipRisk = risky else saveZip()
            }, enabled = canSave) { Text(tr("모두 저장 (.zip)")) }
        }
        for (file in shown) {
            val risk = file.risk
            val risky = attachmentIsRisky(file)
            OutlinedCard(onClick = { confirm = file }, enabled = canSave, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(attachmentIcon(file), null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        if (file.size > 0) Text(Formatter.formatFileSize(context, file.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (risk.level != AttachmentRiskLevel.OK) {
                            Text(attachmentRiskSummary(risk), style = MaterialTheme.typography.bodySmall,
                                color = if (risky) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Icon(Icons.Outlined.Download, tr("저장"))
                }
            }
        }
        if (collapsible) TextButton({ expanded = !expanded }) {
            Text(if (expanded) tr("간략히 보기") else tr("모두 보기 ({1})", files.size))
        }
    }
    confirm?.let { file ->
        val risk = file.risk
        val warning = attachmentWarning(file.name, file.mimeType)
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(tr("첨부 파일")) },
            text = {
                Column {
                    Text(file.name, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    Text(warning.ifBlank { tr("파일 이름과 마지막 확장자를 확인하세요. 출처가 불분명한 파일은 열지 마세요.") },
                        color = when (risk.level) {
                            AttachmentRiskLevel.BLOCK, AttachmentRiskLevel.WARN -> MaterialTheme.colorScheme.error
                            AttachmentRiskLevel.NOTICE -> MaterialTheme.colorScheme.onSurfaceVariant
                            AttachmentRiskLevel.OK -> MaterialTheme.colorScheme.onSurfaceVariant
                        })
                    if (file.path.endsWith("attachments.zip")) {
                        Text(tr("파일당 최대 50MB, 합계 150MB, 100개까지 지원합니다. 일부 파일이 제외될 수 있습니다."))
                    }
                    if (file.kind != null) FilledTonalButton({
                        confirm = null
                        preview = file
                    }, Modifier.padding(top = 12.dp)) { Text(tr("미리보기")) }
                }
            },
            confirmButton = {
                TextButton({ confirm = null; save(file.path, file.name) }) { Text(tr("저장 위치 선택")) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("취소")) } }
        )
    }
    zipRisk?.let { risky ->
        AlertDialog(
            onDismissRequest = { zipRisk = null },
            title = { Text(tr("위험한 첨부 파일이 포함되어 있습니다")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    risky.forEach { file ->
                        Text("• ${file.name}", color = MaterialTheme.colorScheme.error)
                    }
                    Text(tr("압축 파일의 내용은 검사되지 않았습니다. 압축을 풀기 전에 출처를 확인하세요."))
                    Text(tr("파일당 최대 50MB, 합계 150MB, 100개까지 지원합니다. 일부 파일이 제외될 수 있습니다."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton({ zipRisk = null; saveZip() }) { Text(tr("모두 저장 (.zip)")) }
            },
            dismissButton = { TextButton({ zipRisk = null }) { Text(tr("취소")) } }
        )
    }
    preview?.let { file ->
        val available = remember(files) { files.filter { it.kind != null } }
        AttachmentGallery(available, file, api, { preview = null }) { selected ->
            preview = null
            save(selected.path, selected.name)
        }
    }
}
