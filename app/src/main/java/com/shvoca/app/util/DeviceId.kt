package com.shvoca.app.util

import android.content.Context
import android.provider.Settings

// ANDROID_ID: 앱 서명키+기기 조합으로 고정되는 값이라 앱을 지웠다 다시 깔아도 동일하게 유지된다
// (기기 초기화하면 바뀜). 별도 권한 없이 기기 단위 차단 판별용 식별자로 쓰기 적당하다.
fun getDeviceId(context: Context): String =
    Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
