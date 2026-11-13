package com.muxuechat.presentation.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muxuechat.domain.model.*
import com.muxuechat.presentation.common.ModelNotes
import com.muxuechat.presentation.common.components.ModelNoteList
import com.muxuechat.presentation.common.describeDirectorySource
import com.muxuechat.presentation.common.displayName
import com.muxuechat.presentation.settings.components.SettingsGroup
import com.muxuechat.presentation.settings.sections.*
import com.muxuechat.presentation.theme.Spacing

typealias SettingsMutation = (ChatSettings) -> ChatSettings
typealias CustomProviderMutation = (CustomProvider) -> CustomProvider

private val DEEPSEEK_PAGE_ID = ChatProviderId.DEEPSEEK.storageValue

/**
 * 设置页。
 *
 * 主页只是一份服务列表加各任务分组；点一个服务进入它自己的配置页（同一屏内的二级页，不另开 Destination）。
 * 配置页里改什么都不会切换聊天正在用的服务——使用哪个模型只在聊天页的模型面板里选（用户 2026-11-14 确认）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: ChatSettings,
    displaySettings: DisplaySettings,
    statusMessage: String?,
    onSettingsChange: (SettingsMutation) -> Unit,
    onDisplayScaleChange: (DisplayScale) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    providersWithSavedKey: Set<String>,
    refreshingModelsProviderId: String?,
    onAddProvider: (name: String, baseUrl: String) -> Unit,
    onAddXaiProvider: () -> Unit,
    onAddGoogleProvider: () -> Unit,
    onUpdateProvider: (providerId: String, transform: CustomProviderMutation) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onSaveProviderKey: (providerId: String, apiKey: String) -> Unit,
    onClearProviderKey: (String) -> Unit,
    onRefreshProviderModels: (String) -> Unit,
    xaiAuthState: XaiAuthUiState,
    onXaiLogin: () -> Unit,
    onXaiCancelLogin: () -> Unit,
    onXaiSignOut: () -> Unit,
    onXaiBrowserUnavailable: () -> Unit,
    googleAuthState: GoogleAuthUiState,
    onGoogleLogin: () -> Unit,
    onGoogleSignOut: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    refreshErrors: Map<String, String> = emptyMap(),
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val flushCoordinator = remember { SettingsFlushCoordinator() }
    // 主页与各配置页各存一份可保存状态（滚动位置、分组展开），从配置页返回时主页原样恢复。
    val pageStateHolder = rememberSaveableStateHolder()
    // 正在查看的服务配置页：DeepSeek 用其存储值，自定义供应商用 id；null 是设置主页。
    var openedPageId by rememberSaveable { mutableStateOf<String?>(null) }
    // 添加服务前的 id 快照；新 id 出现时直接打开它的配置页，接着填 Key、登录或刷新模型。
    var providerIdsBeforeAdd by remember { mutableStateOf<Set<String>?>(null) }

    val openedProvider = settings.customProviders.firstOrNull { it.id == openedPageId }
    // 配置页对应的供应商被删掉（或换了设备数据）就回到主页，而不是停在一个空页。
    val pageId = openedPageId?.takeIf { it == DEEPSEEK_PAGE_ID || openedProvider != null }

    LaunchedEffect(settings.customProviders, providerIdsBeforeAdd) {
        val before = providerIdsBeforeAdd ?: return@LaunchedEffect
        settings.customProviders.firstOrNull { it.id !in before }?.let { created ->
            openedPageId = created.id
            providerIdsBeforeAdd = null
        }
    }

    val closePage = {
        flushCoordinator.flush()
        if (pageId != null) openedPageId = null else onBack()
    }

    LaunchedEffect(statusMessage) {
        if (!statusMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(statusMessage)
        }
    }
    BackHandler(onBack = closePage)

    CompositionLocalProvider(LocalSettingsFlushCoordinator provides flushCoordinator) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = when {
                                pageId == null -> "设置"
                                pageId == DEEPSEEK_PAGE_ID -> "DeepSeek"
                                else -> openedProvider?.displayName.orEmpty()
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = closePage) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "返回",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                )
            },
        ) { innerPadding ->
            pageStateHolder.SaveableStateProvider(pageId ?: "settings-home") {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .imePadding()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    when {
                        pageId == DEEPSEEK_PAGE_ID -> DeepSeekPage(
                            settings = settings,
                            hasSavedKey = DEEPSEEK_PAGE_ID in providersWithSavedKey,
                            refreshError = refreshErrors[DEEPSEEK_PAGE_ID],
                            refreshingModelsProviderId = refreshingModelsProviderId,
                            onSettingsChange = onSettingsChange,
                            onSaveApiKey = onSaveApiKey,
                            onClearApiKey = onClearApiKey,
                            onRefresh = {
                                flushCoordinator.flush()
                                onRefreshProviderModels(DEEPSEEK_PAGE_ID)
                            },
                        )
                        openedProvider != null -> key(openedProvider.id) {
                            refreshErrors[openedProvider.id]?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(Spacing.Content))
                            }
                            CustomProviderSection(
                                provider = openedProvider,
                                hasSavedKey = openedProvider.id in providersWithSavedKey,
                                isRefreshingThis = refreshingModelsProviderId == openedProvider.id,
                                isRefreshingOther = refreshingModelsProviderId != null &&
                                    refreshingModelsProviderId != openedProvider.id,
                                onUpdate = { onUpdateProvider(openedProvider.id, it) },
                                onDelete = {
                                    flushCoordinator.flush()
                                    onDeleteProvider(openedProvider.id)
                                    openedPageId = null
                                },
                                onSaveKey = { onSaveProviderKey(openedProvider.id, it) },
                                onClearKey = { onClearProviderKey(openedProvider.id) },
                                onRefreshModels = { onRefreshProviderModels(openedProvider.id) },
                                xaiAuthContent = {
                                    XaiAuthSection(
                                        state = xaiAuthState,
                                        onLogin = onXaiLogin,
                                        onCancelLogin = onXaiCancelLogin,
                                        onSignOut = onXaiSignOut,
                                        onBrowserUnavailable = onXaiBrowserUnavailable,
                                    )
                                },
                                googleAuthContent = {
                                    GoogleAuthSection(
                                        state = googleAuthState,
                                        onLogin = onGoogleLogin,
                                        onSignOut = onGoogleSignOut,
                                    )
                                },
                            )
                        }
                        else -> SettingsHome(
                            settings = settings,
                            displaySettings = displaySettings,
                            xaiAuthState = xaiAuthState,
                            googleAuthState = googleAuthState,
                            refreshingModelsProviderId = refreshingModelsProviderId,
                            onOpenProvider = { id ->
                                flushCoordinator.flush()
                                openedPageId = id
                            },
                            onAddProvider = { name, baseUrl ->
                                flushCoordinator.flush()
                                providerIdsBeforeAdd = settings.customProviders.map { it.id }.toSet()
                                onAddProvider(name, baseUrl)
                            },
                            onAddXaiProvider = {
                                flushCoordinator.flush()
                                providerIdsBeforeAdd = settings.customProviders.map { it.id }.toSet()
                                onAddXaiProvider()
                            },
                            onAddGoogleProvider = {
                                flushCoordinator.flush()
                                providerIdsBeforeAdd = settings.customProviders.map { it.id }.toSet()
                                onAddGoogleProvider()
                            },
                            onSettingsChange = onSettingsChange,
                            onUpdateProvider = onUpdateProvider,
                            onDisplayScaleChange = onDisplayScaleChange,
                            onRefreshDeepSeekModels = {
                                flushCoordinator.flush()
                                onRefreshProviderModels(DEEPSEEK_PAGE_ID)
                            },
                            onXaiLogin = onXaiLogin,
                            onXaiCancelLogin = onXaiCancelLogin,
                            onXaiSignOut = onXaiSignOut,
                            onXaiBrowserUnavailable = onXaiBrowserUnavailable,
                            onGoogleLogin = onGoogleLogin,
                            onGoogleSignOut = onGoogleSignOut,
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsHome(
    settings: ChatSettings,
    displaySettings: DisplaySettings,
    xaiAuthState: XaiAuthUiState,
    googleAuthState: GoogleAuthUiState,
    refreshingModelsProviderId: String?,
    onOpenProvider: (String) -> Unit,
    onAddProvider: (name: String, baseUrl: String) -> Unit,
    onAddXaiProvider: () -> Unit,
    onAddGoogleProvider: () -> Unit,
    onSettingsChange: (SettingsMutation) -> Unit,
    onUpdateProvider: (providerId: String, transform: CustomProviderMutation) -> Unit,
    onDisplayScaleChange: (DisplayScale) -> Unit,
    onRefreshDeepSeekModels: () -> Unit,
    onXaiLogin: () -> Unit,
    onXaiCancelLogin: () -> Unit,
    onXaiSignOut: () -> Unit,
    onXaiBrowserUnavailable: () -> Unit,
    onGoogleLogin: () -> Unit,
    onGoogleSignOut: () -> Unit,
) {
    Text(
        text = "除各服务的 Key 外，设置会自动保存，并在下一次发送消息时生效。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.Content, vertical = Spacing.Small),
    )
    SettingsGroup(
        title = "模型服务",
        summary = "${settings.activeProviderLabel} · ${settings.activeModel.ifBlank { "未选择模型" }}",
        initiallyExpanded = true,
    ) {
        ProviderSection(
            settings = settings,
            onOpenProvider = onOpenProvider,
            onAddProvider = onAddProvider,
            onAddXaiProvider = onAddXaiProvider,
            onAddGoogleProvider = onAddGoogleProvider,
        )
    }
    // 登录是全局的：有对应供应商时在它的配置页里操作；删掉供应商后仍要能在这里退出登录。
    if (settings.customProviders.none { it.usesXaiOAuth }) {
        SettingsGroup(title = "xAI 订阅登录", summary = xaiAuthSummary(xaiAuthState.auth)) {
            XaiAuthSection(
                state = xaiAuthState,
                onLogin = onXaiLogin,
                onCancelLogin = onXaiCancelLogin,
                onSignOut = onXaiSignOut,
                onBrowserUnavailable = onXaiBrowserUnavailable,
            )
        }
    }
    if (settings.customProviders.none { it.usesGoogleOAuth }) {
        SettingsGroup(title = "Google Vertex 登录", summary = googleAuthSummary(googleAuthState.auth)) {
            GoogleAuthSection(state = googleAuthState, onLogin = onGoogleLogin, onSignOut = onGoogleSignOut)
        }
    }
    SettingsGroup(title = "RP 辅助请求", summary = rpAuxiliarySummary(settings)) {
        RpAuxiliaryModelSection(settings, onSettingsChange)
    }
    SettingsGroup("提示词与生成", "${if (settings.streamEnabled) "流式输出" else "完整回复"} · 输出上限 ${settings.maxTokens}") {
        SystemPromptSection(settings, onSettingsChange)
        GenerationSection(settings, onSettingsChange)
    }
    SettingsGroup("思考与采样", if (settings.usesDeepSeekParameters) {
        if (settings.thinkingMode == ThinkingMode.ENABLED) "思考已开启 · ${settings.reasoningEffort.displayName}；采样不生效" else "思考已关闭；采样生效"
    } else {
        settings.activeCustomProvider
            ?.let { "reasoning_effort：${it.reasoningEffort.ifBlank { "不发送" }}" }
            ?: "尚未配置自定义供应商"
    }) {
        key(settings.activeCustomProvider?.id) {
            ThinkingAndSamplingSection(settings, onSettingsChange, onUpdateProvider)
        }
    }
    SettingsGroup("上下文管理", if (settings.contextCostCapEnabled) "输入成本上限 ${settings.contextCostCapTokens} tokens" else "按模型窗口计算，无额外成本上限") {
        ContextCapacitySection(
            settings = settings,
            isRefreshingThis = refreshingModelsProviderId == DEEPSEEK_PAGE_ID,
            isRefreshingOther = refreshingModelsProviderId != null && refreshingModelsProviderId != DEEPSEEK_PAGE_ID,
            onRefreshDeepSeekModels = onRefreshDeepSeekModels,
            onChange = onSettingsChange,
        )
    }
    SettingsGroup("外观", "${displaySettings.displayScale.label} · 深浅色跟随系统") {
        DisplaySection(displaySettings, onDisplayScaleChange)
    }
}

/** DeepSeek 的配置页：Key、地址、模型目录。 */
@Composable
private fun DeepSeekPage(
    settings: ChatSettings,
    hasSavedKey: Boolean,
    refreshError: String?,
    refreshingModelsProviderId: String?,
    onSettingsChange: (SettingsMutation) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onRefresh: () -> Unit,
) {
    SecureKeySection(
        title = "DeepSeek API Key",
        description = "",
        placeholder = "输入 API Key",
        hasSavedKey = hasSavedKey,
        onSave = onSaveApiKey,
        onClear = onClearApiKey,
    )
    DeepSeekConnectionSection(settings, onSettingsChange)
    Column(
        modifier = Modifier.padding(horizontal = Spacing.Content, vertical = Spacing.Small),
        verticalArrangement = Arrangement.spacedBy(Spacing.Small),
    ) {
        refreshError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text(
            describeDirectorySource(settings.deepSeekModelDirectory),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ModelNoteList(
            ModelNotes.deepSeekNotes(
                settings.model,
                settings.deepSeekModelDirectory,
                settings.deepSeekModelContextWindows[settings.model],
            ),
        )
        RefreshModelsButton(
            isRefreshingThis = refreshingModelsProviderId == DEEPSEEK_PAGE_ID,
            isRefreshingOther = refreshingModelsProviderId != null && refreshingModelsProviderId != DEEPSEEK_PAGE_ID,
            idleLabel = "刷新 DeepSeek 模型目录",
            onRefresh = onRefresh,
        )
    }
}
