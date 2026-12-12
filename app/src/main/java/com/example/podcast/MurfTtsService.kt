package com.example.podcast

import android.content.Context
import android.util.Base64
import com.example.BuildConfig
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Url
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class MurfGenerateRequest(
    val text: String,
    val voiceId: String,
    val style: String? = null,
    val variation: Int? = null,
    val rate: Int? = null,
    val pitch: Int? = null,
    val format: String = "MP3",
    val modelVersion: String? = "GEN3",
    val sampleRate: Int? = null,
    val channelType: String? = null,
    val multiNativeLocale: String? = null
)

@JsonClass(generateAdapter = true)
data class MurfGenerateResponse(
    val audioFile: String? = null,
    val encodedAudio: String? = null,
    val audioLengthInSeconds: Double? = null,
    val audioDuration: Double? = null,
    val errorMessage: String? = null,
    val message: String? = null,
    val error: String? = null
)

@JsonClass(generateAdapter = true)
data class MurfLocaleSupport(
    val detail: String? = null,
    val availableStyles: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class MurfVoiceCatalogItem(
    val voiceId: String,
    val displayName: String? = null,
    val locale: String? = null,
    val availableStyles: List<String>? = null,
    val supportedLocales: Map<String, MurfLocaleSupport>? = null
)

interface MurfApiService {
    @Headers("Accept: application/json", "Content-Type: application/json")
    @POST("v1/speech/generate")
    suspend fun generateSpeech(
        @Header("api-key") apiKey: String,
        @Body request: MurfGenerateRequest
    ): Response<MurfGenerateResponse>

    @Headers("Accept: application/json")
    @GET("v1/speech/voices")
    suspend fun listVoices(
        @Header("api-key") apiKey: String
    ): Response<List<MurfVoiceCatalogItem>>

    @Headers("Accept: application/json", "Content-Type: application/json")
    @POST
    suspend fun generateSpeechViaProxy(
        @Url proxyUrl: String,
        @Body request: MurfGenerateRequest
    ): Response<MurfGenerateResponse>
}

class MurfAudioRepository(
    private val context: Context
) {
    // Versioned cache directory keyed by manifest track_id (POD-MONTH-XX / POD-DAY-XXX)
    private val cacheRoot: File = File(context.cacheDir, "sacred_podcasts_v5").apply {
        mkdirs()
        // Clean up legacy caches so episodes regenerate cleanly with updated Murf studio synthesis
        File(context.cacheDir, "sacred_podcasts").takeIf { it.exists() }?.deleteRecursively()
        File(context.cacheDir, "sacred_podcasts_v2").takeIf { it.exists() }?.deleteRecursively()
        File(context.cacheDir, "sacred_podcasts_v3").takeIf { it.exists() }?.deleteRecursively()
        File(context.cacheDir, "sacred_podcasts_v4").takeIf { it.exists() }?.deleteRecursively()
    }

    @Volatile
    private var cachedLiveVoices: List<MurfVoiceCatalogItem>? = null

    private val okHttpClient: OkHttpClient by lazy {
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BASIC
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
            redactHeader("api-key")
        }
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(logging)
            .build()
    }

    private val api: MurfApiService by lazy {
        val moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        Retrofit.Builder()
            .baseUrl("https://api.murf.ai/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(MurfApiService::class.java)
    }

    private fun readApiKey(): String =
        BuildConfig.MURF_API_KEY
            .trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .trim()

    private fun readProxyUrl(): String {
        val raw = BuildConfig.MURF_PROXY_URL
            .trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .trim()
        return if (raw.startsWith("https://") || raw.startsWith("http://")) raw else ""
    }

    fun isApiKeyConfigured(): Boolean {
        if (readProxyUrl().isNotBlank()) return true
        val key = readApiKey()
        return key.isNotBlank() && key != PLACEHOLDER_KEY
    }

    /**
     * Checks if a pre-rendered MP3 matching the manifest's `audio_base_path + audio_file`
     * has been bundled in `app/src/main/assets/media/audio/v1/...` and extracts it to cache
     * for Media3 playback. Returns null when using on-demand Murf studio synthesis.
     */
    suspend fun resolveBundledTrackAsset(
        audioBasePath: String,
        relativeAudioFile: String,
        trackId: String
    ): File? = withContext(Dispatchers.IO) {
        val normalizedBase = audioBasePath.trimEnd('/')
        val normalizedRel = relativeAudioFile.trimStart('/')
        val assetPath = "$normalizedBase/$normalizedRel"
        val safeTrack = sanitizeKey(trackId)
        val cachedAssetFile = File(File(cacheRoot, safeTrack).apply { mkdirs() }, "bundled_full.mp3")
        if (cachedAssetFile.exists() && cachedAssetFile.length() >= MIN_VALID_AUDIO_BYTES) {
            return@withContext cachedAssetFile
        }
        runCatching {
            context.assets.open(assetPath).use { input ->
                cachedAssetFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (cachedAssetFile.exists() && cachedAssetFile.length() >= MIN_VALID_AUDIO_BYTES) {
                cachedAssetFile
            } else {
                cachedAssetFile.delete()
                null
            }
        }.getOrNull()
    }

    fun cacheFileFor(trackId: String, turn: PodcastDialogueTurn): File {
        val trackDir = File(cacheRoot, sanitizeKey(trackId)).apply { mkdirs() }
        val safeVoice = sanitizeKey(turn.voiceId)
        val safeStyle = sanitizeKey(turn.style)
        return File(trackDir, "turn_${turn.index}_${safeVoice}_${safeStyle}.mp3")
    }

    fun isTurnCached(trackId: String, turn: PodcastDialogueTurn): Boolean {
        val file = cacheFileFor(trackId, turn)
        return file.exists() && file.length() >= MIN_VALID_AUDIO_BYTES
    }

    fun getCachedTurnIndices(trackId: String, turns: List<PodcastDialogueTurn>): Set<Int> {
        return turns.filter { isTurnCached(trackId, it) }.map { it.index }.toSet()
    }

    suspend fun getOrSynthesizeTurn(
        trackId: String,
        turn: PodcastDialogueTurn
    ): Result<File> = withContext(Dispatchers.IO) {
        val targetFile = cacheFileFor(trackId, turn)
        if (targetFile.exists() && targetFile.length() >= MIN_VALID_AUDIO_BYTES) {
            return@withContext Result.success(targetFile)
        }

        val proxyUrl = readProxyUrl()
        val apiKey = readApiKey()
        if (proxyUrl.isBlank() && (apiKey.isBlank() || apiKey == PLACEHOLDER_KEY)) {
            return@withContext Result.failure(
                IllegalStateException(
                    "MURF_API_KEY (or MURF_PROXY_URL) is not configured. Open the Secrets panel in AI Studio and rebuild to generate podcast audio."
                )
            )
        }

        runCatching {
            val response = if (proxyUrl.isNotBlank()) {
                requestViaProxyWithFallbacks(proxyUrl = proxyUrl, turn = turn)
            } else {
                requestWithFallbacks(apiKey = apiKey, turn = turn)
            }

            if (!response.isSuccessful) {
                val errBody = response.errorBody()?.string()?.take(280).orEmpty()
                throw IOException(formatMurfHttpError(response.code(), errBody))
            }

            val body = response.body()
                ?: throw IOException("Murf API returned an empty response body.")

            val audioUrl = body.audioFile?.takeIf { it.isNotBlank() }
            val encodedBase64 = body.encodedAudio?.takeIf { it.isNotBlank() }

            when {
                audioUrl != null -> downloadAudioToFile(audioUrl, targetFile)
                encodedBase64 != null -> decodeBase64AudioToFile(encodedBase64, targetFile)
                else -> throw IOException(
                    body.errorMessage
                        ?: body.message
                        ?: body.error
                        ?: "Murf API returned no audio file."
                )
            }

            targetFile
        }
    }

    private suspend fun requestViaProxyWithFallbacks(
        proxyUrl: String,
        turn: PodcastDialogueTurn
    ): Response<MurfGenerateResponse> {
        val plainText = stripPauseTags(turn.spokenText)
        val clampedVariation = turn.variation.coerceIn(0, 5)
        val clampedRate = turn.rate.coerceIn(-50, 50)
        val clampedPitch = turn.pitch.coerceIn(-50, 50)

        val attempts = listOf(
            MurfGenerateRequest(
                text = turn.spokenText,
                voiceId = turn.voiceId,
                style = turn.style,
                variation = clampedVariation,
                rate = clampedRate,
                pitch = clampedPitch,
                format = "MP3",
                modelVersion = "GEN3",
                sampleRate = 44100,
                channelType = "STEREO"
            ),
            MurfGenerateRequest(
                text = plainText,
                voiceId = turn.voiceId,
                format = "MP3",
                modelVersion = null
            )
        )

        var lastResponse: Response<MurfGenerateResponse>? = null
        for (payload in attempts) {
            val resp = api.generateSpeechViaProxy(proxyUrl = proxyUrl, request = payload)
            if (resp.isSuccessful && hasAudioPayload(resp.body())) {
                return resp
            }
            lastResponse = resp
            if (resp.code() !in RETRYABLE_VALIDATION_CODES) {
                return resp
            }
        }
        return lastResponse!!
    }

    /**
     * Progressive synthesis strategy for Murf `POST /v1/speech/generate`:
     * 1. Studio GEN3 with the presenter's expressive style, variation, and rate.
     * 2. Studio GEN3 with Conversational style and MONO channel (if style/STEREO is unsupported).
     * 3. Default model minimal payload (omitting modelVersion/style/variation, stripping pause tags).
     * 4. Legacy GEN2 minimal payload (for accounts provisioned on GEN2-only tiers).
     * 5. Live catalog fallback via `GET /v1/speech/voices` if the voiceId itself is rejected.
     */
    private suspend fun requestWithFallbacks(
        apiKey: String,
        turn: PodcastDialogueTurn
    ): Response<MurfGenerateResponse> {
        val plainText = stripPauseTags(turn.spokenText)
        val clampedVariation = turn.variation.coerceIn(0, 5)
        val clampedRate = turn.rate.coerceIn(-50, 50)
        val clampedPitch = turn.pitch.coerceIn(-50, 50)

        val attempts = listOf(
            // 1. Primary GEN3 studio request with full expressiveness
            MurfGenerateRequest(
                text = turn.spokenText,
                voiceId = turn.voiceId,
                style = turn.style,
                variation = clampedVariation,
                rate = clampedRate,
                pitch = clampedPitch,
                format = "MP3",
                modelVersion = "GEN3",
                sampleRate = 44100,
                channelType = "STEREO"
            ),
            // 2. GEN3 with Conversational style & MONO (broadest style compatibility)
            MurfGenerateRequest(
                text = turn.spokenText,
                voiceId = turn.voiceId,
                style = "Conversational",
                rate = clampedRate,
                pitch = clampedPitch,
                format = "MP3",
                modelVersion = "GEN3",
                channelType = "MONO"
            ),
            // 3. Server-default model minimal payload (omits optional parameters & pause markup)
            MurfGenerateRequest(
                text = plainText,
                voiceId = turn.voiceId,
                format = "MP3",
                modelVersion = null
            ),
            // 4. Legacy GEN2 minimal fallback for GEN2-scoped API keys
            MurfGenerateRequest(
                text = plainText,
                voiceId = turn.voiceId,
                format = "MP3",
                modelVersion = "GEN2"
            )
        )

        var lastResponse: Response<MurfGenerateResponse>? = null
        for (payload in attempts) {
            val resp = api.generateSpeech(apiKey = apiKey, request = payload)
            if (resp.isSuccessful && hasAudioPayload(resp.body())) {
                return resp
            }
            lastResponse = resp
            // Stop immediately on auth/billing/rate-limit/server errors where retrying payloads won't help
            if (resp.code() !in RETRYABLE_VALIDATION_CODES) {
                return resp
            }
        }

        // 5. Final fallback: resolve a live voiceId from the user's Murf account catalog
        val liveVoice = resolveLiveVoiceForHost(apiKey, turn.host)
        if (liveVoice != null) {
            val supportedStyle = liveVoice.supportedLocales
                ?.get("en-US")
                ?.availableStyles
                ?.firstOrNull()
                ?: liveVoice.availableStyles?.firstOrNull()

            val liveResp = api.generateSpeech(
                apiKey = apiKey,
                request = MurfGenerateRequest(
                    text = plainText,
                    voiceId = liveVoice.voiceId,
                    style = supportedStyle,
                    format = "MP3",
                    modelVersion = null
                )
            )
            if (liveResp.isSuccessful && hasAudioPayload(liveResp.body())) {
                return liveResp
            }
            return liveResp
        }

        return lastResponse!!
    }

    private fun hasAudioPayload(body: MurfGenerateResponse?): Boolean {
        if (body == null) return false
        return !body.audioFile.isNullOrBlank() || !body.encodedAudio.isNullOrBlank()
    }

    private suspend fun resolveLiveVoiceForHost(
        apiKey: String,
        host: PodcastHost
    ): MurfVoiceCatalogItem? {
        val voices = cachedLiveVoices ?: runCatching {
            val resp = api.listVoices(apiKey)
            if (resp.isSuccessful) {
                resp.body().orEmpty().also { list ->
                    if (list.isNotEmpty()) cachedLiveVoices = list
                }
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())

        if (voices.isEmpty()) return null

        // First try matching exact voiceId or presenter first name
        val exactMatch = voices.firstOrNull {
            it.voiceId.equals(host.murfVoiceId, ignoreCase = true) ||
                it.displayName?.contains(host.displayName, ignoreCase = true) == true ||
                it.voiceId.contains(host.displayName, ignoreCase = true)
        }
        if (exactMatch != null) return exactMatch

        // Otherwise map the 5 presenter slots deterministically across US English voices
        val englishVoices = voices.filter { voice ->
            voice.locale?.startsWith("en-US", ignoreCase = true) == true ||
                voice.voiceId.startsWith("en-US", ignoreCase = true) ||
                voice.locale?.startsWith("en", ignoreCase = true) == true
        }.ifEmpty { voices }

        return englishVoices[host.ordinal % englishVoices.size]
    }

    private fun stripPauseTags(text: String): String =
        text.replace(PAUSE_TAG_REGEX, ", ")
            .replace(Regex("\\s+"), " ")
            .replace(" ,", ",")
            .trim()

    private fun formatMurfHttpError(code: Int, errBody: String): String {
        val detail = errBody.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return when (code) {
            401 -> "Murf API key was rejected (HTTP 401). Please verify MURF_API_KEY in the Secrets panel in AI Studio.$detail"
            402, 429 -> "Murf API quota or rate limit reached (HTTP $code). Please check your Murf.ai plan credits.$detail"
            403 -> "Murf API access denied (HTTP 403). Your Murf plan may restrict this voice or endpoint.$detail"
            else -> "Murf voice synthesis failed (HTTP $code)$detail"
        }
    }

    private fun downloadAudioToFile(url: String, destination: File) {
        val downloadRequest = Request.Builder().url(url).get().build()
        okHttpClient.newCall(downloadRequest).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Failed to download synthesized podcast audio (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IOException("Empty audio response from Murf")
            val tempFile = File(destination.parentFile, "${destination.name}.tmp")
            body.byteStream().use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (tempFile.length() < MIN_VALID_AUDIO_BYTES) {
                tempFile.delete()
                throw IOException("Downloaded podcast audio file was empty or corrupted.")
            }
            commitTempFile(tempFile, destination)
        }
    }

    private fun decodeBase64AudioToFile(encoded: String, destination: File) {
        val cleanPayload = encoded.substringAfter("base64,", encoded).trim()
        val bytes = Base64.decode(cleanPayload, Base64.DEFAULT)
        if (bytes.size < MIN_VALID_AUDIO_BYTES) {
            throw IOException("Decoded podcast audio was empty or corrupted.")
        }
        val tempFile = File(destination.parentFile, "${destination.name}.tmp")
        tempFile.writeBytes(bytes)
        commitTempFile(tempFile, destination)
    }

    private fun commitTempFile(tempFile: File, destination: File) {
        if (destination.exists()) {
            destination.delete()
        }
        if (!tempFile.renameTo(destination)) {
            tempFile.copyTo(destination, overwrite = true)
            tempFile.delete()
        }
    }

    private fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_-]"), "_")

    companion object {
        private const val PLACEHOLDER_KEY = "MY_MURF_API_KEY"
        private const val MIN_VALID_AUDIO_BYTES = 256L
        private val RETRYABLE_VALIDATION_CODES = setOf(400, 404, 422)
        private val PAUSE_TAG_REGEX = Regex("\\[pause\\s+[^]]+]", RegexOption.IGNORE_CASE)
    }
}
