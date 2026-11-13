package com.muxuechat.presentation.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.foundation.layout.offset
import com.muxuechat.presentation.theme.MinIconTouchTarget
import com.muxuechat.presentation.theme.Spacing
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muxuechat.domain.model.ChatMessage
import com.muxuechat.domain.model.ChatRole
import com.muxuechat.domain.model.MessageStatus
import com.muxuechat.domain.rp.RpStateBlockFormat

@Composable
fun MessageItem(
    message: ChatMessage,
    isGenerating: Boolean,
    canRegenerate: Boolean,
    canRetryRpOptions: Boolean,
    isRetryingRpOptions: Boolean,
    onCopy: (String) -> Unit,
    onRegenerate: () -> Unit,
    onRetryRpOptions: () -> Unit,
    onSendOption: (String) -> Unit,
    onEditOption: (String) -> Unit,
    onEditUserMessage: (ChatMessage) -> Unit,
    onEditAssistantMessage: (ChatMessage) -> Unit,
) {
    when (message.role) {
        ChatRole.USER -> UserMessage(
            message = message,
            editable = !isGenerating && message.status == MessageStatus.COMPLETED,
            onCopy = onCopy,
            onEditUserMessage = onEditUserMessage,
        )
        ChatRole.ASSISTANT -> AssistantMessage(
            message = message,
            isGenerating = isGenerating,
            canRegenerate = canRegenerate,
            canRetryRpOptions = canRetryRpOptions,
            isRetryingRpOptions = isRetryingRpOptions,
            onCopy = onCopy,
            onRegenerate = onRegenerate,
            onRetryRpOptions = onRetryRpOptions,
            onSendOption = onSendOption,
            onEditOption = onEditOption,
            onEditAssistantMessage = { onEditAssistantMessage(message) },
        )
        ChatRole.SYSTEM -> Unit
    }
}

/**
 * 用户消息气泡。单击不做任何事，长按弹出「复制 / 编辑并重发」：编辑会删掉后续回复，
 * 不能让滚动时的一次误触就把它打开。
 */
@Composable
private fun UserMessage(
    message: ChatMessage,
    editable: Boolean,
    onCopy: (String) -> Unit,
    onEditUserMessage: (ChatMessage) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val canCopy = message.content.isNotBlank()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 左侧固定留白：手机上长消息也保持气泡形态，和整宽的回复正文区分开。
            .padding(start = Spacing.Section * 2),
        horizontalArrangement = Arrangement.End,
    ) {
        val bubbleShape = com.muxuechat.presentation.theme.Corner.Bubble
        Box(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .clip(bubbleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .combinedClickable(
                    enabled = canCopy || editable,
                    onClick = {},
                    onLongClickLabel = "消息操作",
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuExpanded = true
                    },
                )
                .padding(horizontal = Spacing.Content, vertical = Spacing.Medium),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                // 普通聊天与 RP 的玩家消息共用这个气泡，图片在上、文字在下。
                MessageImageGrid(attachments = message.attachments)
                // 纯图片消息（D6）不显示空文本块。
                if (message.content.isNotBlank() || message.attachments.isEmpty()) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                if (canCopy) {
                    DropdownMenuItem(
                        text = { Text("复制") },
                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onCopy(message.content)
                        },
                    )
                }
                if (editable) {
                    DropdownMenuItem(
                        text = { Text("编辑并重发") },
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onEditUserMessage(message)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantMessage(
    message: ChatMessage,
    isGenerating: Boolean,
    canRegenerate: Boolean,
    canRetryRpOptions: Boolean,
    isRetryingRpOptions: Boolean,
    onCopy: (String) -> Unit,
    onRegenerate: () -> Unit,
    onRetryRpOptions: () -> Unit,
    onSendOption: (String) -> Unit,
    onEditOption: (String) -> Unit,
    onEditAssistantMessage: () -> Unit,
) {
    val streaming = message.status == MessageStatus.STREAMING || message.status == MessageStatus.PENDING
    // RP 状态块在回复完成时才从正文剥离；流式期间和被中途停止的回复里，显示层先把它藏掉。
    val content = remember(message.content, streaming) {
        RpStateBlockFormat.stripForDisplay(message.content, isStreaming = streaming)
    }
    val metadata = message.rpMetadata
    val innerThought = metadata?.innerThought?.takeIf { it.isNotBlank() }
    val options = metadata?.options?.filter { it.isNotBlank() }.orEmpty()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.Small),
    ) {
        if (!message.reasoningContent.isNullOrBlank()) {
            ReasoningSection(
                reasoning = message.reasoningContent,
                messageKey = message.id,
            )
        }
        if (content.isNotBlank()) {
            SelectionContainer {
                MarkdownText(
                    content = content,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else if (streaming) {
            TypingIndicator(modifier = Modifier.padding(vertical = 4.dp))
        }
        if (streaming && content.isNotBlank()) {
            TypingIndicator(modifier = Modifier.padding(top = 2.dp))
        }
        if (innerThought != null) {
            InnerThoughtBlock(text = innerThought)
        }
        if (options.isNotEmpty()) {
            OptionsBlock(
                options = options,
                enabled = !isGenerating,
                onSendOption = onSendOption,
                onEditOption = onEditOption,
            )
        }
        if (message.status == MessageStatus.FAILED && !message.errorMessage.isNullOrBlank()) {
            ExpandableNotice(
                text = "生成失败：${message.errorMessage}",
                color = MaterialTheme.colorScheme.error,
            )
        } else if (message.status == MessageStatus.COMPLETED && !message.errorMessage.isNullOrBlank()) {
            // COMPLETED 上的 errorMessage 是历史派生状态失效/状态栏未更新等中性提示，
            // 不能套用红色“生成失败”，但也不能静默隐藏。
            ExpandableNotice(
                text = "提示：${message.errorMessage}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (message.status == MessageStatus.CANCELLED) {
            Text(
                text = "已停止生成",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val interrupted = message.status == MessageStatus.FAILED || message.status == MessageStatus.CANCELLED
        if (!streaming && canRegenerate && interrupted) {
            TextButton(onClick = onRegenerate, enabled = !isGenerating) { Text("重试这条回复") }
        }
        if (!streaming && !isGenerating && content.isNotBlank()) {
            MessageActionsRow(
                onCopy = { onCopy(content) },
                onEdit = onEditAssistantMessage,
                // 中断的回复上方已有带文字的「重试这条回复」，这里不再放第二个重试入口。
                onRegenerate = if (canRegenerate && !interrupted) onRegenerate else null,
                onRetryRpOptions = if (canRetryRpOptions) onRetryRpOptions else null,
                isRetryingRpOptions = isRetryingRpOptions,
            )
        }
    }
}

/** 错误与提示默认三行，被截断时点一下展开全文（文案已在仓库层清理过，不含密钥或上游原文）。 */
@Composable
private fun ExpandableNotice(text: String, color: Color) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflowing by remember(text) { mutableStateOf(false) }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) overflowing = it.hasVisualOverflow },
        modifier = if (overflowing || expanded) {
            Modifier.clickable(onClickLabel = if (expanded) "收起" else "展开全文") { expanded = !expanded }
        } else {
            Modifier
        },
    )
}

@Composable
private fun InnerThoughtBlock(text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = "内心",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun OptionsBlock(
    options: List<String>,
    enabled: Boolean,
    onSendOption: (String) -> Unit,
    onEditOption: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "剧情推进建议",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        options.forEach { option ->
            OptionRow(
                text = option,
                enabled = enabled,
                onSend = { onSendOption(option) },
                onEdit = { onEditOption(option) },
            )
        }
    }
}

@Composable
private fun OptionRow(
    text: String,
    enabled: Boolean,
    onSend: () -> Unit,
    onEdit: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(12.dp),
            ),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 44.dp)
                .clickable(enabled = enabled, onClick = onSend)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onEdit,
            enabled = enabled,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Edit,
                contentDescription = "编辑此建议",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun MessageActionsRow(
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onRegenerate: (() -> Unit)?,
    onRetryRpOptions: (() -> Unit)?,
    isRetryingRpOptions: Boolean,
) {
    // 图标按钮自带内边距，整行左移同样的量，让第一个图标与正文左缘对齐。
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.offset(x = -Spacing.Medium),
    ) {
        ActionIcon(Icons.Outlined.ContentCopy, "复制", onClick = onCopy)
        ActionIcon(Icons.Outlined.Edit, "编辑正文", onClick = onEdit)
        onRegenerate?.let { ActionIcon(Icons.Outlined.Refresh, "重新生成", onClick = it) }
        onRetryRpOptions?.let {
            ActionPill(
                icon = Icons.Outlined.Lightbulb,
                label = if (isRetryingRpOptions) "建议补写中" else "重试建议",
                enabled = !isRetryingRpOptions,
                onClick = it,
            )
        }
    }
}

@Composable
private fun ActionIcon(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(MinIconTouchTarget)) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ActionPill(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        val contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        }
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}
