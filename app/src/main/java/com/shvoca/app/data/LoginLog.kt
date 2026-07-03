package com.shvoca.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

// 오프라인일 때 서버로 못 보낸 "앱 켠 시각"을 임시로 쌓아두는 큐. 온라인이 되면
// AppGate가 이 테이블을 통째로 서버에 올리고 성공한 행만 지운다 (LoginLog 관련 로직 참고).
@Entity(tableName = "login_logs")
data class LoginLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val loggedAtMillis: Long
)
