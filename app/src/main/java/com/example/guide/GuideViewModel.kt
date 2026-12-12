package com.example.guide

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Affirmation
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "GuideViewModel"

enum class StruggleTrigger(val label: String, val promptText: String) {
    SHAME("Shame", "I'm feeling weighed down by shame about my past right now."),
    FEAR("Fear", "Fear and anxiety about the future are crowding out my peace."),
    CRAVING("Craving", "I'm experiencing a strong craving and need steady ground right now."),
    OVERWHELM("Overwhelm", "Everything feels too heavy and overwhelming today."),
    ISOLATION("Isolation", "I feel alone and tempted to pull away from everyone."),
    RELAPSE_GUILT("Relapse Guilt", "I stumbled and the guilt is telling me I've ruined everything.")
}

data class GuideMessage(
    val id: Long,
    val fromGuide: Boolean,
    val text: String,
    val isCrisisAlert: Boolean = false
)

data class GuideUiState(
    val messages: List<GuideMessage> = emptyList(),
    val streamingText: String = "",
    val isGenerating: Boolean = false,
    val isCrisisActive: Boolean = false,
    val errorMessage: String? = null
)

class GuideViewModel(
    private val repository: GuideAiRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(GuideUiState())
    val uiState: StateFlow<GuideUiState> = _uiState.asStateFlow()

    private val chatHistory = mutableListOf<Content>()
    private var nextMessageId = 1L

    fun sendTrigger(trigger: StruggleTrigger, todayContext: Affirmation?) {
        sendUserMessage(rawMessage = trigger.promptText, todayContext = todayContext)
    }

    fun sendUserMessage(rawMessage: String, todayContext: Affirmation?) {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty() || _uiState.value.isGenerating) return

        val userMsg = GuideMessage(
            id = nextMessageId++,
            fromGuide = false,
            text = trimmed
        )

        // Immediate client-side crisis safety protocol (also enforced in system instruction)
        if (repository.isCrisisExpression(trimmed)) {
            val crisisMsg = GuideMessage(
                id = nextMessageId++,
                fromGuide = true,
                text = CRISIS_RESPONSE_MESSAGE,
                isCrisisAlert = true
            )
            _uiState.update {
                it.copy(
                    messages = it.messages + userMsg + crisisMsg,
                    streamingText = "",
                    isGenerating = false,
                    isCrisisActive = true,
                    errorMessage = null
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                messages = it.messages + userMsg,
                streamingText = "",
                isGenerating = true,
                errorMessage = null
            )
        }

        val promptWithContext = if (todayContext != null && chatHistory.isEmpty()) {
            buildString {
                appendLine("User's current Sacred Steps devotional context:")
                appendLine("Day ${todayContext.dayNumber}: ${todayContext.title}")
                appendLine("Scripture from book: ${todayContext.scripture}")
                appendLine("Book Truth: ${todayContext.truthReframe}")
                appendLine("Book Affirmation: ${todayContext.affirmationText}")
                appendLine()
                append("User says: $trimmed")
            }
        } else {
            trimmed
        }

        viewModelScope.launch {
            try {
                val replyText = repository.streamReply(
                    history = chatHistory.toList(),
                    userPrompt = promptWithContext,
                    onChunk = { accumulated ->
                        _uiState.update { it.copy(streamingText = accumulated) }
                    }
                )

                if (replyText.isNotBlank()) {
                    val detectedCrisisInReply = replyText.contains("988", ignoreCase = true) &&
                        replyText.contains("nearest emergency room", ignoreCase = true)
                    chatHistory.add(content("user") { text(promptWithContext) })
                    chatHistory.add(content("model") { text(replyText) })

                    val guideMsg = GuideMessage(
                        id = nextMessageId++,
                        fromGuide = true,
                        text = replyText,
                        isCrisisAlert = detectedCrisisInReply
                    )
                    _uiState.update {
                        it.copy(
                            messages = it.messages + guideMsg,
                            streamingText = "",
                            isGenerating = false,
                            isCrisisActive = it.isCrisisActive || detectedCrisisInReply,
                            errorMessage = null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            streamingText = "",
                            isGenerating = false,
                            errorMessage = "The Guide returned an empty response. Please try again."
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Guide response timed out after fallback attempt", e)
                _uiState.update {
                    it.copy(
                        streamingText = "",
                        isGenerating = false,
                        errorMessage = "Connection timed out. Please take a slow breath and try again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Firebase AI Guide generation failed", e)
                _uiState.update {
                    it.copy(
                        streamingText = "",
                        isGenerating = false,
                        errorMessage = e.localizedMessage ?: "Unable to reach The Guide right now."
                    )
                }
            }
        }
    }

    fun clearConversation() {
        chatHistory.clear()
        _uiState.value = GuideUiState()
    }

    companion object {
        fun provideFactory(repository: GuideAiRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return GuideViewModel(repository) as T
                }
            }
    }
}
