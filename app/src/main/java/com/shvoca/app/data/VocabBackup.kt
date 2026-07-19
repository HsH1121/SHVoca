package com.shvoca.app.data

import org.json.JSONArray
import org.json.JSONObject

// 단어장 내보내기/가져오기. 별도 라이브러리 없이 안드로이드 내장 org.json만 사용한다.
// 포맷: { version, books: [ { name, languageType, hideMode, words: [ { word, reading, meaning, variant, memo, bookmarked } ] } ] }
// v1은 원문 필드 키가 "kanji"였다 — 하위 호환을 위해 가져오기 시 "word"가 없으면 "kanji"를 읽는다.
// v2는 읽기 필드 키가 "furigana"였다 — 하위 호환을 위해 가져오기 시 "reading"이 없으면 "furigana"를 읽는다.

private const val BACKUP_VERSION = 3

data class BackupWord(
    val word: String,
    val reading: String?,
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

enum class DuplicateAction { SKIP, MERGE, SEPARATE }

data class ImportPreview(
    val newBooks: List<BackupBook>,
    val duplicateBooks: List<BackupBook>
)

data class ImportSummary(
    val addedBooks: Int,
    val addedWords: Int,
    val mergedBooks: Int,
    val mergedWords: Int,
    val separatedBooks: Int,
    val separatedWords: Int,
    val skippedBooks: Int
)

// 이름 끝이 " (n)" 형식이면 그 숫자를 n+1로 올려서 다음 후보를 만들고, 아니면 " (2)"부터
// 시작한다. existingNames와 겹치면 겹치지 않을 때까지 계속 올린다.
private val TRAILING_NUMBER = Regex("""^(.*) \((\d+)\)$""")

fun nextAvailableBookName(name: String, existingNames: Set<String>): String {
    val match = TRAILING_NUMBER.find(name)
    val base = match?.groupValues?.get(1) ?: name
    var n = (match?.groupValues?.get(2)?.toIntOrNull() ?: 1) + 1
    var candidate = "$base ($n)"
    while (candidate in existingNames) {
        n++
        candidate = "$base ($n)"
    }
    return candidate
}

suspend fun exportVocabToJson(dao: VocabDao): String {
    val books = dao.getAllBooksOnce()
    val booksJson = JSONArray()
    for (book in books) {
        val words = dao.getByLanguageOnce(book.name)
        val wordsJson = JSONArray()
        for (word in words) {
            wordsJson.put(
                JSONObject().apply {
                    put("word", word.word)
                    put("reading", word.reading ?: "")
                    put("meaning", word.meaning)
                    put("variant", word.variant ?: "")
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
                word = if (w.has("word")) w.getString("word") else w.getString("kanji"),
                reading = (if (w.has("reading")) w.optString("reading", "") else w.optString("furigana", "")).ifBlank { null },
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

suspend fun buildImportPreview(dao: VocabDao, parsed: List<BackupBook>): ImportPreview {
    val existingNames = dao.getAllBooksOnce().map { it.name }.toSet()
    val (duplicates, fresh) = parsed.partition { it.name in existingNames }
    return ImportPreview(newBooks = fresh, duplicateBooks = duplicates)
}

// actions: 중복 단어장 이름 -> 처리 방식. 없는 이름은 SKIP으로 취급.
suspend fun applyImport(
    dao: VocabDao,
    preview: ImportPreview,
    actions: Map<String, DuplicateAction>
): ImportSummary {
    var addedBooks = 0
    var addedWords = 0
    var mergedBooks = 0
    var mergedWords = 0
    var separatedBooks = 0
    var separatedWords = 0
    var skippedBooks = 0

    // 분리로 새로 만든 이름까지 계속 추적해서, 같은 이름의 단어장이 이번 가져오기 안에
    // 여러 개 겹쳐도 서로 충돌 없이 (2), (3)... 으로 순서대로 붙게 한다.
    val usedNames = dao.getAllBooksOnce().map { it.name }.toMutableSet()

    for (book in preview.newBooks) {
        dao.insertBook(VocabBook(name = book.name, languageType = book.languageType, hideMode = book.hideMode))
        dao.insertAll(book.words.mapIndexed { i, w -> w.toVocabWord(book.name, i) })
        usedNames.add(book.name)
        addedBooks++
        addedWords += book.words.size
    }

    for (book in preview.duplicateBooks) {
        when (actions[book.name] ?: DuplicateAction.SKIP) {
            DuplicateAction.SKIP -> skippedBooks++
            DuplicateAction.MERGE -> {
                val base = dao.maxSortOrder(book.name) + 1
                dao.insertAll(book.words.mapIndexed { i, w -> w.toVocabWord(book.name, base + i) })
                mergedBooks++
                mergedWords += book.words.size
            }
            DuplicateAction.SEPARATE -> {
                val newName = nextAvailableBookName(book.name, usedNames)
                usedNames.add(newName)
                dao.insertBook(VocabBook(name = newName, languageType = book.languageType, hideMode = book.hideMode))
                dao.insertAll(book.words.mapIndexed { i, w -> w.toVocabWord(newName, i) })
                separatedBooks++
                separatedWords += book.words.size
            }
        }
    }

    return ImportSummary(addedBooks, addedWords, mergedBooks, mergedWords, separatedBooks, separatedWords, skippedBooks)
}

private fun BackupWord.toVocabWord(language: String, sortOrder: Int) = VocabWord(
    language = language,
    word = word,
    reading = reading,
    meaning = meaning,
    bookmarked = bookmarked,
    variant = variant.ifBlank { null },
    memo = memo,
    sortOrder = sortOrder
)
