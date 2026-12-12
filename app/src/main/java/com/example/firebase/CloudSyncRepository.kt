package com.example.firebase

import android.content.Context
import androidx.annotation.Keep
import com.example.R
import com.example.domain.model.JournalEntry
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

@Keep
@IgnoreExtraProperties
data class CloudUserBackupProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val walkedDays: List<Long> = emptyList(),
    val bookmarkedDays: List<Long> = emptyList(),
    val listenedPodcastIds: List<String> = emptyList(),
    val lastHeartMood: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudDailyReflection(
    @DocumentId val id: String = "",
    val userId: String = "",
    val dayNumber: Long = 1L,
    val entryText: String = "",
    val heartMood: String = "",
    val entryTimestampMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudMonthlyJournalResponse(
    @DocumentId val id: String = "",
    val userId: String = "",
    val monthNumber: Long = 1L,
    val entryKey: String = "",
    val content: String = "",
    val entryUpdatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class CloudBackupSummary(
    val walkedDaysCount: Int,
    val dailyReflectionsCount: Int,
    val monthlyNotesCount: Int,
    val bookmarkedDaysCount: Int,
    val listenedPodcastsCount: Int
)

data class CloudRestorePayload(
    val walkedDays: Set<Int>,
    val bookmarkedDays: Set<Int>,
    val listenedPodcastIds: Set<String>,
    val lastHeartMood: String,
    val dailyReflections: List<CloudDailyReflection>,
    val monthlyResponses: List<CloudMonthlyJournalResponse>
)

/**
 * Private per-user Cloud Firestore backup & restore repository.
 * Strictly gated behind authenticated Google Sign-In and bound to R.string.firestore_database_id.
 */
class CloudSyncRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("Please sign in with Google before syncing your private sanctuary.")
        }
        return uid
    }

    suspend fun backupToCloud(
        walkedDays: Set<Int>,
        bookmarkedDays: Set<Int>,
        listenedPodcastIds: Set<String>,
        lastHeartMood: String,
        dailyEntries: List<JournalEntry>,
        monthlyResponses: Map<String, String>
    ): Result<CloudBackupSummary> {
        var currentPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val userDocRef = db.collection("users").document(uid)
            currentPath = userDocRef.path

            val safeWalked = walkedDays.filter { it in 1..365 }.sorted().take(365)
            val safeBookmarked = bookmarkedDays.filter { it in 1..365 }.sorted().take(365)
            val safeListened = listenedPodcastIds
                .map { it.trim() }
                .filter { it.isNotEmpty() && it.length <= 64 }
                .sorted()
                .take(400)
            val safeMood = lastHeartMood.trim().take(40)

            val existingUserDoc = userDocRef.get().await()
            if (existingUserDoc.exists()) {
                val updatePayload = mapOf(
                    "walkedDays" to safeWalked,
                    "bookmarkedDays" to safeBookmarked,
                    "listenedPodcastIds" to safeListened,
                    "lastHeartMood" to safeMood,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                userDocRef.update(updatePayload).await()
            } else {
                val createPayload = mapOf(
                    "userId" to uid,
                    "walkedDays" to safeWalked,
                    "bookmarkedDays" to safeBookmarked,
                    "listenedPodcastIds" to safeListened,
                    "lastHeartMood" to safeMood,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                userDocRef.set(createPayload).await()
            }

            // Sync daily reflections
            var syncedDaily = 0
            val reflectionsCol = userDocRef.collection("dailyReflections")
            for (entry in dailyEntries) {
                val cleanedText = entry.entryText.trim().take(10_000)
                if (cleanedText.isEmpty() || entry.dayNumber !in 1..365) continue
                val docId = dailyReflectionDocId(entry.dayNumber, entry.timestamp)
                val ref = reflectionsCol.document(docId)
                currentPath = ref.path
                val existingDoc = ref.get().await()
                if (existingDoc.exists()) {
                    ref.update(
                        mapOf(
                            "entryText" to cleanedText,
                            "heartMood" to entry.heartMood.trim().take(40),
                            "entryTimestampMs" to entry.timestamp.coerceAtLeast(0L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } else {
                    ref.set(
                        mapOf(
                            "userId" to uid,
                            "dayNumber" to entry.dayNumber,
                            "entryText" to cleanedText,
                            "heartMood" to entry.heartMood.trim().take(40),
                            "entryTimestampMs" to entry.timestamp.coerceAtLeast(0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                syncedDaily++
            }

            // Sync 12 Monthly Transformation Journal responses
            var syncedMonthly = 0
            val monthlyCol = userDocRef.collection("monthlyJournals")
            val nowMs = System.currentTimeMillis()
            for ((compositeKey, rawContent) in monthlyResponses) {
                val cleanedContent = rawContent.trim().take(10_000)
                if (cleanedContent.isEmpty()) continue
                val parts = compositeKey.split(":", limit = 2)
                if (parts.size != 2) continue
                val monthNumber = parts[0].toIntOrNull() ?: continue
                if (monthNumber !in 1..12) continue
                val entryKey = parts[1].trim().take(120)
                if (entryKey.isEmpty()) continue

                val docId = monthlyJournalDocId(monthNumber, entryKey)
                val ref = monthlyCol.document(docId)
                currentPath = ref.path
                val existingDoc = ref.get().await()
                if (existingDoc.exists()) {
                    ref.update(
                        mapOf(
                            "content" to cleanedContent,
                            "entryUpdatedAtMs" to nowMs,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } else {
                    ref.set(
                        mapOf(
                            "userId" to uid,
                            "monthNumber" to monthNumber,
                            "entryKey" to entryKey,
                            "content" to cleanedContent,
                            "entryUpdatedAtMs" to nowMs,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                syncedMonthly++
            }

            Result.success(
                CloudBackupSummary(
                    walkedDaysCount = safeWalked.size,
                    dailyReflectionsCount = syncedDaily,
                    monthlyNotesCount = syncedMonthly,
                    bookmarkedDaysCount = safeBookmarked.size,
                    listenedPodcastsCount = safeListened.size
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, currentPath)
            Result.failure(e)
        }
    }

    suspend fun restoreFromCloud(): Result<CloudRestorePayload> {
        var currentPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val userDocRef = db.collection("users").document(uid)
            currentPath = userDocRef.path

            val profileSnap = userDocRef.get().await()
            val profile = if (profileSnap.exists()) {
                profileSnap.toObject(
                    CloudUserBackupProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
            } else {
                null
            }

            val reflectionsPath = "users/$uid/dailyReflections"
            currentPath = reflectionsPath
            val reflectionsSnap = userDocRef.collection("dailyReflections").get().await()
            val reflections = reflectionsSnap.documents.mapNotNull { doc ->
                doc.toObject(
                    CloudDailyReflection::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
            }

            val monthlyPath = "users/$uid/monthlyJournals"
            currentPath = monthlyPath
            val monthlySnap = userDocRef.collection("monthlyJournals").get().await()
            val monthly = monthlySnap.documents.mapNotNull { doc ->
                doc.toObject(
                    CloudMonthlyJournalResponse::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
            }

            Result.success(
                CloudRestorePayload(
                    walkedDays = profile?.walkedDays
                        ?.map { it.toInt() }
                        ?.filter { it in 1..365 }
                        ?.toSet()
                        ?: emptySet(),
                    bookmarkedDays = profile?.bookmarkedDays
                        ?.map { it.toInt() }
                        ?.filter { it in 1..365 }
                        ?.toSet()
                        ?: emptySet(),
                    listenedPodcastIds = profile?.listenedPodcastIds
                        ?.filter { it.isNotBlank() }
                        ?.toSet()
                        ?: emptySet(),
                    lastHeartMood = profile?.lastHeartMood.orEmpty(),
                    dailyReflections = reflections,
                    monthlyResponses = monthly
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, currentPath)
            Result.failure(e)
        }
    }

    companion object {
        fun dailyReflectionDocId(dayNumber: Int, timestamp: Long): String {
            return "day_${dayNumber}_${timestamp.coerceAtLeast(0L)}"
        }

        fun monthlyJournalDocId(monthNumber: Int, entryKey: String): String {
            val sanitized = entryKey.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(110)
            return "m${monthNumber}_${sanitized.ifEmpty { "entry" }}"
        }
    }
}
