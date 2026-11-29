package com.example.controlfree.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.controlfree.ai.AiCompanionPreferences
import com.example.controlfree.ai.AiConnectionTestResult
import com.example.controlfree.ai.AiInterventionCoordinator
import com.example.controlfree.ai.AiModelCatalogClient
import com.example.controlfree.ai.AiModelListResult
import com.example.controlfree.ai.AiServiceConfig
import com.example.controlfree.security.AiApiKeyReadResult
import com.example.controlfree.security.AiApiKeyStore
import com.example.controlfree.security.AiApiKeyWriteResult
import com.example.controlfree.theme.BrandColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 可切换的 OpenAI 兼容云端 AI：地址、模型、密钥。
 * 密钥仍走 AndroidKeyStore；地址/模型只是非敏感偏好。
 */
@Composable
internal fun AiServiceSettingsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val apiKeyStore = remember { AiApiKeyStore.getInstance(context) }
    val preferences = remember { AiCompanionPreferences.getInstance(context) }
    val coordinator = remember { AiInterventionCoordinator.getInstance(context) }

    var baseUrl by remember { mutableStateOf(preferences.getAiBaseUrl()) }
    var model by remember { mutableStateOf(preferences.getAiModel()) }
    var availableModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelsExpanded by remember { mutableStateOf(false) }
    var hasSavedKey by remember { mutableStateOf(apiKeyStore.hasSavedKey()) }
    var apiKeyInput by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember {
        mutableStateOf(
            if (hasSavedKey) "已保存 API Key；当前服务：${preferences.getAiModel()}"
            else "未配置 API Key 时，系统会自动使用本地建议"
        )
    }
    var showClearConfirmation by remember { mutableStateOf(false) }

    fun validateService(): AiServiceConfig? {
        val normalizedBase = AiServiceConfig.normalizeBaseUrl(baseUrl)
        if (normalizedBase == null) {
            statusMessage = "API 地址无效：请填 http(s)://主机[:端口][/v1]"
            return null
        }
        val normalizedModel = AiServiceConfig.normalizeModel(model)
        if (normalizedModel == null) {
            statusMessage = "模型名无效"
            return null
        }
        baseUrl = normalizedBase
        model = normalizedModel
        return AiServiceConfig(normalizedBase, normalizedModel)
    }

    fun saveSettings() {
        if (isBusy) return
        val service = validateService() ?: return
        if (apiKeyInput.isBlank() && !hasSavedKey) {
            statusMessage = "请先输入 API Key"
            return
        }
        isBusy = true
        statusMessage = "正在保存…"
        scope.launch {
            try {
                if (apiKeyInput.isNotBlank()) {
                    when (withContext(Dispatchers.IO) { apiKeyStore.save(apiKeyInput) }) {
                        AiApiKeyWriteResult.SAVED -> {
                            hasSavedKey = true
                            apiKeyInput = ""
                            showApiKey = false
                        }
                        AiApiKeyWriteResult.INVALID_KEY -> {
                            statusMessage = "API Key 格式无效"
                            return@launch
                        }
                        AiApiKeyWriteResult.STORAGE_UNAVAILABLE -> {
                            statusMessage = "系统安全存储暂不可用，密钥保存失败"
                            return@launch
                        }
                    }
                }
                val saved = withContext(Dispatchers.IO) {
                    preferences.saveAiService(service.baseUrl, service.model)
                }
                statusMessage = if (saved) {
                    "已保存：${service.model} @ ${service.baseUrl}"
                } else {
                    "设置保存失败"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                statusMessage = "设置保存失败"
            } finally {
                isBusy = false
            }
        }
    }

    fun testConnection() {
        if (isBusy) return
        val service = validateService() ?: return
        val candidate = apiKeyInput.trim().takeIf(String::isNotEmpty)
        if (candidate == null && !hasSavedKey) {
            statusMessage = "请先输入 API Key"
            return
        }
        isBusy = true
        statusMessage = "正在测试连接…"
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    preferences.saveAiService(service.baseUrl, service.model)
                }
                if (!saved) {
                    statusMessage = "服务地址保存失败"
                    return@launch
                }
                val result = coordinator.testConnection(candidate)
                if (candidate == null && result == AiConnectionTestResult.SECURE_STORAGE_UNAVAILABLE) {
                    hasSavedKey = false
                }
                statusMessage = aiConnectionMessage(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                statusMessage = "连接测试失败"
            } finally {
                isBusy = false
            }
        }
    }

    fun fetchModels() {
        if (isBusy) return
        val normalizedBase = AiServiceConfig.normalizeBaseUrl(baseUrl)
        if (normalizedBase == null) {
            statusMessage = "API 地址无效"
            return
        }
        if (apiKeyInput.isBlank() && !hasSavedKey) {
            statusMessage = "拉取模型前请先输入 API Key"
            return
        }
        isBusy = true
        statusMessage = "正在拉取模型列表…"
        scope.launch {
            try {
                val key = apiKeyInput.trim().ifEmpty {
                    when (val stored = withContext(Dispatchers.IO) { apiKeyStore.read() }) {
                        is AiApiKeyReadResult.Available -> stored.apiKey
                        else -> ""
                    }
                }
                if (key.isEmpty()) {
                    statusMessage = "没有可用的 API Key"
                    return@launch
                }
                when (val result = AiModelCatalogClient.fetch(normalizedBase, key)) {
                    is AiModelListResult.Success -> {
                        availableModels = result.models
                        statusMessage = "找到 ${result.models.size} 个模型，可点“选择模型”"
                        modelsExpanded = true
                    }
                    AiModelListResult.InvalidApiKey -> statusMessage = "API Key 被拒绝"
                    AiModelListResult.NetworkUnavailable -> statusMessage = "网络不可用"
                    is AiModelListResult.Failed -> statusMessage = "服务返回 HTTP ${result.statusCode}"
                    AiModelListResult.InvalidResponse -> statusMessage = "模型列表格式无法识别"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                statusMessage = "拉取模型失败"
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
                Icon(Icons.Default.Assistant, null, tint = BrandColors.Primary)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "云端 AI 服务",
                        color = BrandColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        "OpenAI 兼容端点；默认 DeepSeek 官方",
                        color = BrandColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (hasSavedKey) {
                    IconButton(
                        enabled = !isBusy,
                        onClick = { showClearConfirmation = true },
                        modifier = Modifier.testTag("clear_ai_api_key")
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "清除已保存的 API Key",
                            tint = BrandColors.Danger
                        )
                    }
                }
            }

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { if (it.length <= 1_024) baseUrl = it },
                enabled = !isBusy,
                label = { Text("API 地址") },
                placeholder = { Text("https://api.deepseek.com 或 http://192.168.1.2:1234/v1") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                modifier = Modifier.fillMaxWidth().testTag("ai_base_url_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = model,
                    onValueChange = { if (it.length <= 128) model = it },
                    enabled = !isBusy,
                    label = { Text("模型") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.weight(1f).testTag("ai_model_input")
                )
                OutlinedButton(
                    onClick = ::fetchModels,
                    enabled = !isBusy,
                    modifier = Modifier.testTag("ai_fetch_models")
                ) { Text("拉取模型") }
            }

            if (availableModels.isNotEmpty()) {
                Box {
                    OutlinedButton(
                        onClick = { modelsExpanded = true },
                        enabled = !isBusy
                    ) {
                        Text("选择模型（${availableModels.size}）")
                    }
                    DropdownMenu(
                        expanded = modelsExpanded,
                        onDismissRequest = { modelsExpanded = false }
                    ) {
                        availableModels.forEach { candidate ->
                            DropdownMenuItem(
                                text = { Text(candidate) },
                                onClick = {
                                    model = candidate
                                    modelsExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            if (!hasSavedKey) {
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { if (it.length <= 256) apiKeyInput = it },
                    enabled = !isBusy,
                    label = { Text("API Key") },
                    placeholder = { Text("sk-... 或自定义服务密钥") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) {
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
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = if (showApiKey) "隐藏 API Key" else "显示 API Key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("ai_api_key_input")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = ::testConnection,
                    enabled = !isBusy && (apiKeyInput.isNotBlank() || hasSavedKey),
                    modifier = Modifier.weight(1f).testTag("ai_test_connection")
                ) { Text("测试连接") }
                Button(
                    onClick = ::saveSettings,
                    enabled = !isBusy && (apiKeyInput.isNotBlank() || hasSavedKey),
                    modifier = Modifier.weight(1f).testTag("ai_save_settings")
                ) { Text("保存设置") }
            }

            Text(
                "自定义地址支持内网 http（Ollama / LM Studio 等）；只建议在可信网络使用。",
                color = BrandColors.TextSecondary,
                fontSize = 11.sp
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(16.dp).height(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    statusMessage,
                    color = BrandColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f).testTag("ai_service_status")
                )
            }
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showClearConfirmation = false },
            title = { Text("清除 API Key？") },
            text = { Text("清除后将停止使用云端大模型，系统会自动降级为本地建议。") },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = {
                        if (isBusy) return@Button
                        isBusy = true
                        scope.launch {
                            val cleared = withContext(Dispatchers.IO) { apiKeyStore.clear() }
                            if (cleared) {
                                hasSavedKey = false
                                apiKeyInput = ""
                                showClearConfirmation = false
                                statusMessage = "API Key 已清除，已降级为本地建议"
                            } else {
                                statusMessage = "API Key 清除失败，请稍后重试"
                            }
                            isBusy = false
                        }
                    }
                ) { Text("清除") }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { showClearConfirmation = false }
                ) { Text("取消") }
            }
        )
    }
}

private fun aiConnectionMessage(result: AiConnectionTestResult): String = when (result) {
    AiConnectionTestResult.SUCCESS -> "连接成功，云端 AI 可用"
    AiConnectionTestResult.MISSING_API_KEY -> "请先输入或保存 API Key"
    AiConnectionTestResult.INVALID_API_KEY -> "API Key 无效或无模型访问权限"
    AiConnectionTestResult.SECURE_STORAGE_UNAVAILABLE -> "系统安全存储不可用，请重新保存密钥"
    AiConnectionTestResult.NETWORK_UNAVAILABLE -> "网络连接失败，锁屏时会自动使用本地建议"
    AiConnectionTestResult.SERVICE_BUSY -> "AI 服务繁忙或限流，请稍后再试"
    AiConnectionTestResult.INVALID_RESPONSE -> "服务响应无法识别，请检查地址和模型"
}