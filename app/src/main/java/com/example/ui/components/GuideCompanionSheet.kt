package com.example.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.Affirmation
import com.example.guide.GuideMessage
import com.example.guide.GuideUiState
import com.example.guide.StruggleTrigger
import com.example.ui.theme.LocalSacredColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GuideCompanionSheet(
    uiState: GuideUiState,
    todayAffirmation: Affirmation?,
    onSelectTrigger: (StruggleTrigger) -> Unit,
    onSendMessage: (String) -> Unit,
    onClearConversation: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sacredColors = LocalSacredColors.current
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size, uiState.streamingText.length) {
        val total = uiState.messages.size + if (uiState.isGenerating || uiState.streamingText.isNotEmpty()) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = sacredColors.dawnGoldContainer,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = sacredColors.dawnGold,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.guide_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.guide_subtitle),
                            style = MaterialTheme.typography.labelMedium,
                            color = sacredColors.subtleText
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (uiState.messages.isNotEmpty()) {
                        IconButton(
                            onClick = onClearConversation,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("guide_reset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Start new reflection with The Guide",
                                tint = sacredColors.subtleText
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("guide_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close The Guide",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = sacredColors.hairline)

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("guide_messages_list"),
                contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "guide_welcome_and_triggers") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = sacredColors.warmCard,
                            border = BorderStroke(1.dp, sacredColors.hairline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.guide_welcome_heading),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = stringResource(R.string.guide_welcome_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (todayAffirmation != null) {
                                    Text(
                                        text = "Anchored in Day ${todayAffirmation.dayNumber}: ${todayAffirmation.title}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = sacredColors.dawnGold,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.guide_triggers_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = sacredColors.subtleText
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StruggleTrigger.entries.forEach { trigger ->
                                FilterChip(
                                    selected = false,
                                    enabled = !uiState.isGenerating,
                                    onClick = { onSelectTrigger(trigger) },
                                    label = {
                                        Text(
                                            text = trigger.label,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = MaterialTheme.colorScheme.surface,
                                        labelColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.testTag("guide_trigger_${trigger.name.lowercase()}")
                                )
                            }
                        }
                    }
                }

                items(uiState.messages, key = { it.id }) { msg ->
                    GuideMessageBubble(
                        message = msg,
                        onCall988 = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:988"))
                                )
                            }
                        },
                        onText988 = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:988"))
                                )
                            }
                        }
                    )
                }

                if (uiState.isGenerating) {
                    item(key = "guide_streaming_bubble") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, sacredColors.dawnGold.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = sacredColors.dawnGold
                                    )
                                    Text(
                                        text = if (uiState.streamingText.isBlank()) {
                                            "The Guide is listening and reflecting…"
                                        } else {
                                            "The Guide"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = sacredColors.dawnGold,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (uiState.streamingText.isNotBlank()) {
                                    Text(
                                        text = formatGuideBoldMarkdown(uiState.streamingText),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }

                if (uiState.errorMessage != null) {
                    item(key = "guide_error_card") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("guide_error_card")
                        ) {
                            Text(
                                text = uiState.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = sacredColors.hairline)
            Spacer(modifier = Modifier.height(10.dp))

            // Input bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.guide_input_placeholder),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    maxLines = 4,
                    enabled = !uiState.isGenerating,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("guide_message_input")
                )

                FilledIconButton(
                    onClick = {
                        val toSend = draft.trim()
                        if (toSend.isNotEmpty()) {
                            draft = ""
                            onSendMessage(toSend)
                        }
                    },
                    enabled = draft.isNotBlank() && !uiState.isGenerating,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("guide_send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Send message to The Guide"
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.guide_disclaimer_footer),
                style = MaterialTheme.typography.labelSmall,
                color = sacredColors.subtleText
            )
        }
    }
}

@Composable
private fun GuideMessageBubble(
    message: GuideMessage,
    onCall988: () -> Unit,
    onText988: () -> Unit
) {
    val sacredColors = LocalSacredColors.current
    val containerColor = when {
        message.isCrisisAlert -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
        message.fromGuide -> MaterialTheme.colorScheme.surface
        else -> sacredColors.sageContainer
    }
    val borderColor = when {
        message.isCrisisAlert -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
        message.fromGuide -> sacredColors.hairline
        else -> sacredColors.sage.copy(alpha = 0.45f)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = when {
                    message.isCrisisAlert -> "IMMEDIATE CARE & SAFETY"
                    message.fromGuide -> "The Guide · Sacred S.T.E.P."
                    else -> "You"
                },
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    message.isCrisisAlert -> MaterialTheme.colorScheme.error
                    message.fromGuide -> sacredColors.dawnGold
                    else -> MaterialTheme.colorScheme.primary
                },
                fontWeight = FontWeight.SemiBold
            )

            Text(
                text = formatGuideBoldMarkdown(message.text),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (message.isCrisisAlert) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onCall988,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("guide_crisis_call_988")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Call,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Call 988")
                    }
                    OutlinedButton(
                        onClick = onText988,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("guide_crisis_text_988")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sms,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Text 988", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

private fun formatGuideBoldMarkdown(raw: String): AnnotatedString {
    return buildAnnotatedString {
        var idx = 0
        while (idx < raw.length) {
            val startBold = raw.indexOf("**", idx)
            if (startBold == -1) {
                append(raw.substring(idx))
                break
            }
            val endBold = raw.indexOf("**", startBold + 2)
            if (endBold == -1) {
                append(raw.substring(idx))
                break
            }
            if (startBold > idx) {
                append(raw.substring(idx, startBold))
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                append(raw.substring(startBold + 2, endBold))
            }
            idx = endBold + 2
        }
    }
}
