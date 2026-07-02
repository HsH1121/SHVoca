package com.shvoca.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

// 기기당 한 행만 존재 (id 고정 0). 닉네임 등록 여부/값을 로컬에 보관한다.
// blocked: 온라인 상태에서 서버가 기기 차단을 확인해줬을 때 로컬에도 남겨두는 값.
// 이후 오프라인이어도 이 값을 우선 확인해서 차단을 계속 적용한다 (AppGate.kt 참고).
@Entity(tableName = "user_profile")
data class UserProfile(
    @PrimaryKey val id: Int = 0,
    val nickname: String,
    val blocked: Boolean = false
)
