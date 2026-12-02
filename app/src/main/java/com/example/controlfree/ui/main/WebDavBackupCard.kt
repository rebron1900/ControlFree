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
import androidx.compose.material.icons.filled.DeleteOutline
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
import com.example.controlfree.backup.BackupFrequency
import com.example.controlfree.backup.WebDavBackupConfig
import com.example.controlfree.backup.WebDavBackupPreferences
import com.example.controlfree.backup.WebDavBackupRules
import com.example.controlfree.backup.WebDavBackupScheduler
import com.example.controlfree.backup.WebDavBackupStatus
import com.example.controlfree.backup.WebDavPasswordStore
import com.example.controlfree.backup.WebDavPasswordWriteResult
import com.example.controlfree.theme.BrandColors
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * “WebDAV 自动备份”设置卡：服务器、目录、账号密码、周期与最近一次结果。
 * 密码走 AndroidKeyStore；备份内容是数据库 + 全部偏好 + 私有文件。
 */
@Composable
internal fun WebDavBackupCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val preferences = remember { WebDavBackupPreferences(context) }
    val passwordStore = remember { WebDavPasswordStore.getInstance(context) }
    val initialConfig = remember { preferences.readConfig() }

    var enabled by remember { mutableStateOf(initialConfig.enabled) }
    var baseUrl by remember { mutableStateOf(initialConfig.baseUrl) }
    var remoteDir by remember { mutableStateOf(initialConfig.remoteDir) }
    var username by remember { mutableStateOf(initialConfig.username) }
    var frequency by remember { mutableStateOf(initialConfig.frequency) }
    var weekday by remember { mutableStateOf(initialConfig.weekday) }
    var hourInput by remember { mutableStateOf(initialConfig.hour.toString().padStart(2, '0')) }
    var minuteInput by remember {
        mutableStateOf(initialConfig.minute.toString().padStart(2, '0'))
    }
    var wifiOnly by remember { mutableStateOf(initialConfig.wifiOnly) }
    var passwordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var hasSavedPassword by remember { mutableStateOf(passwordStore.hasSavedPassword()) }
    var isBusy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(preferences.readStatus()) }
    var message by remember { mutableStateOf(status.lastMessage.ifBlank { null }) }

    fun validate(): WebDavBackupConfig? {
        val normalizedUrl = WebDavBackupRules.normalizeBaseUrl(baseUrl)
        if (normalizedUrl == null) {
            message = "服务器地址无效：请填写 http(s)://主机[:端口][/dav]"
            return null
        }
        val normalizedDir = WebDavBackupRules.normalizeRemoteDir(remoteDir)
        if (normalizedDir == null) {
            message = "远程目录无效：形如 /ControlFree，不能包含 .."
            return null
        }
        val normalizedUsername = WebDavBackupRules.normalizeUsername(username)
        if (normalizedUsername == null) {
            message = "用户名过长或包含控制字符"
            return null
        }
        val hour = hourInput.trim().toIntOrNull()
        val minute = minuteInput.trim().toIntOrNull()
        if (hour == null || !WebDavBackupRules.isValidHour(hour)) {
            message = "小时需在 0–23 之间"
            return null
        }
        if (minute == null || !WebDavBackupRules.isValidMinute(minute)) {
            message = "分钟需在 0–59 之间"
            return null
        }
        baseUrl = normalizedUrl
        remoteDir = normalizedDir
        username = normalizedUsername
        hourInput = hour.toString().padStart(2, '0')
        minuteInput = minute.toString().padStart(2, '0')
        return WebDavBackupConfig(
            enabled = enabled,
            baseUrl = normalizedUrl,
            remoteDir = normalizedDir,
            username = normalizedUsername,
            frequency = frequency,
            weekday = weekday,
            hour = hour,
            minute = minute,
            wifiOnly = wifiOnly
        )
    }

    fun save(enableAfter: Boolean) {
        if (isBusy) return
        if (enableAfter) enabled = true
        val config = validate() ?: return
        if (passwordInput.isBlank() && !hasSavedPassword && config.username.isNotEmpty()) {
            message = "填写了用户名就必须填写 WebDAV 密码"
            return
        }
        isBusy = true
        message = null
        scope.launch {
            try {
                if (passwordInput.isNotBlank()) {
                    when (withContext(Dispatchers.IO) { passwordStore.save(passwordInput) }) {
                        WebDavPasswordWriteResult.SAVED -> {
                            hasSavedPassword = true
                            passwordInput = ""
                            showPassword = false
                        }
                        WebDavPasswordWriteResult.INVALID_PASSWORD -> {
                            message = "密码格式无效"
                            return@launch
                        }
                        WebDavPasswordWriteResult.STORAGE_UNAVAILABLE -> {
                            message = "系统安全存储暂不可用，密码保存失败"
                            return@launch
                        }
                    }
                }
                val saved = withContext(Dispatchers.IO) { preferences.saveConfig(config) }
                if (!saved) {
                    message = "设置保存失败"
                    return@launch
                }
                WebDavBackupScheduler.apply(context, config, resetSchedule = true)
                message = if (config.enabled) {
                    buildNextRunMessage(config)
                } else {
                    "已保存，自动备份未启用"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                message = "设置保存失败"
            } finally {
                isBusy = false
            }
        }
    }

    fun backupNow() {
        if (isBusy) return
        val config = validate() ?: return
        if (!hasSavedPassword && passwordInput.isBlank() && config.username.isNotEmpty()) {
            message = "填写了用户名就必须填写 WebDAV 密码"
            return
        }
        isBusy = true
        message = "正在打包并上传…"
        scope.launch {
            try {
                if (passwordInput.isNotBlank()) {
                    val saved = withContext(Dispatchers.IO) { passwordStore.save(passwordInput) }
                    if (saved == WebDavPasswordWriteResult.SAVED) {
                        hasSavedPassword = true
                        passwordInput = ""
                    }
                }
                withContext(Dispatchers.IO) {
                    preferences.saveConfig(config)
                }
                // 手动备份直接执行，不再经过 WorkManager，失败原因能立刻显示出来。
                val report = com.example.controlfree.backup.WebDavBackupEngine(context)
                    .run(ignoreEnabled = true)
                status = preferences.readStatus()
                message = report.message
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "备份执行失败，请查看状态或重试"
            } finally {
                isBusy = false
            }
        }
    }

    fun testConnection() {
        if (isBusy) return
        val config = validate() ?: return
        if (!hasSavedPassword && passwordInput.isBlank() && config.username.isNotEmpty()) {
            message = "填写了用户名就必须填写 WebDAV 密码"
            return
        }
        isBusy = true
        message = "正在测试…"
        scope.launch {
            try {
                val webDavPassword = when {
                    passwordInput.isNotBlank() -> passwordInput
                    hasSavedPassword -> when (val stored = passwordStore.read()) {
                        is com.example.controlfree.backup.WebDavPasswordReadResult.Available ->
                            stored.webDavPassword
                        else -> ""
                    }
                    else -> ""
                }
                message = when (
                    val probe = com.example.controlfree.backup.WebDavClient.probe(config, webDavPassword)
                ) {
                    is com.example.controlfree.backup.WebDavProbeResult.Reachable ->
                        "地址可达（HTTP ${probe.statusCode}）"
                    com.example.controlfree.backup.WebDavProbeResult.Unauthorized ->
                        "认证失败（HTTP 401/403）：检查用户名、密码或认证方式"
                    com.example.controlfree.backup.WebDavProbeResult.NetworkUnavailable ->
                        "无法连接服务器：检查地址、端口和网络"
                    is com.example.controlfree.backup.WebDavProbeResult.Failed ->
                        if (probe.statusCode == 404) {
                            "HTTP 404：远程目录不存在，把远程目录留空或先手动创建"
                        } else {
                            "服务器返回 HTTP ${probe.statusCode}"
                        }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "测试失败"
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
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.CloudUpload, null, tint = BrandColors.Primary)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "WebDAV 自动备份",
                        color = BrandColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        "数据库、全部设置与私有文件打包上传",
                        color = BrandColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { checked ->
                        enabled = checked
                        if (!checked) {
                            WebDavBackupScheduler.cancel(context)
                            scope.launch {
                                val latest = preferences.readConfig().copy(enabled = false)
                                withContext(Dispatchers.IO) { preferences.saveConfig(latest) }
                            }
                            message = "自动备份已停用"
                        } else {
                            save(enableAfter = true)
                        }
                    },
                    modifier = Modifier.testTag("webdav_backup_enabled")
                )
            }

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { if (it.length <= 2_048) baseUrl = it },
                enabled = !isBusy,
                label = { Text("WebDAV 地址") },
                placeholder = { Text("https://dav.example.com/remote.php/dav/files/me") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                modifier = Modifier.fillMaxWidth().testTag("webdav_backup_url")
            )

            OutlinedTextField(
                value = remoteDir,
                onValueChange = { if (it.length <= 512) remoteDir = it },
                enabled = !isBusy,
                label = { Text("远程目录") },
                placeholder = { Text("/ControlFree") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                modifier = Modifier.fillMaxWidth().testTag("webdav_backup_dir")
            )

            OutlinedTextField(
                value = username,
                onValueChange = { if (it.length <= 128) username = it },
                enabled = !isBusy,
                label = { Text("用户名（无则留空）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                modifier = Modifier.fillMaxWidth().testTag("webdav_backup_username")
            )

            if (!hasSavedPassword) {
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = { if (it.length <= 256) passwordInput = it },
                    enabled = !isBusy,
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = if (showPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = if (showPassword) "隐藏密码" else "显示密码"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("webdav_backup_secret")
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "密码已加密保存",
                        color = BrandColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        enabled = !isBusy,
                        onClick = {
                            scope.launch {
                                val cleared = withContext(Dispatchers.IO) { passwordStore.clear() }
                                if (cleared) {
                                    hasSavedPassword = false
                                    message = "密码已清除"
                                }
                            }
                        }
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "清除已保存的密码",
                            tint = BrandColors.Danger
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BackupFrequency.entries.forEach { option ->
                    FilterChip(
                        selected = frequency == option,
                        onClick = { frequency = option },
                        enabled = !isBusy,
                        label = { Text(WebDavBackupRules.frequencyLabel(option)) }
                    )
                }
                Spacer(Modifier.width(4.dp))
                OutlinedTextField(
                    value = hourInput,
                    onValueChange = { input ->
                        if (input.length <= 2 && input.all(Char::isDigit)) hourInput = input
                    },
                    enabled = !isBusy,
                    label = { Text("时") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier.width(76.dp)
                )
                OutlinedTextField(
                    value = minuteInput,
                    onValueChange = { input ->
                        if (input.length <= 2 && input.all(Char::isDigit)) minuteInput = input
                    },
                    enabled = !isBusy,
                    label = { Text("分") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.width(76.dp)
                )
            }

            if (frequency == BackupFrequency.WEEKLY) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DayOfWeek.entries.forEach { day ->
                        FilterChip(
                            selected = weekday == day,
                            onClick = { weekday = day },
                            enabled = !isBusy,
                            label = { Text(WebDavBackupRules.weekdayLabel(day)) }
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("仅 Wi-Fi 备份", color = BrandColors.TextPrimary, fontSize = 13.sp)
                    Text(
                        "移动网络下不自动上传",
                        color = BrandColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = wifiOnly,
                    onCheckedChange = { wifiOnly = it },
                    enabled = !isBusy
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = ::backupNow,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).testTag("webdav_backup_now")
                ) { Text("立即备份") }
                OutlinedButton(
                    onClick = ::testConnection,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).testTag("webdav_backup_test")
                ) { Text("测试") }
                Button(
                    onClick = { save(enableAfter = true) },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).testTag("webdav_backup_save")
                ) { Text("保存并启用") }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(16.dp).height(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    message ?: statusLine(status),
                    color = BrandColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f).testTag("webdav_backup_status")
                )
            }
        }
    }
}

private fun buildNextRunMessage(config: WebDavBackupConfig): String {
    val next = WebDavBackupRules.nextRunAt(ZonedDateTime.now(), config)
    val formatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")
    val dayPart = if (config.frequency == BackupFrequency.WEEKLY) {
        WebDavBackupRules.weekdayLabel(config.weekday)
    } else {
        "每天"
    }
    return "已保存，$dayPart ${WebDavBackupRules.timeLabel(config.hour, config.minute)} 自动备份（下次 ${next.format(formatter)}）"
}

private fun statusLine(status: WebDavBackupStatus): String {
    if (status.lastAttemptAtMillis <= 0L) return "尚未备份"
    val formatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")
    val time = java.time.Instant.ofEpochMilli(status.lastAttemptAtMillis)
        .atZone(java.time.ZoneId.systemDefault())
        .format(formatter)
    val prefix = if (status.lastSucceeded) "上次成功" else "上次失败"
    val detail = status.lastMessage.ifBlank { "" }
    return "$prefix $time${if (detail.isBlank()) "" else "：$detail"}"
}
