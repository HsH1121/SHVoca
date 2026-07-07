package com.shvoca.app.util

import android.content.Context

private const val PREFS_NAME = "vocab_card_playback"
private const val KEY_SPEED_INDEX = "speed_index"
private const val KEY_INTERVAL_INDEX = "interval_index"

// 단어카드 화면의 배속/간격 슬라이더 값을 화면 재진입/앱 재시작 후에도 유지하기 위한 저장소.
object CardPlaybackPrefs {
    fun getSpeedIndex(context: Context, default: Int): Int =
        prefs(context).getInt(KEY_SPEED_INDEX, default)

    fun setSpeedIndex(context: Context, index: Int) {
        prefs(context).edit().putInt(KEY_SPEED_INDEX, index).apply()
    }

    fun getIntervalIndex(context: Context, default: Int): Int =
        prefs(context).getInt(KEY_INTERVAL_INDEX, default)

    fun setIntervalIndex(context: Context, index: Int) {
        prefs(context).edit().putInt(KEY_INTERVAL_INDEX, index).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
