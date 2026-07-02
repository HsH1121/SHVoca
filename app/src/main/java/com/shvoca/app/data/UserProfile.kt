package com.shvoca.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

// 기기당 한 행만 존재 (id 고정 0). 닉네임 등록 여부/값을 로컬에 보관한다.
@Entity(tableName = "user_profile")
data class UserProfile(
    @PrimaryKey val id: Int = 0,
    val nickname: String
)
