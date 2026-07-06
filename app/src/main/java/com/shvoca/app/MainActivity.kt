package com.shvoca.app

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.shvoca.app.ui.AppGate
import com.shvoca.app.ui.DraftWord
import com.shvoca.app.ui.VocabCardScreen
import com.shvoca.app.ui.LanguageSelectScreen
import com.shvoca.app.ui.PhotoCropScreen
import com.shvoca.app.ui.PhotoWordReviewScreen
import com.shvoca.app.ui.TestScreen
import com.shvoca.app.ui.WordListScreen
import com.shvoca.app.ui.theme.SHVOCATheme
import com.shvoca.app.ui.theme.Paper

private enum class Screen { Language, WordList, Cards, Test, PhotoCrop, PhotoReview }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SHVOCATheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Paper) {
                    AppGate { canWrite ->
                        var screen         by remember { mutableStateOf(Screen.Language) }
                        var language       by remember { mutableStateOf("") }
                        var cardStartIndex by remember { mutableStateOf(0) }
                        var cardShuffled   by remember { mutableStateOf(false) }
                        var cardWordIds    by remember { mutableStateOf<List<Int>?>(null) }
                        var photoLangType  by remember { mutableStateOf("") }
                        var photoWords     by remember { mutableStateOf<List<DraftWord>>(emptyList()) }
                        var cropLangType by remember { mutableStateOf("") }
                        var cropBitmap   by remember { mutableStateOf<Bitmap?>(null) }

                        when (screen) {
                            Screen.Language -> {
                                // 루트(단어장 선택) 화면에서 뒤로가기를 누르면 태스크를 recents에서도 제거해
                                // 앱을 완전히 종료한 것과 같은 상태로 끝낸다.
                                BackHandler { finishAndRemoveTask() }
                                LanguageSelectScreen(
                                    canWrite = canWrite,
                                    onLanguageSelected = {
                                        language = it
                                        screen = Screen.WordList
                                    }
                                )
                            }
                            Screen.WordList -> WordListScreen(
                                language = language,
                                canWrite = canWrite,
                                onBack = { screen = Screen.Language },
                                onWordSelected = { index, wordIds ->
                                    cardStartIndex = index
                                    cardShuffled   = false
                                    cardWordIds    = wordIds
                                    screen         = Screen.Cards
                                },
                                onShuffle = { wordIds ->
                                    cardStartIndex = 0
                                    cardShuffled   = true
                                    cardWordIds    = wordIds
                                    screen         = Screen.Cards
                                },
                                onTest = { screen = Screen.Test },
                                onPhotoReadyForCrop = { langType, bitmap ->
                                    cropLangType = langType
                                    cropBitmap   = bitmap
                                    screen       = Screen.PhotoCrop
                                },
                            )
                            Screen.Cards -> VocabCardScreen(
                                language   = language,
                                startIndex = cardStartIndex,
                                shuffled   = cardShuffled,
                                wordIds    = cardWordIds,
                                onBack     = { screen = Screen.WordList }
                            )
                            Screen.Test -> TestScreen(
                                language = language,
                                onBack   = { screen = Screen.WordList }
                            )
                            Screen.PhotoCrop -> cropBitmap?.let { bitmap ->
                                PhotoCropScreen(
                                    languageType = cropLangType,
                                    bitmap       = bitmap,
                                    onBack       = { screen = Screen.WordList },
                                    onParsed     = { langType, words ->
                                        photoLangType = langType
                                        photoWords    = words
                                        screen        = Screen.PhotoReview
                                    }
                                )
                            }
                            Screen.PhotoReview -> PhotoWordReviewScreen(
                                language     = language,
                                languageType = photoLangType,
                                initialWords = photoWords,
                                onBack       = { screen = Screen.WordList }
                            )
                        }
                    }
                }
            }
        }
    }
}
