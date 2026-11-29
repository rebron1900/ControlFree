package com.example.controlfree.ui.main

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.controlfree.sync.CloudSyncConfig
import com.example.controlfree.sync.CloudSyncConfigRules
import com.example.controlfree.sync.CloudSyncEngine
import com.example.controlfree.sync.CloudSyncPreferences
import com.example.controlfree.sync.CloudSyncScheduler
import com.example.controlfree.sync.CloudSyncStatus
import com.example.controlfree.sync.CloudSyncStatusSnapshot
import com.example.controlfree.sync.CloudSyncTokenReadResult
import com.example.controlfree.sync.CloudSyncTokenStore
import com.example.controlfree.sync.CloudSyncTokens
import com.example.controlfree.sync.CloudSyncTokenWriteResult
import com.example.controlfree.theme.BrandColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * “云端同步”设置卡：地址、设备、token、周期和最近一次结果。
 * 这里只做上行配置，页面上明确标注不含下行。
 */
@Composable
internal fun CloudSyncSettingsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val preferences = remember { CloudSyncPreferences(context) }
    val tokenStore = remember { CloudSyncTokenStore.getInstance(context) }
    val initialConfig = remember { preferences.readConfig() }

    var enabled by remember { mutableStateOf(initialConfig.enabled) }
    var baseUrl by remember { mutableStateOf(initialConfig.baseUrl) }
    var deviceId by remember { mutableStateOf(initialConfig.deviceId) }
    var intervalMinutes by remember { mutableStateOf(initialConfig.intervalMinutes) }
    var intervalInput by remember { mutableStateOf(initialConfig.intervalMinutes.toString()) }
    var wifiOnly by remember { mutableStateOf(initialConfig.wifiOnly) }
    var tokenInput by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var hasSavedToken by remember { mutableStateOf(tokenStore.hasSavedToken()) }
    var isBusy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(preferences.readStatus()) }
    var message by remember { mutableStateOf(status.message.ifBlank { null }) }

    fun applySettings() {
        if (isBusy) return
        val normalizedUrl = CloudSyncConfigRules.normalizeBaseUrl(baseUrl)
        if (normalizedUrl == null) {
            message = "云服务地址无效：请填写 http(s)://主机[:端口] 根地址"
            return
        }
        val normalizedDeviceId = CloudSyncConfigRules.normalizeDeviceId(deviceId)
        if (normalizedDeviceId == null) {
            message = "设备 ID 只能包含字母、数字和 . : -，长度 3–64"
            return
        }
        if (!CloudSyncConfigRules.isValidInterval(intervalMinutes)) {
            message = "同步周期需在 15 分钟到 24 小时之间"
            return
        }
        val manualInterval = if (intervalInput.isBlank()) {
            intervalMinutes
        } else {
            intervalInput.toIntOrNull()
        }
        if (manualInterval == null || !CloudSyncConfigRules.isValidInterval(manualInterval)) {
            message = "同步周期需在 15 分钟到 24 小时之间，可直接输入分钟数"
            return
        }
        intervalMinutes = manualInterval
        val newToken = tokenInput.trim().takeIf(String::isNotEmpty)
        if (newToken != null && CloudSyncConfigRules.normalizeToken(newToken) == null) {
            message = "token 至少 32 个可见字符（不能有空格）"
            return
        }

        isBusy = true
        message = null
        scope.launch {
            try {
                var generatedToken = false
                if (newToken != null) {
                    when (withContext(Dispatchers.IO) { tokenStore.save(newToken) }) {
                        CloudSyncTokenWriteResult.SAVED -> {
                            hasSavedToken = true
                            tokenInput = ""
                            showToken = false
                        }
                        CloudSyncTokenWriteResult.INVALID_TOKEN -> {
                            message = "token 格式无效，未保存"
                            return@launch
                        }
                        CloudSyncTokenWriteResult.STORAGE_UNAVAILABLE -> {
                            message = "系统安全存储暂不可用，token 保存失败"
                            return@launch
                        }
                    }
                } else if (enabled && !hasSavedToken) {
                    // 接收端开启 auto_enroll 时，设备凭证可以由本机首次生成；
                    // 手动登记的场景仍需用户先粘贴服务端给的 token。
                    val generated = CloudSyncTokens.generate()
                    when (withContext(Dispatchers.IO) { tokenStore.save(generated) }) {
                        CloudSyncTokenWriteResult.SAVED -> {
                            hasSavedToken = true
                            generatedToken = true
                        }
                        CloudSyncTokenWriteResult.INVALID_TOKEN -> {
                            message = "本机凭证生成失败"
                            return@launch
                        }
                        CloudSyncTokenWriteResult.STORAGE_UNAVAILABLE -> {
                            message = "系统安全存储暂不可用，凭证保存失败"
                            return@launch
                        }
                    }
                }
                val config = CloudSyncConfig(
                    enabled = enabled,
                    baseUrl = normalizedUrl,
                    deviceId = normalizedDeviceId,
                    intervalMinutes = intervalMinutes,
                    wifiOnly = wifiOnly
                )
                if (!withContext(Dispatchers.IO) { preferences.saveConfig(config) }) {
                    message = "设置保存失败，请稍后重试"
                    return@launch
                }
                baseUrl = normalizedUrl
                deviceId = normalizedDeviceId
                CloudSyncScheduler.apply(context, config)
                if (!enabled) {
                    message = "云同步已关闭"
                    status = preferences.readStatus()
                    return@launch
                }
                message = "正在上传最近 7 天的使用记录…"
                val report = CloudSyncEngine(context).run()
                status = preferences.readStatus()
                message = if (generatedToken) {
                    "已生成本机凭证；${report.message}"
                } else {
                    report.message
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                message = "同步失败，请检查网络和接收端设置"
            } finally {
                isBusy = false
            }
        }
    }

    fun syncNow() {
        if (isBusy) return
        val config = preferences.readConfig()
        if (!config.enabled) {
            message = "请先启用并保存云同步"
            return
        }
        isBusy = true
        message = "正在上传…"
        scope.launch {
            try {
                val report = CloudSyncEngine(context).run()
                status = preferences.readStatus()
                message = report.message
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                message = "同步失败，请检查网络和接收端设置"
            } finally {
                isBusy = false
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = BrandColors.SurfaceCard),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, tint = BrandColors.Primary)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "云端同步（单向）",
                        color = BrandColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        "只把本机 App 使用记录上传到你的接收端，不拉取、不回写。",
                        color = BrandColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = enabled,
                    enabled = !isBusy,
                    onCheckedChange = { enabled = it },
                    modifier = Modifier.testTag("cloud_sync_enabled")
                )
            }

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { if (it.length <= 2_048) baseUrl = it },
                enabled = !isBusy,
                label = { Text("云服务地址") },
                placeholder = { Text("https://aw.example.com 或 http://192.168.1.20:8443") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                modifier = Modifier.fillMaxWidth().testTag("cloud_sync_base_url")
            )

            OutlinedTextField(
                value = deviceId,
                onValueChange = { if (it.length <= 64) deviceId = it },
                enabled = !isBusy,
                label = { Text("设备 ID") },
                placeholder = { Text("android-phone") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                modifier = Modifier.fillMaxWidth().testTag("cloud_sync_device_id")
            )

            OutlinedTextField(
                value = tokenInput,
                onValueChange = { if (it.length <= 512) tokenInput = it },
                enabled = !isBusy,
                label = { Text("接收端 token") },
                placeholder = {
                        Text(if (hasSavedToken) "已加密保存；留空表示不修改" else "留空自动生成（需接收端自动登记）")
                },
                singleLine = true,
                visualTransformation = if (showToken) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                trailingIcon = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            imageVector = if (showToken) {
                                Icons.Default.VisibilityOff
                            } else {
                                Icons.Default.Visibility
                            },
                            contentDescription = if (showToken) "隐藏 token" else "显示 token"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("cloud_sync_token")
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "上传周期",
                        color = BrandColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        CloudSyncConfigRules.intervalLabel(intervalMinutes),
                        color = BrandColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Slider(
                    value = intervalMinutes.toFloat(),
                    onValueChange = { value ->
                        val minutes = value.roundToInt()
                        intervalMinutes = minutes
                        intervalInput = minutes.toString()
                    },
                    valueRange = CloudSyncConfigRules.MIN_INTERVAL_MINUTES.toFloat()..
                        CloudSyncConfigRules.MAX_INTERVAL_MINUTES.toFloat(),
                    enabled = !isBusy
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CloudSyncConfigRules.INTERVAL_OPTIONS.forEach { option ->
                        FilterChip(
                            selected = intervalMinutes == option,
                            enabled = !isBusy,
                            onClick = {
                                intervalMinutes = option
                                intervalInput = option.toString()
                            },
                            label = { Text(CloudSyncConfigRules.intervalLabel(option)) }
                        )
                    }
                    OutlinedTextField(
                        value = intervalInput,
                        onValueChange = { value ->
                            val digits = value.filter(Char::isDigit).take(4)
                            intervalInput = digits
                            digits.toIntOrNull()?.let { minutes ->
                                if (CloudSyncConfigRules.isValidInterval(minutes)) {
                                    intervalMinutes = minutes
                                }
                            }
                        },
                        enabled = !isBusy,
                        label = { Text("分钟") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        modifier = Modifier.width(112.dp).testTag("cloud_sync_interval_input")
                    )
                }
                Text(
                    "最短 15 分钟（系统周期下限），最长 24 小时；拖杆或直接输入均可。",
                    color = BrandColors.TextSecondary,
                    fontSize = 11.sp
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("仅 Wi-Fi 上传", color = BrandColors.TextPrimary, fontSize = 13.sp)
                    Text(
                        "移动网络下跳过，等连上 Wi-Fi 再传。",
                        color = BrandColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = wifiOnly,
                    enabled = !isBusy,
                    onCheckedChange = { wifiOnly = it }
                )
            }

            Text(
                "接收端开启自动登记时，首次上传会自动登记本机；未开启则先在接收端添加设备，把 token 填到这里。同步范围是最近 7 天的 App 使用会话。",
                color = BrandColors.TextSecondary,
                fontSize = 11.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = ::syncNow,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).testTag("cloud_sync_now")
                ) {
                    Text("立即同步")
                }
                Button(
                    onClick = ::applySettings,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).testTag("cloud_sync_save")
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(16.dp).height(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("保存并同步")
                }
            }

            message?.let {
                Text(it, color = BrandColors.TextSecondary, fontSize = 12.sp)
            }
            statusLine(status)?.let {
                Text(it, color = BrandColors.TextSecondary, fontSize = 11.sp)
            }
        }
    }
}

private fun statusLine(status: CloudSyncStatusSnapshot): String? = when {
    status.lastSuccessAtMillis > 0L ->
        "上次成功：${formatSyncTime(status.lastSuccessAtMillis)} · ${status.lastEventCount} 条" +
            if (status.status != CloudSyncStatus.SUCCESS) " · 最近一次：${status.message}" else ""
    status.lastAttemptAtMillis > 0L ->
        "上次尝试：${formatSyncTime(status.lastAttemptAtMillis)} · ${status.message}"
    else -> null
}

private fun formatSyncTime(millis: Long): String =
    Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))