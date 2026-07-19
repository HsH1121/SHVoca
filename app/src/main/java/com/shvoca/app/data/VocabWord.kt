package com.shvoca.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "vocab_words")
data class VocabWord(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val language: String,
    val word: String,
    val reading: String?,
    val meaning: String,
    val bookmarked: Boolean = false,
    val variant: String? = null,
    val memo: String = "",
    val sortOrder: Int = 0
)

data class LanguageSummary(val language: String, val count: Int)
