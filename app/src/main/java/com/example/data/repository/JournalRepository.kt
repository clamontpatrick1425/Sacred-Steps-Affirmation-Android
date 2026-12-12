package com.example.data.repository

import com.example.data.local.AffirmationDao
import com.example.data.local.JournalEntryDao
import com.example.data.local.JournalEntryEntity
import com.example.data.local.MonthlyJournalResponseDao
import com.example.data.local.MonthlyJournalResponseEntity
import com.example.domain.model.JournalEntry
import com.example.firebase.CloudDailyReflection
import com.example.firebase.CloudMonthlyJournalResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class JournalRepository(
    private val journalEntryDao: JournalEntryDao,
    private val monthlyJournalResponseDao: MonthlyJournalResponseDao,
    private val affirmationDao: AffirmationDao
) {
    val allJournalEntries: Flow<List<JournalEntry>> = journalEntryDao.observeAllJournalEntries().map { list ->
        list.map { it.toDomain() }
    }

    fun observeEntriesForDay(dayNumber: Int): Flow<List<JournalEntry>> {
        return journalEntryDao.observeJournalEntriesForDay(dayNumber).map { list ->
            list.map { it.toDomain() }
        }
    }

    val journaledDays: Flow<Set<Int>> = journalEntryDao.observeJournaledDays().map { it.toSet() }

    val monthlyJournalResponsesMap: Flow<Map<String, String>> =
        monthlyJournalResponseDao.observeAllResponses().map { list ->
            list.associate { "${it.monthNumber}:${it.entryKey}" to it.content }
        }

    suspend fun saveJournalEntry(dayNumber: Int, entryText: String, heartMood: String) {
        val cleaned = entryText.trim()
        if (cleaned.isEmpty()) return
        journalEntryDao.insertJournalEntry(
            JournalEntryEntity(
                dayNumber = dayNumber,
                entryText = cleaned,
                heartMood = heartMood,
                timestamp = System.currentTimeMillis()
            )
        )
    }

    suspend fun updateJournalEntry(entry: JournalEntry, updatedText: String) {
        val cleaned = updatedText.trim()
        if (cleaned.isEmpty()) return
        journalEntryDao.updateJournalEntry(
            JournalEntryEntity(
                id = entry.id,
                dayNumber = entry.dayNumber,
                entryText = cleaned,
                heartMood = entry.heartMood,
                timestamp = entry.timestamp
            )
        )
    }

    suspend fun deleteJournalEntry(id: Int) {
        journalEntryDao.deleteJournalEntry(id)
    }

    suspend fun saveMonthlyJournalResponse(monthNumber: Int, entryKey: String, content: String) {
        monthlyJournalResponseDao.upsertResponse(
            MonthlyJournalResponseEntity(
                monthNumber = monthNumber,
                entryKey = entryKey,
                content = content,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun mergeCloudJournals(
        cloudDaily: List<CloudDailyReflection>,
        cloudMonthly: List<CloudMonthlyJournalResponse>
    ): Pair<Int, Int> {
        val existingLocal = journalEntryDao.observeAllJournalEntries().first()
        val existingKeys = existingLocal.map { "${it.dayNumber}:${it.timestamp}" }.toMutableSet()
        var importedDaily = 0

        for (item in cloudDaily) {
            val day = item.dayNumber.toInt()
            val text = item.entryText.trim()
            if (day !in 1..365 || text.isEmpty()) continue
            val ts = item.entryTimestampMs.coerceAtLeast(1L)
            val dedupeKey = "$day:$ts"
            if (dedupeKey !in existingKeys) {
                journalEntryDao.insertJournalEntry(
                    JournalEntryEntity(
                        dayNumber = day,
                        entryText = text,
                        heartMood = item.heartMood,
                        timestamp = ts
                    )
                )
                existingKeys.add(dedupeKey)
                importedDaily++
            }
        }

        val existingMonthly = monthlyJournalResponseDao.observeAllResponses().first()
            .associateBy { "${it.monthNumber}:${it.entryKey}" }
        var importedMonthly = 0

        for (item in cloudMonthly) {
            val month = item.monthNumber.toInt()
            val key = item.entryKey.trim()
            val content = item.content.trim()
            if (month !in 1..12 || key.isEmpty() || content.isEmpty()) continue
            val local = existingMonthly["$month:$key"]
            if (local == null || local.content.isBlank() || item.entryUpdatedAtMs > local.updatedAt) {
                monthlyJournalResponseDao.upsertResponse(
                    MonthlyJournalResponseEntity(
                        monthNumber = month,
                        entryKey = key,
                        content = content,
                        updatedAt = item.entryUpdatedAtMs.coerceAtLeast(System.currentTimeMillis())
                    )
                )
                importedMonthly++
            }
        }

        return importedDaily to importedMonthly
    }

    suspend fun buildExportableJournalText(): String {
        val entries = journalEntryDao.observeAllJournalEntries().first()
        val affirmations = affirmationDao.observeAllAffirmations().first().associateBy { it.dayNumber }
        val monthlyResponses = monthlyJournalResponseDao.observeAllResponses().first()
        val dateFormat = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault())
        val monthNames = listOf(
            "", "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        )

        return buildString {
            appendLine("SACRED STEPS TO REDEMPTION — PRIVATE JOURNAL")
            appendLine("Exported on ${dateFormat.format(Date())}")
            appendLine("==================================================")
            appendLine()

            val nonEmptyMonthly = monthlyResponses.filter { it.content.isNotBlank() }
            if (entries.isEmpty() && nonEmptyMonthly.isEmpty()) {
                appendLine("Your journal pages are still quiet and waiting for your first words.")
            } else {
                if (entries.isNotEmpty()) {
                    appendLine("DAILY REFLECTIONS (${entries.size})")
                    appendLine("-----------------")
                    entries.forEach { entry ->
                        val title = affirmations[entry.dayNumber]?.title ?: "Day ${entry.dayNumber}"
                        appendLine("Day ${entry.dayNumber} · $title")
                        if (entry.heartMood.isNotBlank()) {
                            appendLine("Heart Check-In: ${entry.heartMood}")
                        }
                        appendLine("Written: ${dateFormat.format(Date(entry.timestamp))}")
                        appendLine(entry.entryText)
                        appendLine()
                    }
                }

                if (nonEmptyMonthly.isNotEmpty()) {
                    appendLine("MONTHLY TRANSFORMATION JOURNAL NOTES (${nonEmptyMonthly.size})")
                    appendLine("------------------------------------")
                    nonEmptyMonthly.groupBy { it.monthNumber }.toSortedMap().forEach { (monthNum, notes) ->
                        val monthLabel = monthNames.getOrElse(monthNum) { "Month $monthNum" }
                        appendLine("=== $monthLabel ===")
                        notes.forEach { note ->
                            val cleanLabel = note.entryKey
                                .replace("_", " ")
                                .replaceFirstChar { it.uppercase() }
                            appendLine("• $cleanLabel")
                            appendLine(note.content)
                            appendLine()
                        }
                    }
                }
            }
        }
    }

    private fun JournalEntryEntity.toDomain(): JournalEntry {
        return JournalEntry(
            id = id,
            dayNumber = dayNumber,
            entryText = entryText,
            heartMood = heartMood,
            timestamp = timestamp
        )
    }
}
