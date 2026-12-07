package com.motonav.app.ui.speedcam

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.motonav.app.speedcam.SourceStatus
import com.motonav.app.speedcam.SourceStatusUi
import com.motonav.app.speedcam.SpeedCamUpdateController
import com.motonav.app.speedcam.SpeedCamUpdateUiState
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.RacingPrimaryButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SpeedCamUpdateCard(
    controller: SpeedCamUpdateController,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val state by controller.uiState.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val checked = state.lastCheckedAtMs?.let {
        SimpleDateFormat(if (compact) "MM-dd HH:mm" else "yyyy-MM-dd HH:mm", Locale.TAIWAN).format(Date(it))
    }
    val checkedLabel = checked?.let { "上次檢查 $it" } ?: "尚未檢查"
    val count = state.totalCount?.let { "%,d 筆".format(Locale.TAIWAN, it) }
    val color = when (state.phase) {
        SpeedCamUpdateUiState.Phase.Success -> RacingColors.ElectricCyan
        SpeedCamUpdateUiState.Phase.PartialSuccess -> RacingColors.WarningYellow
        SpeedCamUpdateUiState.Phase.Failed -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val addresses = state.diff?.sampleAddedAddresses.orEmpty()

    RacingCarbonCard(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val summary = listOfNotNull(count?.let { "本機 $it" }, checkedLabel).joinToString("・")
            if (compact) {
                Text("測速資料・$summary", fontWeight = FontWeight.Bold)
            } else {
                Text("測速資料更新", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(summary, style = MaterialTheme.typography.bodySmall)
                SpeedCamSources(state.sources)
            }
            if (state.message.isNotBlank()) {
                Text(
                    text = state.message,
                    modifier = Modifier.fillMaxWidth().background(color.copy(alpha = 0.09f)).padding(8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = color,
                )
            }
            if (compact) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UpdateDetailsToggle("明細", expanded) { expanded = !expanded }
                    UpdateButton(state, { controller.requestUpdate() }, compact = true)
                }
            } else if (addresses.isNotEmpty()) {
                UpdateDetailsToggle("新增地址（${addresses.size} 筆）", expanded) { expanded = !expanded }
            }
            if (expanded) {
                if (compact) SpeedCamSources(state.sources)
                for (address in addresses) {
                    Text("＋ $address", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!compact) UpdateButton(state, { controller.requestUpdate() }, compact = false)
        }
    }
}

@Composable
private fun SpeedCamSources(sources: List<SourceStatusUi>) {
    for (source in sources) {
        HorizontalDivider()
        val statusColor = when (source.status) {
            SourceStatus.NORMAL -> RacingColors.ElectricCyan
            SourceStatus.FAILED -> MaterialTheme.colorScheme.error
            SourceStatus.UNSUPPORTED -> RacingColors.WarningYellow
            SourceStatus.UNCHANGED -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(source.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(
                if (source.status == SourceStatus.UNSUPPORTED) "暫不支援" else source.status.label,
                modifier = Modifier.background(statusColor.copy(alpha = 0.14f)).padding(horizontal = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = statusColor,
            )
        }
        val detail = listOfNotNull(
            source.rowCount?.let { "%,d 筆".format(Locale.TAIWAN, it) },
            source.remoteModifiedDate?.let { "官方異動 $it" },
            source.message.takeIf { it.isNotBlank() },
        )
        if (detail.isNotEmpty()) {
            Text(detail.joinToString("・"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun UpdateDetailsToggle(label: String, expanded: Boolean, onClick: () -> Unit) {
    val indicator = if (expanded) "▾" else "▸"
    Text(
        "$indicator $label",
        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 12.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun UpdateButton(state: SpeedCamUpdateUiState, onCheck: () -> Unit, compact: Boolean) {
    RacingPrimaryButton(onClick = onCheck, enabled = !state.isBusy,
        modifier = if (compact) Modifier else Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.isBusy) CircularProgressIndicator(
                modifier = Modifier.size(16.dp), color = RacingColors.ElectricCyan, strokeWidth = 2.dp,
            )
            Text(if (state.isBusy) "檢查中…" else if (compact) "檢查" else "立即檢查")
        }
    }
}
