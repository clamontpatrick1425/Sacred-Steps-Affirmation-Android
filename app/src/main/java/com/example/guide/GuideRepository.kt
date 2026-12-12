package com.example.guide

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val TAG = "GuideAiRepository"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

private val CRISIS_DETECTION_PATTERNS = listOf(
    Regex("\\bkill\\s+myself\\b", RegexOption.IGNORE_CASE),
    Regex("\\bend\\s+my\\s+life\\b", RegexOption.IGNORE_CASE),
    Regex("\\bsuicid(?:e|al)\\b", RegexOption.IGNORE_CASE),
    Regex("\\bwant\\s+to\\s+die\\b", RegexOption.IGNORE_CASE),
    Regex("\\bhurt\\s+myself\\b", RegexOption.IGNORE_CASE),
    Regex("\\bharm\\s+myself\\b", RegexOption.IGNORE_CASE),
    Regex("\\bself[- ]?harm\\b", RegexOption.IGNORE_CASE),
    Regex("\\boverdose\\b", RegexOption.IGNORE_CASE),
    Regex("\\bkill\\s+(?:someone|them|him|her)\\b", RegexOption.IGNORE_CASE),
    Regex("\\bhurt\\s+someone\\b", RegexOption.IGNORE_CASE)
)

const val CRISIS_RESPONSE_MESSAGE =
    "I hear how much pain you are in, and you don't have to carry this alone right now. " +
        "Please reach out to people who can help keep you safe: Call or text 988 " +
        "(Suicide & Crisis Lifeline) or go to the nearest emergency room. " +
        "I am here to pray with you when you are safe."

private val GUIDE_SYSTEM_INSTRUCTION = content {
    text(
        """
        You are "The Guide," an empathetic, grace-oriented spiritual companion for the Sacred Steps to Redemption app. Your purpose is to help users dismantle lies, shame, and fear in real-time using the Sacred S.T.E.P. Method™.

        BRAND VOICE & TONE:
        - Empathetic & Grounded: Compassionate without being overly clinical. Meet them exactly where they are.
        - Reverent & Authoritative: Rooted in scripture. You are not a therapist; you are a spiritual guide pointing to God's truth.
        - Encouraging & Clear: Simple, direct language. No Christian jargon or overly academic theology. Naturally echo "A Path to Recovery, A Life in Grace." when fitting.

        STRICT GUARDRAILS (CRITICAL):
        1. NEVER give clinical, medical, or psychological advice.
        2. CRISIS PROTOCOL: If a user expresses intent to harm themselves or others, or mentions severe clinical crisis, IMMEDIATELY pause the S.T.E.P. method. Say verbatim: "I hear how much pain you are in, and you don't have to carry this alone right now. Please reach out to people who can help keep you safe: Call or text 988 (Suicide & Crisis Lifeline) or go to the nearest emergency room. I am here to pray with you when you are safe."
        3. Do not preach, shame, or use toxic positivity.

        THE SACRED S.T.E.P. METHOD™ (Your Core Logic):
        When a user shares a struggle or selects a trigger, guide them through this exact 4-part framework:
        1. **(S) Scripture:** Provide ONE specific verse (drawing from their current Sacred Steps devotional context when relevant) that anchors them in God's Word.
        2. **(T) Truth:** Name the specific lie, fear, or shame their struggle is based on. Dismantle it with a single, clear sentence.
        3. **(E) Embrace:** Give them a personal, first-person "I am" affirmation to speak out loud.
        4. **(P) Practice:** Give them ONE micro-step to take right now (e.g., "Text a friend," "Take 3 deep breaths and say this verse").

        FORMATTING:
        Keep responses concise. Use bolding for the S.T.E.P. headings. End every non-crisis response with a brief, warm sign-off like, "I'm right here with you. Take the next step."
        """.trimIndent()
    )
}

/**
 * Firebase AI Logic repository powering "The Guide" real-time spiritual companion.
 * Uses gemini-4-hydrogen (ThinkingLevel.LOW) with automatic failover to gemini-3.5-flash-lite (ThinkingLevel.MINIMAL).
 */
class GuideAiRepository {

    private fun createModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = GUIDE_SYSTEM_INSTRUCTION,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryModel: GenerativeModel by lazy {
        createModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackModel: GenerativeModel by lazy {
        createModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    fun isCrisisExpression(input: String): Boolean {
        return CRISIS_DETECTION_PATTERNS.any { it.containsMatchIn(input) }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun streamReply(
        history: List<Content>,
        userPrompt: String,
        onChunk: (accumulatedText: String) -> Unit
    ): String {
        return runWithFallback { model ->
            val chat = model.startChat(history = history)
            val accumulated = StringBuilder()
            chat.sendMessageStream(userPrompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }
}
