package com.motonav.app.ui.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Process
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.motonav.app.BuildConfig
import com.motonav.app.core.data.network.AndroidCertHelper
import com.motonav.app.security.GoogleKeyValidation
import com.motonav.app.security.GoogleKeyStore
import com.motonav.app.security.GoogleKeyVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess

@Composable
internal fun GoogleKeyEditor(activity: Activity, initialSetup: Boolean, onDismiss: () -> Unit = {}) {
    val store = remember(activity) { GoogleKeyStore(activity.applicationContext) }
    val lastFour = remember(store) { store.read()?.takeLast(4) }
    val sha1 = remember(activity) { AndroidCertHelper.getSigningCertSha1(activity).orEmpty().chunked(2).joinToString(":") }
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var validation by remember { mutableStateOf<GoogleKeyValidation?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun persist(clear: Boolean) {
        busy = true
        error = null
        val candidate = key.trim()
        if (!clear && validation?.passed != true) {
            error = GoogleKeyVerifier.inputError(candidate)
            if (error != null) {
                busy = false
                return
            }
            scope.launch {
                try {
                    validation = GoogleKeyVerifier.validate(activity, candidate)
                } finally {
                    busy = false
                }
            }
            return
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) { if (clear) store.clear() else store.save(candidate) }
            if (saved) {
                key = ""
                Toast.makeText(activity.applicationContext, "重新啟動後生效", Toast.LENGTH_SHORT).show()
                delay(650)
                activity.startActivity(Intent.makeRestartActivityTask(activity.componentName))
                Process.killProcess(Process.myPid())
                exitProcess(0)
            }
            error = "無法儲存金鑰，請再試一次。"
            busy = false
        }
    }

    val content: @Composable () -> Unit = {
        GoogleKeyContent(
            packageName = activity.packageName,
            sha1 = sha1,
            navsdk = BuildConfig.ENGINE_FLAVOR == "navsdk",
            lastFour = lastFour,
            value = key,
            onValueChange = { key = it; error = null; validation = null },
            validation = validation,
            error = error,
            busy = busy,
            onCopy = {
                activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("Android 應用程式限制", "${activity.packageName}\n$sha1"),
                )
            },
            onSave = { persist(false) },
        )
    }
    if (initialSetup) {
        SettingsScaffold(title = "設定 Google API 金鑰", onBack = activity::finish, content = content)
    } else {
        AlertDialog(
            onDismissRequest = { if (!busy) onDismiss() },
            title = { Text("Google API 金鑰") },
            text = content,
            confirmButton = {},
            dismissButton = {
                Row {
                    if (lastFour != null) TextButton(onClick = { confirmClear = true }, enabled = !busy) { Text("清除") }
                    TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
                }
            },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清除 Google API 金鑰？") },
            text = { Text("下次啟動須重新輸入金鑰。") },
            confirmButton = { TextButton(onClick = { confirmClear = false; persist(true) }) { Text("清除") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

@Composable
internal fun GoogleKeyContent(
    packageName: String,
    sha1: String,
    navsdk: Boolean,
    lastFour: String?,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    busy: Boolean,
    onCopy: () -> Unit,
    onSave: () -> Unit,
    validation: GoogleKeyValidation? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GoogleSetupStep(Icons.Default.Cloud, "1. 在 Google Cloud 建立專案並綁定帳單。")
        val services = if (navsdk) "Routes API、Places API (New)、Navigation SDK" else "Routes API、Places API (New)"
        GoogleSetupStep(Icons.Default.Extension, "2. 啟用 $services。")
        GoogleSetupStep(Icons.Default.VpnKey, "3. 建立 API 金鑰，選擇 Android 應用程式限制，填入下方套件與簽章。")
        Text("套件名稱 $packageName")
        Text("SHA-1 ${sha1.ifEmpty { "無法取得" }}")
        TextButton(onClick = onCopy, enabled = sha1.isNotEmpty()) { Text("複製套件名稱與 SHA-1") }
        if (lastFour != null) Text("目前金鑰 ••••$lastFour")
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text("Google API 金鑰") },
            singleLine = true,
            enabled = !busy,
            isError = error != null,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
        if (validation != null) {
            GoogleServiceResult("Places API (New)", validation.placesError)
            GoogleServiceResult("Routes API", validation.routesError)
            if (navsdk) Text("Navigation SDK：儲存並重新啟動後確認。")
        }
        Button(onClick = onSave, enabled = !busy && value.isNotBlank()) {
            Text(when {
                busy -> "處理中…"
                validation?.passed == true -> "儲存並重新啟動"
                else -> "驗證金鑰"
            })
        }
    }
}

@Composable
private fun GoogleSetupStep(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(text)
    }
}

@Composable
private fun GoogleServiceResult(name: String, error: String?) {
    val color = if (error == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
    Text("$name：${error ?: "驗證通過"}", color = color)
}

@Composable
internal fun NavigationSdkKeyFailure(onOpenKeySettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Navigation SDK 授權失敗", color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onOpenKeySettings) { Text("開啟金鑰設定") }
    }
}
