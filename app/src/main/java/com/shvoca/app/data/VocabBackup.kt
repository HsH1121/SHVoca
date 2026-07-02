package com.shvoca.app.data

import org.json.JSONArray
import org.json.JSONObject

// 단어장 내보내기/가져오기. 별도 라이브러리 없이 안드로이드 내장 org.json만 사용한다.
// 포맷: { version, books: [ { name, languageType, hideMode, words: [ { kanji, furigana, meaning, variant, memo, bookmarked } ] } ] }

private const val BACKUP_VERSION = 1

data class BackupWord(
    val kanji: String,
    val furigana: String,
    val meaning: String,
    val variant: String,
    val memo: String,
    val bookmarked: Boolean
)

data class BackupBook(
    val name: String,
    val languageType: String,
    val hideMode: String,
    val words: List<BackupWord>
)

enum class DuplicateAction { SKIP, MERGE }

data class ImportPreview(
    val newBooks: List<BackupBook>,
    val duplicateBooks: List<BackupBook>
)

data class ImportSummary(
    val addedBooks: Int,
    val addedWords: Int,
    val mergedBooks: Int,
    val mergedWords: Int,
    val skippedBooks: Int
)

suspend fun exportVocabToJson(dao: KanjiDao): String {
    val books = dao.getAllBooksOnce()
    val booksJson = JSONArray()
    for (book in books) {
        val words = dao.getByLanguageOnce(book.name)
        val wordsJson = JSONArray()
        for (word in words) {
            wordsJson.put(
                JSONObject().apply {
                    put("kanji", word.kanji)
                    put("furigana", word.furigana)
                    put("meaning", word.meaning)
                    put("variant", word.variant)
                    put("memo", word.memo)
                    put("bookmarked", word.bookmarked)
                }
            )
        }
        booksJson.put(
            JSONObject().apply {
                put("name", book.name)
                put("languageType", book.languageType)
                put("hideMode", book.hideMode)
                put("words", wordsJson)
            }
        )
    }
    return JSONObject().apply {
        put("version", BACKUP_VERSION)
        put("books", booksJson)
    }.toString(2)
}

// 잘못된 형식이면 JSONException을 던진다 (호출부에서 catch해서 에러 메시지로 보여줄 것).
fun parseBackupJson(json: String): List<BackupBook> {
    val root = JSONObject(json)
    val booksJson = root.getJSONArray("books")
    return (0 until booksJson.length()).map { i ->
        val bookJson = booksJson.getJSONObject(i)
        val wordsJson = bookJson.getJSONArray("words")
        val words = (0 until wordsJson.length()).map { j ->
            val w = wordsJson.getJSONObject(j)
            BackupWord(
                kanji = w.getString("kanji"),
                furigana = w.optString("furigana", ""),
                meaning = w.getString("meaning"),
                variant = w.optString("variant", ""),
                memo = w.optString("memo", ""),
                bookmarked = w.optBoolean("bookmarked", false)
            )
        }
        BackupBook(
            name = bookJson.getString("name"),
            languageType = bookJson.getString("languageType"),
            hideMode = bookJson.optString("hideMode", "NONE"),
            words = words
        )
    }
}

suspend fun buildImportPreview(dao: KanjiDao, parsed: List<BackupBook>): ImportPreview {
    val existingNames = dao.getAllBooksOnce().map { it.name }.toSet()
    val (duplicates, fresh) = parsed.partition { it.name in existingNames }
    return ImportPreview(newBooks = fresh, duplicateBooks = duplicates)
}

// actions: 중복 단어장 이름 -> 처리 방식. 없는 이름은 SKIP으로 취급.
suspend fun applyImport(
    dao: KanjiDao,
    preview: ImportPreview,
    actions: Map<String, DuplicateAction>
): ImportSummary {
    var addedBooks = 0
    var addedWords = 0
    var mergedBooks = 0
    var mergedWords = 0
    var skippedBooks = 0

    for (book in preview.newBooks) {
        dao.insertBook(VocabBook(name = book.name, languageType = book.languageType, hideMode = book.hideMode))
        dao.insertAll(book.words.map { it.toKanjiWord(book.name) })
        addedBooks++
        addedWords += book.words.size
    }

    for (book in preview.duplicateBooks) {
        when (actions[book.name] ?: DuplicateAction.SKIP) {
            DuplicateAction.SKIP -> skippedBooks++
            DuplicateAction.MERGE -> {
                dao.insertAll(book.words.map { it.toKanjiWord(book.name) })
                mergedBooks++
                mergedWords += book.words.size
            }
        }
    }

    return ImportSummary(addedBooks, addedWords, mergedBooks, mergedWords, skippedBooks)
}

private fun BackupWord.toKanjiWord(language: String) = KanjiWord(
    language = language,
    kanji = kanji,
    furigana = furigana,
    meaning = meaning,
    bookmarked = bookmarked,
    variant = variant,
    memo = memo
)
