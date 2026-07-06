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

@Database(entities = [VocabWord::class, VocabBook::class, UserProfile::class, LoginLog::class], version = 12)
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

        fun getInstance(context: Context): VocabDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(context.applicationContext, VocabDatabase::class.java, "kanji_db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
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
            VocabWord(language = "K-move 한자 1", word = "山登り", furigana = "やまのぼり", meaning = "등산"),
            VocabWord(language = "K-move 한자 1", word = "火山", furigana = "かざん", meaning = "화산"),
            VocabWord(language = "K-move 한자 1", word = "戦い", furigana = "たたかい", meaning = "싸움"),
            VocabWord(language = "K-move 한자 1", word = "世界", furigana = "せかい", meaning = "세계"),
            VocabWord(language = "K-move 한자 1", word = "胃痛", furigana = "いつう", meaning = "위통"),
            VocabWord(language = "K-move 한자 1", word = "男性", furigana = "だんせい", meaning = "남성"),
            VocabWord(language = "K-move 한자 1", word = "介護", furigana = "かいご", meaning = "간호 · 돌봄"),
            VocabWord(language = "K-move 한자 1", word = "水分", furigana = "すいぶん", meaning = "수분"),
            VocabWord(language = "K-move 한자 1", word = "人気", furigana = "にんき", meaning = "인기"),
            VocabWord(language = "K-move 한자 1", word = "介入", furigana = "かいにゅう", meaning = "개입"),
            VocabWord(language = "K-move 한자 1", word = "永遠", furigana = "えいえん", meaning = "영원"),
            VocabWord(language = "K-move 한자 1", word = "久しぶり", furigana = "ひさしぶり", meaning = "오랜만"),
            VocabWord(language = "K-move 한자 1", word = "引き出し", furigana = "ひきだし", meaning = "서랍 · 꺼내다"),
            VocabWord(language = "K-move 한자 1", word = "単なる", furigana = "たんなる", meaning = "단순한"),
            VocabWord(language = "K-move 한자 1", word = "大人", furigana = "おとな", meaning = "어른"),
            VocabWord(language = "K-move 한자 1", word = "田んぼ", furigana = "たんぼ", meaning = "논"),
            VocabWord(language = "K-move 한자 1", word = "余り", furigana = "あまり", meaning = "나머지"),
            VocabWord(language = "K-move 한자 1", word = "相性", furigana = "あいしょう", meaning = "궁합 · 상성"),
            VocabWord(language = "K-move 한자 1", word = "余所見", furigana = "よそみ", meaning = "한눈팔다"),
            VocabWord(language = "K-move 한자 1", word = "相場", furigana = "そうば", meaning = "시세"),
            VocabWord(language = "K-move 한자 1", word = "ごみ箱", furigana = "ごみばこ", meaning = "쓰레기통"),
            VocabWord(language = "K-move 한자 1", word = "禁ずる", furigana = "きんずる", meaning = "금하다"),
            VocabWord(language = "K-move 한자 1", word = "禁止", furigana = "きんし", meaning = "금지"),
            VocabWord(language = "K-move 한자 1", word = "味方", furigana = "みかた", meaning = "아군 · 내 편"),
            VocabWord(language = "K-move 한자 1", word = "本人", furigana = "ほんにん", meaning = "본인"),
            VocabWord(language = "K-move 한자 1", word = "片思い", furigana = "かたおもい", meaning = "짝사랑"),
            VocabWord(language = "K-move 한자 1", word = "美男", furigana = "びなん", meaning = "미남"),
            VocabWord(language = "K-move 한자 1", word = "かき氷", furigana = "かきごおり", meaning = "빙수"),
            VocabWord(language = "K-move 한자 1", word = "単語", furigana = "たんご", meaning = "단어"),
            VocabWord(language = "K-move 한자 1", word = "水泳", furigana = "すいえい", meaning = "수영"),
            VocabWord(language = "K-move 한자 1", word = "水着", furigana = "みずぎ", meaning = "수영복"),
            VocabWord(language = "K-move 한자 1", word = "出口", furigana = "でぐち", meaning = "출구"),
            VocabWord(language = "K-move 한자 1", word = "入国", furigana = "にゅうこく", meaning = "입국"),
            VocabWord(language = "K-move 한자 1", word = "思い出", furigana = "おもいで", meaning = "추억"),
            VocabWord(language = "K-move 한자 1", word = "天の川", furigana = "あまのがわ", meaning = "은하수"),
            VocabWord(language = "K-move 한자 1", word = "工夫", furigana = "くふう", meaning = "궁리 · 고안"),
            VocabWord(language = "K-move 한자 1", word = "畑", furigana = "はたけ", meaning = "밭"),
            VocabWord(language = "K-move 한자 1", word = "株価", furigana = "かぶか", meaning = "주가"),
            VocabWord(language = "K-move 한자 1", word = "取り除く", furigana = "とりのぞく", meaning = "제거하다"),
            VocabWord(language = "K-move 한자 1", word = "結果", furigana = "けっか", meaning = "결과"),
            VocabWord(language = "K-move 한자 1", word = "愛想", furigana = "あいそ", meaning = "애상 · 붙임성"),
            VocabWord(language = "K-move 한자 1", word = "株式", furigana = "かぶしき", meaning = "주식"),
            VocabWord(language = "K-move 한자 1", word = "学歴", furigana = "がくれき", meaning = "학력"),
            VocabWord(language = "K-move 한자 1", word = "無茶", furigana = "むちゃ", meaning = "터무니없음"),
            VocabWord(language = "K-move 한자 1", word = "未決", furigana = "みけつ", meaning = "미결"),
            VocabWord(language = "K-move 한자 1", word = "日課", furigana = "にっか", meaning = "일과"),
            VocabWord(language = "K-move 한자 1", word = "姉妹", furigana = "しまい", meaning = "자매"),
            VocabWord(language = "K-move 한자 1", word = "見本", furigana = "みほん", meaning = "견본"),
            VocabWord(language = "K-move 한자 1", word = "月末", furigana = "げつまつ", meaning = "월말"),
            VocabWord(language = "K-move 한자 1", word = "個人", furigana = "こじん", meaning = "개인"),
            VocabWord(language = "K-move 한자 1", word = "人件費", furigana = "じんけんひ", meaning = "인건비"),
            VocabWord(language = "K-move 한자 1", word = "保険", furigana = "ほけん", meaning = "보험"),
            VocabWord(language = "K-move 한자 1", word = "在日", furigana = "ざいにち", meaning = "재일 (일본에 있음)"),
            VocabWord(language = "K-move 한자 1", word = "ご存じ", furigana = "ごぞんじ", meaning = "아시다 (존경)"),
            VocabWord(language = "K-move 한자 1", word = "作成", furigana = "さくせい", meaning = "작성"),
            VocabWord(language = "K-move 한자 1", word = "小児科", furigana = "しょうにか", meaning = "소아과"),
            VocabWord(language = "K-move 한자 1", word = "手元", furigana = "てもと", meaning = "수중 · 곁에 있음"),
            VocabWord(language = "K-move 한자 1", word = "完全", furigana = "かんぜん", meaning = "완전"),
            VocabWord(language = "K-move 한자 1", word = "病院", furigana = "びょういん", meaning = "병원"),
            VocabWord(language = "K-move 한자 1", word = "税金", furigana = "ぜいきん", meaning = "세금"),
            VocabWord(language = "K-move 한자 1", word = "説得", furigana = "せっとく", meaning = "설득"),
            VocabWord(language = "K-move 한자 1", word = "兄弟", furigana = "きょうだい", meaning = "형제"),
            VocabWord(language = "K-move 한자 1", word = "競争", furigana = "きょうそう", meaning = "경쟁"),
            VocabWord(language = "K-move 한자 1", word = "お祝い", furigana = "おいわい", meaning = "축하"),
            VocabWord(language = "K-move 한자 1", word = "今にも", furigana = "いまにも", meaning = "금세 · 당장이라도"),
            VocabWord(language = "K-move 한자 1", word = "貧乏", furigana = "びんぼう", meaning = "가난"),
            VocabWord(language = "K-move 한자 1", word = "残念", furigana = "ざんねん", meaning = "유감"),
            VocabWord(language = "K-move 한자 1", word = "合理", furigana = "ごうり", meaning = "합리"),
            VocabWord(language = "K-move 한자 1", word = "給食", furigana = "きゅうしょく", meaning = "급식"),
            VocabWord(language = "K-move 한자 1", word = "回答", furigana = "かいとう", meaning = "회답 · 응답"),
            VocabWord(language = "K-move 한자 1", word = "検討", furigana = "けんとう", meaning = "검토"),
            VocabWord(language = "K-move 한자 1", word = "経験", furigana = "けいけん", meaning = "경험"),
            VocabWord(language = "K-move 한자 1", word = "一休み", furigana = "ひとやすみ", meaning = "잠깐 쉼"),
            VocabWord(language = "K-move 한자 1", word = "名札", furigana = "なふだ", meaning = "명찰"),
            VocabWord(language = "K-move 한자 1", word = "夜明け", furigana = "よあけ", meaning = "새벽"),
            VocabWord(language = "K-move 한자 1", word = "今更", furigana = "いまさら", meaning = "새삼스럽게"),
            VocabWord(language = "K-move 한자 1", word = "多数", furigana = "たすう", meaning = "다수"),
            VocabWord(language = "K-move 한자 1", word = "郵便", furigana = "ゆうびん", meaning = "우편"),
            VocabWord(language = "K-move 한자 1", word = "後回し", furigana = "あとまわし", meaning = "뒤로 미룸"),
            VocabWord(language = "K-move 한자 1", word = "品物", furigana = "しなもの", meaning = "물건"),
            VocabWord(language = "K-move 한자 1", word = "区切り", furigana = "くぎり", meaning = "구분"),
            VocabWord(language = "K-move 한자 1", word = "器", furigana = "うつわ", meaning = "그릇"),
            VocabWord(language = "K-move 한자 1", word = "原因", furigana = "げんいん", meaning = "원인"),
            VocabWord(language = "K-move 한자 1", word = "恩返し", furigana = "おんがえし", meaning = "은혜 갚기"),
            VocabWord(language = "K-move 한자 1", word = "故に", furigana = "ゆえに", meaning = "그런 까닭으로"),
            VocabWord(language = "K-move 한자 1", word = "固定", furigana = "こてい", meaning = "고정"),
            VocabWord(language = "K-move 한자 1", word = "胡麻", furigana = "ごま", meaning = "참깨 (胡麻すり=아첨)"),
            VocabWord(language = "K-move 한자 1", word = "湖", furigana = "みずうみ", meaning = "호수"),
            VocabWord(language = "K-move 한자 1", word = "苦手", furigana = "にがて", meaning = "서툼 · 못함 · 거북함"),
            VocabWord(language = "K-move 한자 1", word = "苦情", furigana = "くじょう", meaning = "불평"),
            VocabWord(language = "K-move 한자 1", word = "若者", furigana = "わかもの", meaning = "젊은이"),
            VocabWord(language = "K-move 한자 1", word = "格別に", furigana = "かくべつに", meaning = "각별히"),
            VocabWord(language = "K-move 한자 1", word = "家路", furigana = "いえじ", meaning = "귀갓길"),
            VocabWord(language = "K-move 한자 1", word = "当日", furigana = "とうじつ", meaning = "당일"),
            VocabWord(language = "K-move 한자 1", word = "先日", furigana = "せんじつ", meaning = "지난번에"),
            VocabWord(language = "K-move 한자 1", word = "日付", furigana = "ひづけ", meaning = "날짜"),
            VocabWord(language = "K-move 한자 1", word = "お使い", furigana = "おつかい", meaning = "심부름"),
            VocabWord(language = "K-move 한자 1", word = "仲介", furigana = "ちゅうかい", meaning = "중개"),
            VocabWord(language = "K-move 한자 1", word = "充実", furigana = "じゅうじつ", meaning = "충실 (가득 참 · 알참)"),
            VocabWord(language = "K-move 한자 1", word = "洒落", furigana = "しゃれ", meaning = "익살 · 농담 (だじゃれ=썰렁 개그)")
        )
    }
}
