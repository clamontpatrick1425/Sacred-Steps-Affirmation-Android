package com.example.ui

import android.util.Patterns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AffirmationRepository
import com.example.data.repository.JournalRepository
import com.example.domain.model.Affirmation
import com.example.domain.model.HeartMood
import com.example.domain.model.JournalEntry
import com.example.domain.model.UserProgress
import com.example.firebase.CloudSyncRepository
import com.example.journal.MonthlyJournalRepository
import com.example.journal.MonthlyTransformationJournal
import com.example.notifications.NotificationScheduler
import com.example.util.SacredCalendar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SacredStepsUiState(
    val isLoading: Boolean = true,
    val affirmations: List<Affirmation> = emptyList(),
    val currentAffirmation: Affirmation? = null,
    val isCurrentDayLocked: Boolean = false,
    val userProgress: UserProgress = UserProgress(),
    val journalEntriesForCurrentDay: List<JournalEntry> = emptyList(),
    val allJournalEntries: List<JournalEntry> = emptyList(),
    val journaledDays: Set<Int> = emptySet(),
    val monthlyJournals: List<MonthlyTransformationJournal> = emptyList(),
    val monthlyJournalResponses: Map<String, String> = emptyMap(),
    val showGroundingSheet: Boolean = false,
    val showGuideSheet: Boolean = false,
    val showUnlockDialog: Boolean = false,
    val pendingUnlockTargetDay: Int? = null,
    val isUnlockSubmitting: Boolean = false,
    val unlockErrorMessage: String? = null,
    val isCloudSyncing: Boolean = false,
    val cloudSyncError: String? = null,
    val snackbarMessage: String? = null
)

private data class ModalUiState(
    val showGroundingSheet: Boolean = false,
    val showGuideSheet: Boolean = false,
    val showUnlockDialog: Boolean = false,
    val pendingUnlockTargetDay: Int? = null,
    val isUnlockSubmitting: Boolean = false,
    val unlockErrorMessage: String? = null,
    val isCloudSyncing: Boolean = false,
    val cloudSyncError: String? = null,
    val snackbarMessage: String? = null
)

class DailyAffirmationViewModel(
    private val affirmationRepository: AffirmationRepository,
    private val journalRepository: JournalRepository,
    private val monthlyJournalRepository: MonthlyJournalRepository,
    private val notificationScheduler: NotificationScheduler,
    private val cloudSyncRepository: CloudSyncRepository? = null
) : ViewModel() {

    private val modalState = MutableStateFlow(ModalUiState())
    private val monthlyJournalsState = MutableStateFlow<List<MonthlyTransformationJournal>>(emptyList())

    init {
        fetchTodayAffirmation()
        loadMonthlyJournals()
    }

    private fun loadMonthlyJournals() {
        viewModelScope.launch {
            runCatching { monthlyJournalRepository.loadAllJournals() }
                .onSuccess { journals -> monthlyJournalsState.value = journals }
        }
    }

    private val coreDataFlow = combine(
        affirmationRepository.allAffirmations,
        affirmationRepository.userProgress,
        journalRepository.allJournalEntries,
        journalRepository.journaledDays,
        journalRepository.monthlyJournalResponsesMap
    ) { affirmations, progress, entries, journaledDays, monthlyResponses ->
        CoreDataSnapshot(
            affirmations = affirmations,
            progress = progress,
            entries = entries,
            journaledDays = journaledDays,
            monthlyResponses = monthlyResponses
        )
    }

    val uiState: StateFlow<SacredStepsUiState> = combine(
        coreDataFlow,
        monthlyJournalsState,
        modalState
    ) { core, monthlyJournals, modals ->
        val selectedDay = core.progress.currentDay.coerceIn(1, 365)
        val currentAffirmation = core.affirmations.find { it.dayNumber == selectedDay }
            ?: core.affirmations.firstOrNull()
        val entriesForDay = core.entries.filter { it.dayNumber == selectedDay }

        SacredStepsUiState(
            isLoading = core.affirmations.isEmpty(),
            affirmations = core.affirmations,
            currentAffirmation = currentAffirmation,
            isCurrentDayLocked = currentAffirmation?.isLocked ?: false,
            userProgress = core.progress.copy(currentDay = selectedDay),
            journalEntriesForCurrentDay = entriesForDay,
            allJournalEntries = core.entries,
            journaledDays = core.journaledDays,
            monthlyJournals = monthlyJournals,
            monthlyJournalResponses = core.monthlyResponses,
            showGroundingSheet = modals.showGroundingSheet,
            showGuideSheet = modals.showGuideSheet,
            showUnlockDialog = modals.showUnlockDialog,
            pendingUnlockTargetDay = modals.pendingUnlockTargetDay,
            isUnlockSubmitting = modals.isUnlockSubmitting,
            unlockErrorMessage = modals.unlockErrorMessage,
            isCloudSyncing = modals.isCloudSyncing,
            cloudSyncError = modals.cloudSyncError,
            snackbarMessage = modals.snackbarMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SacredStepsUiState()
    )

    fun fetchTodayAffirmation() {
        viewModelScope.launch {
            affirmationRepository.ensureSeededAndRecordOpen()
        }
    }

    fun isDayLocked(dayNumber: Int): Boolean {
        return !SacredCalendar.isDayInFreeWindow(dayNumber) && !uiState.value.userProgress.isPremiumUnlocked
    }

    fun selectDay(dayNumber: Int, onUnlockedNavigation: (() -> Unit)? = null) {
        val clamped = dayNumber.coerceIn(1, 365)
        viewModelScope.launch {
            affirmationRepository.selectDay(clamped)
            onUnlockedNavigation?.invoke()
        }
    }

    fun selectHeartMood(mood: HeartMood) {
        viewModelScope.launch {
            affirmationRepository.setHeartMood(mood.label)
        }
    }

    fun toggleCurrentDayWalked() {
        val current = uiState.value.currentAffirmation ?: return
        val nextCompleted = !current.isCompleted
        viewModelScope.launch {
            affirmationRepository.toggleDayCompleted(current.dayNumber, nextCompleted)
            val msg = if (nextCompleted) {
                "Day ${current.dayNumber} marked walked in grace."
            } else {
                "Day ${current.dayNumber} unmarked."
            }
            modalState.update { it.copy(snackbarMessage = msg) }
        }
    }

    fun toggleBookmark(dayNumber: Int) {
        viewModelScope.launch {
            val saved = affirmationRepository.toggleBookmark(dayNumber)
            val msg = if (saved) {
                "Day $dayNumber saved to your Favorites."
            } else {
                "Day $dayNumber removed from Favorites."
            }
            modalState.update { it.copy(snackbarMessage = msg) }
        }
    }

    fun saveJournalEntry(dayNumber: Int, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val mood = uiState.value.userProgress.lastHeartMood
        viewModelScope.launch {
            journalRepository.saveJournalEntry(
                dayNumber = dayNumber,
                entryText = trimmed,
                heartMood = mood
            )
            modalState.update {
                it.copy(snackbarMessage = "Saved safely to your private journal.")
            }
        }
    }

    fun updateJournalEntry(entry: JournalEntry, updatedText: String) {
        val trimmed = updatedText.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            journalRepository.updateJournalEntry(entry, trimmed)
            modalState.update {
                it.copy(snackbarMessage = "Reflection updated.")
            }
        }
    }

    fun deleteJournalEntry(id: Int) {
        viewModelScope.launch {
            journalRepository.deleteJournalEntry(id)
            modalState.update {
                it.copy(snackbarMessage = "Reflection removed.")
            }
        }
    }

    fun saveMonthlyJournalResponse(monthNumber: Int, entryKey: String, content: String) {
        viewModelScope.launch {
            journalRepository.saveMonthlyJournalResponse(monthNumber, entryKey, content)
            modalState.update {
                it.copy(snackbarMessage = "Journal reflection saved privately.")
            }
        }
    }

    fun saveTrustedContact(name: String, phone: String) {
        viewModelScope.launch {
            affirmationRepository.saveTrustedContact(name, phone)
            val msg = if (phone.isBlank()) {
                "Trusted support contact cleared."
            } else {
                "Trusted support contact saved privately on this device."
            }
            modalState.update { it.copy(snackbarMessage = msg) }
        }
    }

    fun openGrounding() {
        modalState.update { it.copy(showGroundingSheet = true) }
    }

    fun dismissGrounding() {
        modalState.update { it.copy(showGroundingSheet = false) }
    }

    fun openGuide() {
        modalState.update { it.copy(showGuideSheet = true, showGroundingSheet = false) }
    }

    fun dismissGuide() {
        modalState.update { it.copy(showGuideSheet = false) }
    }

    fun openUnlockDialog(targetDay: Int? = null) {
        modalState.update {
            it.copy(
                showUnlockDialog = true,
                pendingUnlockTargetDay = targetDay,
                unlockErrorMessage = null
            )
        }
    }

    fun dismissUnlockDialog() {
        modalState.update {
            it.copy(
                showUnlockDialog = false,
                pendingUnlockTargetDay = null,
                unlockErrorMessage = null
            )
        }
    }

    fun submitUnlockEmail(
        email: String,
        firstName: String,
        espProvider: String = "ConvertKit"
    ) {
        val cleanedEmail = email.trim()
        if (cleanedEmail.isEmpty() || !Patterns.EMAIL_ADDRESS.matcher(cleanedEmail).matches()) {
            modalState.update {
                it.copy(unlockErrorMessage = "Please enter a valid email address so we can send your Prayer Guide.")
            }
            return
        }

        val targetDay = modalState.value.pendingUnlockTargetDay
        modalState.update { it.copy(isUnlockSubmitting = true, unlockErrorMessage = null) }

        viewModelScope.launch {
            val webhookSynced = affirmationRepository.unlockFullJourney(
                email = cleanedEmail,
                firstName = firstName,
                espProvider = espProvider
            )
            if (targetDay != null && targetDay in 1..365) {
                affirmationRepository.selectDay(targetDay)
            }
            val message = if (webhookSynced) {
                "All 365 days are open via $espProvider. Your 30-Day Redemption Prayer Guide is on its way."
            } else {
                "Welcome to the community. All 365 days are unlocked on this device."
            }
            modalState.update {
                it.copy(
                    isUnlockSubmitting = false,
                    showUnlockDialog = false,
                    pendingUnlockTargetDay = null,
                    snackbarMessage = message
                )
            }
        }
    }

    fun updateNotificationSchedule(enabled: Boolean, hour: Int, minute: Int) {
        viewModelScope.launch {
            affirmationRepository.updateNotificationPreferences(enabled, hour, minute)
            if (enabled) {
                notificationScheduler.scheduleDailyReminder(hour, minute)
                modalState.update {
                    it.copy(snackbarMessage = "Daily grace reminder scheduled.")
                }
            } else {
                notificationScheduler.cancelDailyReminder()
                modalState.update {
                    it.copy(snackbarMessage = "Daily reminders paused.")
                }
            }
        }
    }

    fun sendTestReminder() {
        notificationScheduler.sendTestReminderNow()
        modalState.update {
            it.copy(snackbarMessage = "Sending today's grace reminder preview now.")
        }
    }

    fun setDarkModeOverride(override: Boolean?) {
        viewModelScope.launch {
            affirmationRepository.setDarkModeOverride(override)
        }
    }

    fun backupSanctuaryToCloud() {
        val repo = cloudSyncRepository ?: return
        if (modalState.value.isCloudSyncing) return
        modalState.update { it.copy(isCloudSyncing = true, cloudSyncError = null) }
        viewModelScope.launch {
            val snapshot = uiState.value
            val walkedDays = affirmationRepository.getWalkedDaysSnapshot()
            val listenedIds = affirmationRepository.getListenedPodcastIdsSnapshot()

            val result = repo.backupToCloud(
                walkedDays = walkedDays,
                bookmarkedDays = snapshot.userProgress.bookmarkedDays,
                listenedPodcastIds = listenedIds,
                lastHeartMood = snapshot.userProgress.lastHeartMood,
                dailyEntries = snapshot.allJournalEntries,
                monthlyResponses = snapshot.monthlyJournalResponses
            )

            result.onSuccess { summary ->
                affirmationRepository.setLastCloudSyncAt(System.currentTimeMillis())
                modalState.update {
                    it.copy(
                        isCloudSyncing = false,
                        cloudSyncError = null,
                        snackbarMessage = "Backed up ${summary.walkedDaysCount} steps, ${summary.dailyReflectionsCount} reflections & ${summary.monthlyNotesCount} monthly notes."
                    )
                }
            }.onFailure { err ->
                modalState.update {
                    it.copy(
                        isCloudSyncing = false,
                        cloudSyncError = err.localizedMessage ?: "Cloud backup failed. Please try again."
                    )
                }
            }
        }
    }

    fun restoreSanctuaryFromCloud() {
        val repo = cloudSyncRepository ?: return
        if (modalState.value.isCloudSyncing) return
        modalState.update { it.copy(isCloudSyncing = true, cloudSyncError = null) }
        viewModelScope.launch {
            val result = repo.restoreFromCloud()
            result.onSuccess { payload ->
                affirmationRepository.mergeCloudProgress(
                    walkedDays = payload.walkedDays,
                    bookmarkedDays = payload.bookmarkedDays,
                    listenedPodcastIds = payload.listenedPodcastIds,
                    lastHeartMood = payload.lastHeartMood
                )
                val (dailyAdded, monthlyAdded) = journalRepository.mergeCloudJournals(
                    cloudDaily = payload.dailyReflections,
                    cloudMonthly = payload.monthlyResponses
                )
                affirmationRepository.setLastCloudSyncAt(System.currentTimeMillis())
                modalState.update {
                    it.copy(
                        isCloudSyncing = false,
                        cloudSyncError = null,
                        snackbarMessage = "Restored ${payload.walkedDays.size} steps, $dailyAdded reflections & $monthlyAdded monthly notes."
                    )
                }
            }.onFailure { err ->
                modalState.update {
                    it.copy(
                        isCloudSyncing = false,
                        cloudSyncError = err.localizedMessage ?: "Cloud restore failed. Please try again."
                    )
                }
            }
        }
    }

    fun showSnackbar(message: String) {
        modalState.update { it.copy(snackbarMessage = message) }
    }

    fun prepareJournalExport(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val text = journalRepository.buildExportableJournalText()
            onReady(text)
        }
    }

    fun consumeSnackbar() {
        modalState.update { it.copy(snackbarMessage = null) }
    }

    private data class CoreDataSnapshot(
        val affirmations: List<Affirmation>,
        val progress: UserProgress,
        val entries: List<JournalEntry>,
        val journaledDays: Set<Int>,
        val monthlyResponses: Map<String, String>
    )

    companion object {
        fun provideFactory(
            affirmationRepository: AffirmationRepository,
            journalRepository: JournalRepository,
            monthlyJournalRepository: MonthlyJournalRepository,
            notificationScheduler: NotificationScheduler,
            cloudSyncRepository: CloudSyncRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DailyAffirmationViewModel(
                    affirmationRepository = affirmationRepository,
                    journalRepository = journalRepository,
                    monthlyJournalRepository = monthlyJournalRepository,
                    notificationScheduler = notificationScheduler,
                    cloudSyncRepository = cloudSyncRepository
                ) as T
            }
        }
    }
}
