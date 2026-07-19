package com.shvoca.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
abstract class VocabDao {

    // ── 기존 단어 쿼리 ────────────────────────────────────────────────────────

    @Query("SELECT language, COUNT(*) as count FROM vocab_words GROUP BY language ORDER BY language ASC")
    abstract fun getLanguageSummaries(): Flow<List<LanguageSummary>>

    @Query("SELECT * FROM vocab_words WHERE language = :language ORDER BY sortOrder ASC, id ASC")
    abstract fun getByLanguage(language: String): Flow<List<VocabWord>>

    @Query("SELECT * FROM vocab_words WHERE language = :language ORDER BY sortOrder ASC, id ASC")
    abstract suspend fun getByLanguageOnce(language: String): List<VocabWord>

    // 단어를 새로 추가할 때 목록 맨 끝에 붙이기 위한 다음 sortOrder 값 계산용.
    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM vocab_words WHERE language = :language")
    abstract suspend fun maxSortOrder(language: String): Int

    @Query("UPDATE vocab_words SET sortOrder = :sortOrder WHERE id = :id")
    abstract suspend fun setSortOrder(id: Int, sortOrder: Int)

    // orderedIds는 해당 단어장의 전체 단어 id를 원하는 순서로 나열한 목록이어야 한다 —
    // 부분 목록만 넘기면 다른 단어들과 sortOrder가 겹쳐 전체 순서가 꼬인다.
    @Transaction
    open suspend fun reorderWords(orderedIds: List<Int>) {
        orderedIds.forEachIndexed { index, id -> setSortOrder(id, index) }
    }

    @Query("SELECT * FROM vocab_books WHERE name = :name LIMIT 1")
    abstract fun getBookByName(name: String): Flow<VocabBook?>

    @Query("UPDATE vocab_books SET hideMode = :hideMode WHERE name = :name")
    abstract suspend fun setHideMode(name: String, hideMode: String)

    @Insert
    abstract suspend fun insertAll(words: List<VocabWord>)

    @Query("UPDATE vocab_words SET bookmarked = :bookmarked WHERE id = :id")
    abstract suspend fun setBookmarked(id: Int, bookmarked: Boolean)

    @Query("UPDATE vocab_words SET memo = :memo WHERE id = :id")
    abstract suspend fun setMemo(id: Int, memo: String)

    @Query("UPDATE vocab_words SET word = :word, reading = :reading, meaning = :meaning, variant = :variant WHERE id = :id")
    abstract suspend fun updateWord(id: Int, word: String, reading: String?, meaning: String, variant: String)

    @Query("DELETE FROM vocab_words WHERE id = :id")
    abstract suspend fun deleteWord(id: Int)

    // ── 단어장(VocabBook) ────────────────────────────────────────────────────

    @Query("""
        SELECT vb.id, vb.name, vb.languageType, COUNT(vw.id) AS count
        FROM vocab_books vb
        LEFT JOIN vocab_words vw ON vw.language = vb.name
        GROUP BY vb.id
        ORDER BY vb.id ASC
    """)
    abstract fun getBookSummaries(): Flow<List<BookSummary>>

    @Query("SELECT * FROM vocab_books ORDER BY id ASC")
    abstract suspend fun getAllBooksOnce(): List<VocabBook>

    @Insert
    abstract suspend fun insertBook(book: VocabBook)

    @Update
    abstract suspend fun updateBook(book: VocabBook)

    @Delete
    abstract suspend fun deleteBook(book: VocabBook)

    @Query("UPDATE vocab_words SET language = :newName WHERE language = :oldName")
    abstract suspend fun renameWordsBook(oldName: String, newName: String)

    @Query("DELETE FROM vocab_words WHERE language = :bookName")
    abstract suspend fun deleteWordsByBook(bookName: String)

    // ── 트랜잭션 ─────────────────────────────────────────────────────────────

    @Transaction
    open suspend fun renameBook(oldName: String, book: VocabBook) {
        renameWordsBook(oldName, book.name)
        updateBook(book)
    }

    @Transaction
    open suspend fun deleteBookWithWords(book: VocabBook) {
        deleteWordsByBook(book.name)
        deleteBook(book)
    }

    // ── 사용자 프로필(닉네임) ────────────────────────────────────────────────

    @Query("SELECT * FROM user_profile WHERE id = 0 LIMIT 1")
    abstract fun getUserProfile(): Flow<UserProfile?>

    @Query("SELECT * FROM user_profile WHERE id = 0 LIMIT 1")
    abstract suspend fun getUserProfileOnce(): UserProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setUserProfile(profile: UserProfile)

    @Query("UPDATE user_profile SET blocked = :blocked WHERE id = 0")
    abstract suspend fun setBlocked(blocked: Boolean)

    // ── 로그인 로그(오프라인 큐) ─────────────────────────────────────────────

    @Insert
    abstract suspend fun insertLoginLog(log: LoginLog)

    @Query("SELECT * FROM login_logs ORDER BY loggedAtMillis ASC")
    abstract suspend fun getLoginLogs(): List<LoginLog>

    @Query("DELETE FROM login_logs WHERE id IN (:ids)")
    abstract suspend fun deleteLoginLogs(ids: List<Long>)
}
