package com.motonav.app.ui.legal

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.motonav.app.core.data.speedcam.CameraRepository
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DatasetMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AppLegalDialog(
    intro: String,
    repository: CameraRepository,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var document by rememberSaveable { mutableStateOf<String?>(null) }
    val versions by produceState<Map<CameraSource, DatasetMeta>>(emptyMap(), repository) {
        value = repository.getMetas()
    }
    val notices by produceState<List<String>>(emptyList(), context) {
        value = withContext(Dispatchers.IO) { context.assets.list("legal/upstream").orEmpty().sorted() }
    }
    val paragraphs by produceState<List<String>?>(initialValue = null, document, context) {
        value = document?.let { readLegalParagraphs(context, it) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (document == null) "資料來源與授權" else document!!.substringAfterLast('/')) },
        text = {
            LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (document == null) {
                    item { Text(intro) }
                    item {
                        Text("內政部警政署｜政府資料開放授權條款－第 1 版",
                            style = MaterialTheme.typography.titleSmall)
                    }
                    items(CameraSource.entries) { source ->
                        val name = when (source) {
                            CameraSource.NPA_7320 -> "7320 測速執法設置點"
                            CameraSource.NPA_HWY_13940 -> "13940 國道公路固定式測速照相地點"
                        }
                        val meta = versions[source]
                        val version = meta?.remoteModifiedDate ?: meta?.contentSha256?.take(12) ?: "尚未匯入"
                        Text("$name\n本機資料版本 $version")
                    }
                    item {
                        LegalLink("資料來源、區間長度與圖像權源", "Data-sources.txt") { document = it }
                        LegalLink("誤入騎圖 MIT 授權", "MIT.txt") { document = it }
                        LegalLink("此變體的相依元件", "dependency-inventory.txt") { document = it }
                        LegalLink("第三方原始碼取得方式", "Source-access.txt") { document = it }
                        LegalLink("使用條款", "Terms.txt") { document = it }
                        LegalLink("隱私說明", "Privacy.txt") { document = it }
                    }
                    items(notices) { name -> LegalLink(name, "upstream/$name") { document = it } }
                } else if (paragraphs == null) {
                    item { Text("讀取中…") }
                } else {
                    items(paragraphs.orEmpty()) { text -> Text(text, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (document != null) document = null else onDismiss() }) {
                Text(if (document != null) "返回" else "關閉")
            }
        },
    )
}

@Composable
private fun LegalLink(label: String, asset: String, onSelect: (String) -> Unit) {
    TextButton(onClick = { onSelect(asset) }) { Text(label) }
}

private suspend fun readLegalParagraphs(context: Context, asset: String): List<String> = withContext(Dispatchers.IO) {
    try {
        context.assets.open("legal/$asset").bufferedReader().useLines { lines ->
            lines.flatMap { it.chunked(180).ifEmpty { listOf("") }.asSequence() }
                .chunked(12).map { it.joinToString("\n") }.toList()
        }
    } catch (_: java.io.IOException) {
        listOf("無法讀取此授權文件")
    }
}
