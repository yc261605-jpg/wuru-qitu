package com.motonav.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

internal object FeedbackForm {
    const val URL = "https://docs.google.com/forms/d/e/1FAIpQLScV9vcpGYAAIJakMO0j0Ug-5MXn6TubZTn4Rh4N4iPUHOnV7A/viewform"

    fun open(context: Context) {
        val url = Uri.parse(URL)
        val browserIntent = Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)
        // A null session requests a Custom Tab without binding to a browser service.
        // Browsers without Custom Tabs handle this ACTION_VIEW as a normal tab.
        val customTabIntent = Intent(browserIntent).putExtras(
            Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) },
        )
        try {
            context.startActivity(customTabIntent)
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(browserIntent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "找不到可開啟表單的瀏覽器。", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
internal fun FeedbackDialog(onDismiss: () -> Unit, onOpen: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("意見回饋") },
        text = {
            Text("將開啟 Google 表單（需登入 Google 帳號）。")
        },
        confirmButton = { TextButton(onClick = onOpen) { Text("前往") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
