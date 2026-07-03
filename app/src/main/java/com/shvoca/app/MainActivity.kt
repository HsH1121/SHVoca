package com.shvoca.app

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.shvoca.app.ui.AppGate
import com.shvoca.app.ui.DraftWord
import com.shvoca.app.ui.KanjiCardScreen
import com.shvoca.app.ui.LanguageSelectScreen
import com.shvoca.app.ui.OcrChunk
import com.shvoca.app.ui.PhotoAreaSelectScreen
import com.shvoca.app.ui.PhotoWordReviewScreen
import com.shvoca.app.ui.TestScreen
import com.shvoca.app.ui.WordListScreen
import com.shvoca.app.ui.theme.SHVOCATheme
import com.shvoca.app.ui.theme.Paper

private enum class Screen { Language, WordList, Cards, Test, PhotoAreaSelect, PhotoReview }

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
                        var areaSelectLangType by remember { mutableStateOf("") }
                        var areaSelectBitmap   by remember { mutableStateOf<Bitmap?>(null) }
                        var areaSelectChunks   by remember { mutableStateOf<List<OcrChunk>>(emptyList()) }

                        when (screen) {
                            Screen.Language -> LanguageSelectScreen(
                                canWrite = canWrite,
                                onLanguageSelected = {
                                    language = it
                                    screen = Screen.WordList
                                }
                            )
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
                                onPhotoReadyForAreaSelect = { langType, bitmap, chunks ->
                                    areaSelectLangType = langType
                                    areaSelectBitmap   = bitmap
                                    areaSelectChunks   = chunks
                                    screen             = Screen.PhotoAreaSelect
                                },
                            )
                            Screen.Cards -> KanjiCardScreen(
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
                            Screen.PhotoAreaSelect -> areaSelectBitmap?.let { bitmap ->
                                PhotoAreaSelectScreen(
                                    languageType = areaSelectLangType,
                                    bitmap       = bitmap,
                                    chunks       = areaSelectChunks,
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
