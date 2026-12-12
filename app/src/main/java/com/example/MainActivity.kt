package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.firebase.configureAppCheck
import com.example.guide.GuideViewModel
import com.example.podcast.PodcastViewModel
import com.example.ui.DailyAffirmationViewModel
import com.example.ui.SacredStepsApp
import com.example.ui.theme.SacredStepsTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        val appContainer = (application as SacredStepsApplication).container

        setContent {
            val viewModel: DailyAffirmationViewModel = viewModel(
                factory = DailyAffirmationViewModel.provideFactory(
                    affirmationRepository = appContainer.affirmationRepository,
                    journalRepository = appContainer.journalRepository,
                    monthlyJournalRepository = appContainer.monthlyJournalRepository,
                    notificationScheduler = appContainer.notificationScheduler,
                    cloudSyncRepository = appContainer.cloudSyncRepository
                )
            )
            val podcastViewModel: PodcastViewModel = viewModel(
                factory = PodcastViewModel.provideFactory(
                    appContext = applicationContext,
                    podcastRepository = appContainer.podcastRepository,
                    murfAudioRepository = appContainer.murfAudioRepository,
                    preferencesRepository = appContainer.preferencesRepository
                )
            )
            val guideViewModel: GuideViewModel = viewModel(
                factory = GuideViewModel.provideFactory(
                    repository = appContainer.guideAiRepository
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val podcastUiState by podcastViewModel.uiState.collectAsStateWithLifecycle()
            val guideUiState by guideViewModel.uiState.collectAsStateWithLifecycle()
            val darkTheme = uiState.userProgress.darkModeOverride ?: isSystemInDarkTheme()

            SacredStepsTheme(darkTheme = darkTheme) {
                SacredStepsApp(
                    uiState = uiState,
                    viewModel = viewModel,
                    podcastUiState = podcastUiState,
                    podcastViewModel = podcastViewModel,
                    guideUiState = guideUiState,
                    guideViewModel = guideViewModel
                )
            }
        }
    }
}
