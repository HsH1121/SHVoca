package com.shvoca.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(entities = [VocabWord::class, VocabBook::class, UserProfile::class, LoginLog::class], version = 14)
abstract class VocabDatabase : RoomDatabase() {
    abstract fun vocabDao(): VocabDao

    companion object {
        @Volatile
        private var INSTANCE: VocabDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `vocab_books` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `languageType` TEXT NOT NULL
                    )
                """)
                // 기존 kanji_words 의 language 값마다 단어장 생성
                db.execSQL("""
                    INSERT INTO `vocab_books` (`name`, `languageType`)
                    SELECT DISTINCT `language`, `language` FROM `kanji_words`
                """)
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE kanji_words ADD COLUMN bookmarked INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE kanji_words ADD COLUMN variant TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE kanji_words ADD COLUMN memo TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vocab_books ADD COLUMN hideMode TEXT NOT NULL DEFAULT 'NONE'")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `user_profile` (
                        `id` INTEGER NOT NULL PRIMARY KEY,
                        `nickname` TEXT NOT NULL
                    )
                """)
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE user_profile ADD COLUMN blocked INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `login_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `loggedAtMillis` INTEGER NOT NULL
                    )
                """)
            }
        }

        // variant를 NOT NULL DEFAULT '' 에서 nullable로 바꾼다 — 사진 인식(Gemini)이 간체/번체
        // 구분이 없는 한자/단어에 대해 값을 채우지 않고 비워둘 수 있게 하기 위함(빈 문자열은
        // "값을 못 정함"과 "구분 자체가 없음"을 구별하지 못했음). SQLite는 컬럼 nullability를
        // ALTER COLUMN으로 못 바꾸므로 테이블을 새로 만들어 옮긴다. 기존 빈 문자열(''）값도
        // 전부 NULL로 정규화한다.
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE kanji_words_new (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `language` TEXT NOT NULL,
                        `kanji` TEXT NOT NULL,
                        `furigana` TEXT NOT NULL,
                        `meaning` TEXT NOT NULL,
                        `bookmarked` INTEGER NOT NULL DEFAULT 0,
                        `variant` TEXT,
                        `memo` TEXT NOT NULL DEFAULT ''
                    )
                """)
                db.execSQL("""
                    INSERT INTO kanji_words_new (id, language, kanji, furigana, meaning, bookmarked, variant, memo)
                    SELECT id, language, kanji, furigana, meaning, bookmarked, NULLIF(variant, ''), memo FROM kanji_words
                """)
                db.execSQL("DROP TABLE kanji_words")
                db.execSQL("ALTER TABLE kanji_words_new RENAME TO kanji_words")
            }
        }

        // furigana를 NOT NULL에서 nullable로 바꾼다 — 후리가나/발음을 입력하지 않고도 단어를
        // 저장할 수 있게 하기 위함(variant와 마찬가지로 빈 문자열은 "값을 못 정함"과 "값이
        // 없음"을 구별하지 못했음). MIGRATION_9_10과 동일하게 테이블을 새로 만들어 옮기고,
        // 기존 빈 문자열('') 값은 전부 NULL로 정규화한다.
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE kanji_words_new (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `language` TEXT NOT NULL,
                        `kanji` TEXT NOT NULL,
                        `furigana` TEXT,
                        `meaning` TEXT NOT NULL,
                        `bookmarked` INTEGER NOT NULL DEFAULT 0,
                        `variant` TEXT,
                        `memo` TEXT NOT NULL DEFAULT ''
                    )
                """)
                db.execSQL("""
                    INSERT INTO kanji_words_new (id, language, kanji, furigana, meaning, bookmarked, variant, memo)
                    SELECT id, language, kanji, NULLIF(furigana, ''), meaning, bookmarked, variant, memo FROM kanji_words
                """)
                db.execSQL("DROP TABLE kanji_words")
                db.execSQL("ALTER TABLE kanji_words_new RENAME TO kanji_words")
            }
        }

        // 테이블/컬럼 이름을 "원문"이 한자에 국한되지 않는 모든 언어(영어/중국어/일본어 등) 공통
        // 개념임을 반영해 kanji_words -> vocab_words, kanji 컬럼 -> word 컬럼으로 리네이밍한다.
        // 물리적 DB 파일명("kanji_db")은 그대로 둔다 — 이걸 바꾸면 Room이 다른 파일로 인식해서
        // 기존 사용자 데이터가 안 보이게 된다.
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE vocab_words (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `language` TEXT NOT NULL,
                        `word` TEXT NOT NULL,
                        `furigana` TEXT,
                        `meaning` TEXT NOT NULL,
                        `bookmarked` INTEGER NOT NULL DEFAULT 0,
                        `variant` TEXT,
                        `memo` TEXT NOT NULL DEFAULT ''
                    )
                """)
                db.execSQL("""
                    INSERT INTO vocab_words (id, language, word, furigana, meaning, bookmarked, variant, memo)
                    SELECT id, language, kanji, furigana, meaning, bookmarked, variant, memo FROM kanji_words
                """)
                db.execSQL("DROP TABLE kanji_words")
            }
        }

        // furigana 컬럼을 언어 공통 "읽기" 의미를 더 정확히 담는 이름인 reading으로 리네이밍한다
        // (일본어=히라가나, 중국어=병음, 한자=한국어 음, 영어=발음기호를 공용으로 담아왔음).
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE vocab_words_new (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `language` TEXT NOT NULL,
                        `word` TEXT NOT NULL,
                        `reading` TEXT,
                        `meaning` TEXT NOT NULL,
                        `bookmarked` INTEGER NOT NULL DEFAULT 0,
                        `variant` TEXT,
                        `memo` TEXT NOT NULL DEFAULT ''
                    )
                """)
                db.execSQL("""
                    INSERT INTO vocab_words_new (id, language, word, reading, meaning, bookmarked, variant, memo)
                    SELECT id, language, word, furigana, meaning, bookmarked, variant, memo FROM vocab_words
                """)
                db.execSQL("DROP TABLE vocab_words")
                db.execSQL("ALTER TABLE vocab_words_new RENAME TO vocab_words")
            }
        }

        // 단어 목록 화면에서 사용자가 직접 순서를 바꿀 수 있게 정렬 전용 컬럼을 추가한다.
        // 기존 데이터는 순서가 바뀌면 안 되므로, 같은 language 내에서 id가 자기보다 작은
        // 행의 개수를 세는 상관 서브쿼리로 지금까지의 "ORDER BY id ASC"와 동일한 순서를
        // sortOrder 값으로 그대로 옮겨 담는다.
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vocab_words ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""
                    UPDATE vocab_words SET sortOrder = (
                        SELECT COUNT(*) FROM vocab_words AS v2
                        WHERE v2.language = vocab_words.language AND v2.id < vocab_words.id
                    )
                """)
            }
        }

        fun getInstance(context: Context): VocabDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(context.applicationContext, VocabDatabase::class.java, "kanji_db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
                    .addCallback(object : Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            CoroutineScope(Dispatchers.IO).launch {
                                INSTANCE?.vocabDao()?.insertBook(
                                    VocabBook(name = "K-move 한자 1", languageType = "일본어")
                                )
                                INSTANCE?.vocabDao()?.insertAll(INITIAL_WORDS)
                            }
                        }
                    })
                    .build()
                    .also { INSTANCE = it }
            }

        private val INITIAL_WORDS = listOf(
            VocabWord(language = "K-move 한자 1", word = "山登り", reading = "やまのぼり", meaning = "등산"),
            VocabWord(language = "K-move 한자 1", word = "火山", reading = "かざん", meaning = "화산"),
            VocabWord(language = "K-move 한자 1", word = "戦い", reading = "たたかい", meaning = "싸움"),
            VocabWord(language = "K-move 한자 1", word = "世界", reading = "せかい", meaning = "세계"),
            VocabWord(language = "K-move 한자 1", word = "胃痛", reading = "いつう", meaning = "위통"),
            VocabWord(language = "K-move 한자 1", word = "男性", reading = "だんせい", meaning = "남성"),
            VocabWord(language = "K-move 한자 1", word = "介護", reading = "かいご", meaning = "간호 · 돌봄"),
            VocabWord(language = "K-move 한자 1", word = "水分", reading = "すいぶん", meaning = "수분"),
            VocabWord(language = "K-move 한자 1", word = "人気", reading = "にんき", meaning = "인기"),
            VocabWord(language = "K-move 한자 1", word = "介入", reading = "かいにゅう", meaning = "개입"),
            VocabWord(language = "K-move 한자 1", word = "永遠", reading = "えいえん", meaning = "영원"),
            VocabWord(language = "K-move 한자 1", word = "久しぶり", reading = "ひさしぶり", meaning = "오랜만"),
            VocabWord(language = "K-move 한자 1", word = "引き出し", reading = "ひきだし", meaning = "서랍 · 꺼내다"),
            VocabWord(language = "K-move 한자 1", word = "単なる", reading = "たんなる", meaning = "단순한"),
            VocabWord(language = "K-move 한자 1", word = "大人", reading = "おとな", meaning = "어른"),
            VocabWord(language = "K-move 한자 1", word = "田んぼ", reading = "たんぼ", meaning = "논"),
            VocabWord(language = "K-move 한자 1", word = "余り", reading = "あまり", meaning = "나머지"),
            VocabWord(language = "K-move 한자 1", word = "相性", reading = "あいしょう", meaning = "궁합 · 상성"),
            VocabWord(language = "K-move 한자 1", word = "余所見", reading = "よそみ", meaning = "한눈팔다"),
            VocabWord(language = "K-move 한자 1", word = "相場", reading = "そうば", meaning = "시세"),
            VocabWord(language = "K-move 한자 1", word = "ごみ箱", reading = "ごみばこ", meaning = "쓰레기통"),
            VocabWord(language = "K-move 한자 1", word = "禁ずる", reading = "きんずる", meaning = "금하다"),
            VocabWord(language = "K-move 한자 1", word = "禁止", reading = "きんし", meaning = "금지"),
            VocabWord(language = "K-move 한자 1", word = "味方", reading = "みかた", meaning = "아군 · 내 편"),
            VocabWord(language = "K-move 한자 1", word = "本人", reading = "ほんにん", meaning = "본인"),
            VocabWord(language = "K-move 한자 1", word = "片思い", reading = "かたおもい", meaning = "짝사랑"),
            VocabWord(language = "K-move 한자 1", word = "美男", reading = "びなん", meaning = "미남"),
            VocabWord(language = "K-move 한자 1", word = "かき氷", reading = "かきごおり", meaning = "빙수"),
            VocabWord(language = "K-move 한자 1", word = "単語", reading = "たんご", meaning = "단어"),
            VocabWord(language = "K-move 한자 1", word = "水泳", reading = "すいえい", meaning = "수영"),
            VocabWord(language = "K-move 한자 1", word = "水着", reading = "みずぎ", meaning = "수영복"),
            VocabWord(language = "K-move 한자 1", word = "出口", reading = "でぐち", meaning = "출구"),
            VocabWord(language = "K-move 한자 1", word = "入国", reading = "にゅうこく", meaning = "입국"),
            VocabWord(language = "K-move 한자 1", word = "思い出", reading = "おもいで", meaning = "추억"),
            VocabWord(language = "K-move 한자 1", word = "天の川", reading = "あまのがわ", meaning = "은하수"),
            VocabWord(language = "K-move 한자 1", word = "工夫", reading = "くふう", meaning = "궁리 · 고안"),
            VocabWord(language = "K-move 한자 1", word = "畑", reading = "はたけ", meaning = "밭"),
            VocabWord(language = "K-move 한자 1", word = "株価", reading = "かぶか", meaning = "주가"),
            VocabWord(language = "K-move 한자 1", word = "取り除く", reading = "とりのぞく", meaning = "제거하다"),
            VocabWord(language = "K-move 한자 1", word = "結果", reading = "けっか", meaning = "결과"),
            VocabWord(language = "K-move 한자 1", word = "愛想", reading = "あいそ", meaning = "애상 · 붙임성"),
            VocabWord(language = "K-move 한자 1", word = "株式", reading = "かぶしき", meaning = "주식"),
            VocabWord(language = "K-move 한자 1", word = "学歴", reading = "がくれき", meaning = "학력"),
            VocabWord(language = "K-move 한자 1", word = "無茶", reading = "むちゃ", meaning = "터무니없음"),
            VocabWord(language = "K-move 한자 1", word = "未決", reading = "みけつ", meaning = "미결"),
            VocabWord(language = "K-move 한자 1", word = "日課", reading = "にっか", meaning = "일과"),
            VocabWord(language = "K-move 한자 1", word = "姉妹", reading = "しまい", meaning = "자매"),
            VocabWord(language = "K-move 한자 1", word = "見本", reading = "みほん", meaning = "견본"),
            VocabWord(language = "K-move 한자 1", word = "月末", reading = "げつまつ", meaning = "월말"),
            VocabWord(language = "K-move 한자 1", word = "個人", reading = "こじん", meaning = "개인"),
            VocabWord(language = "K-move 한자 1", word = "人件費", reading = "じんけんひ", meaning = "인건비"),
            VocabWord(language = "K-move 한자 1", word = "保険", reading = "ほけん", meaning = "보험"),
            VocabWord(language = "K-move 한자 1", word = "在日", reading = "ざいにち", meaning = "재일 (일본에 있음)"),
            VocabWord(language = "K-move 한자 1", word = "ご存じ", reading = "ごぞんじ", meaning = "아시다 (존경)"),
            VocabWord(language = "K-move 한자 1", word = "作成", reading = "さくせい", meaning = "작성"),
            VocabWord(language = "K-move 한자 1", word = "小児科", reading = "しょうにか", meaning = "소아과"),
            VocabWord(language = "K-move 한자 1", word = "手元", reading = "てもと", meaning = "수중 · 곁에 있음"),
            VocabWord(language = "K-move 한자 1", word = "完全", reading = "かんぜん", meaning = "완전"),
            VocabWord(language = "K-move 한자 1", word = "病院", reading = "びょういん", meaning = "병원"),
            VocabWord(language = "K-move 한자 1", word = "税金", reading = "ぜいきん", meaning = "세금"),
            VocabWord(language = "K-move 한자 1", word = "説得", reading = "せっとく", meaning = "설득"),
            VocabWord(language = "K-move 한자 1", word = "兄弟", reading = "きょうだい", meaning = "형제"),
            VocabWord(language = "K-move 한자 1", word = "競争", reading = "きょうそう", meaning = "경쟁"),
            VocabWord(language = "K-move 한자 1", word = "お祝い", reading = "おいわい", meaning = "축하"),
            VocabWord(language = "K-move 한자 1", word = "今にも", reading = "いまにも", meaning = "금세 · 당장이라도"),
            VocabWord(language = "K-move 한자 1", word = "貧乏", reading = "びんぼう", meaning = "가난"),
            VocabWord(language = "K-move 한자 1", word = "残念", reading = "ざんねん", meaning = "유감"),
            VocabWord(language = "K-move 한자 1", word = "合理", reading = "ごうり", meaning = "합리"),
            VocabWord(language = "K-move 한자 1", word = "給食", reading = "きゅうしょく", meaning = "급식"),
            VocabWord(language = "K-move 한자 1", word = "回答", reading = "かいとう", meaning = "회답 · 응답"),
            VocabWord(language = "K-move 한자 1", word = "検討", reading = "けんとう", meaning = "검토"),
            VocabWord(language = "K-move 한자 1", word = "経験", reading = "けいけん", meaning = "경험"),
            VocabWord(language = "K-move 한자 1", word = "一休み", reading = "ひとやすみ", meaning = "잠깐 쉼"),
            VocabWord(language = "K-move 한자 1", word = "名札", reading = "なふだ", meaning = "명찰"),
            VocabWord(language = "K-move 한자 1", word = "夜明け", reading = "よあけ", meaning = "새벽"),
            VocabWord(language = "K-move 한자 1", word = "今更", reading = "いまさら", meaning = "새삼스럽게"),
            VocabWord(language = "K-move 한자 1", word = "多数", reading = "たすう", meaning = "다수"),
            VocabWord(language = "K-move 한자 1", word = "郵便", reading = "ゆうびん", meaning = "우편"),
            VocabWord(language = "K-move 한자 1", word = "後回し", reading = "あとまわし", meaning = "뒤로 미룸"),
            VocabWord(language = "K-move 한자 1", word = "品物", reading = "しなもの", meaning = "물건"),
            VocabWord(language = "K-move 한자 1", word = "区切り", reading = "くぎり", meaning = "구분"),
            VocabWord(language = "K-move 한자 1", word = "器", reading = "うつわ", meaning = "그릇"),
            VocabWord(language = "K-move 한자 1", word = "原因", reading = "げんいん", meaning = "원인"),
            VocabWord(language = "K-move 한자 1", word = "恩返し", reading = "おんがえし", meaning = "은혜 갚기"),
            VocabWord(language = "K-move 한자 1", word = "故に", reading = "ゆえに", meaning = "그런 까닭으로"),
            VocabWord(language = "K-move 한자 1", word = "固定", reading = "こてい", meaning = "고정"),
            VocabWord(language = "K-move 한자 1", word = "胡麻", reading = "ごま", meaning = "참깨 (胡麻すり=아첨)"),
            VocabWord(language = "K-move 한자 1", word = "湖", reading = "みずうみ", meaning = "호수"),
            VocabWord(language = "K-move 한자 1", word = "苦手", reading = "にがて", meaning = "서툼 · 못함 · 거북함"),
            VocabWord(language = "K-move 한자 1", word = "苦情", reading = "くじょう", meaning = "불평"),
            VocabWord(language = "K-move 한자 1", word = "若者", reading = "わかもの", meaning = "젊은이"),
            VocabWord(language = "K-move 한자 1", word = "格別に", reading = "かくべつに", meaning = "각별히"),
            VocabWord(language = "K-move 한자 1", word = "家路", reading = "いえじ", meaning = "귀갓길"),
            VocabWord(language = "K-move 한자 1", word = "当日", reading = "とうじつ", meaning = "당일"),
            VocabWord(language = "K-move 한자 1", word = "先日", reading = "せんじつ", meaning = "지난번에"),
            VocabWord(language = "K-move 한자 1", word = "日付", reading = "ひづけ", meaning = "날짜"),
            VocabWord(language = "K-move 한자 1", word = "お使い", reading = "おつかい", meaning = "심부름"),
            VocabWord(language = "K-move 한자 1", word = "仲介", reading = "ちゅうかい", meaning = "중개"),
            VocabWord(language = "K-move 한자 1", word = "充実", reading = "じゅうじつ", meaning = "충실 (가득 참 · 알참)"),
            VocabWord(language = "K-move 한자 1", word = "洒落", reading = "しゃれ", meaning = "익살 · 농담 (だじゃれ=썰렁 개그)")
        )
    }
}
