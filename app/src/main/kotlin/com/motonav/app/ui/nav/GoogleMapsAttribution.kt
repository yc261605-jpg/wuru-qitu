package com.motonav.app.ui.nav

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motonav.app.core.model.PlaceAttribution

/** 地點與路線在小型資訊區塊使用不換行的 Google Maps 文字顯名。 */
@Composable
internal fun GoogleMapsAttribution(providers: List<PlaceAttribution> = emptyList()) {
    val handler = LocalUriHandler.current
    Surface(color = Color(0xFF1F1F1F)) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text("Google Maps", color = Color.White, fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal, fontSize = 12.sp, maxLines = 1, softWrap = false)
            for (provider in providers) {
                val link = provider.uri
                Text(provider.provider, color = Color.White, fontSize = 12.sp,
                    modifier = if (link == null) Modifier else Modifier.clickable { handler.openUri(link) })
            }
        }
    }
}
