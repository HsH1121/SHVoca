package com.shvoca.app.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import java.util.Date

// firebase/firestore.rules 문서 구조에 맞춘 실제 원격 저장소 구현체.
// config/app { enabled, maxUsers, registeredCount }, nicknames/{nickname} { createdAt, deviceId }
// blockedDevices/{deviceId} 문서 존재 자체가 "차단된 기기"의 증거 (콘솔에서만 생성/삭제 가능).
class FirestoreUserRepository : RemoteUserRepository {
    private val db = FirebaseFirestore.getInstance()
    private val configRef = db.collection("config").document("app")
    private fun nicknameRef(nickname: String) = db.collection("nicknames").document(nickname)
    private fun blockedDeviceRef(deviceId: String) = db.collection("blockedDevices").document(deviceId)
    private fun loginLogsRef(nickname: String) = nicknameRef(nickname).collection("loginLogs")

    override suspend fun register(nickname: String, deviceId: String): RegisterResult = try {
        val outcome = db.runTransaction { tx ->
            val config = tx.get(configRef)
            val enabled = config.getBoolean("enabled") ?: false
            val maxUsers = config.getLong("maxUsers") ?: 0L
            val registeredCount = config.getLong("registeredCount") ?: 0L
            val blocked = tx.get(blockedDeviceRef(deviceId)).exists()

            when {
                blocked -> "DEVICE_BLOCKED"
                !enabled -> "DISABLED"
                registeredCount >= maxUsers -> "QUOTA_FULL"
                tx.get(nicknameRef(nickname)).exists() -> "TAKEN"
                else -> {
                    tx.set(nicknameRef(nickname), mapOf("createdAt" to FieldValue.serverTimestamp(), "deviceId" to deviceId))
                    tx.update(configRef, "registeredCount", registeredCount + 1)
                    "OK"
                }
            }
        }.await()

        when (outcome) {
            "OK" -> RegisterResult.Success
            "TAKEN" -> RegisterResult.AlreadyTaken
            "QUOTA_FULL" -> RegisterResult.QuotaFull
            "DISABLED" -> RegisterResult.ServiceDisabled
            "DEVICE_BLOCKED" -> RegisterResult.DeviceBlocked
            else -> RegisterResult.Error("알 수 없는 오류가 발생했어요.")
        }
    } catch (e: Exception) {
        RegisterResult.Error(e.message ?: "등록에 실패했어요.")
    }

    override suspend fun verify(nickname: String, deviceId: String): VerifyResult = try {
        if (blockedDeviceRef(deviceId).get().await().exists()) {
            VerifyResult.DeviceBlocked
        } else {
            val config = configRef.get().await()
            val enabled = config.getBoolean("enabled") ?: false
            if (!enabled) {
                VerifyResult.ServiceDisabled
            } else {
                val nicknameDoc = nicknameRef(nickname).get().await()
                // 닉네임이 존재해도 등록 당시 저장된 deviceId와 다르면(다른 기기가 로컬에
                // 남의 닉네임을 심어놓은 경우 등) 남의 계정으로 인정하지 않는다.
                if (nicknameDoc.exists() && nicknameDoc.getString("deviceId") == deviceId) {
                    VerifyResult.Valid
                } else {
                    VerifyResult.NotFound
                }
            }
        }
    } catch (e: Exception) {
        VerifyResult.Error(e.message ?: "확인에 실패했어요.")
    }

    // nicknames/{nickname}/loginLogs 서브컬렉션에 쌓는다 — 최상위 컬렉션으로 두면 nicknames처럼
    // 공개 조회(read: true)가 필요할 일이 없는데도 굳이 따로 관리해야 해서, 유저 문서에 딸린
    // 서브컬렉션으로 둬서 콘솔에서도 해당 유저 문서 아래 바로 보이게 했다.
    // 여러 시각을 한 번의 배치로 올린다 — 일부만 성공하는 경우를 피해 호출부가
    // "전부 성공했을 때만 로컬 큐 삭제"를 단순하게 판단할 수 있게 한다.
    override suspend fun logAppOpens(nickname: String, deviceId: String, loggedAtMillis: List<Long>): Boolean {
        if (loggedAtMillis.isEmpty()) return true
        return try {
            val batch = db.batch()
            val logsRef = loginLogsRef(nickname)
            loggedAtMillis.forEach { millis ->
                // 문서 ID를 무작위 대신 시각(밀리초)으로 줘서, 콘솔에서 별도 정렬 없이도
                // 문서 ID(=기본 정렬 기준) 순서가 곧 로그인 시각 순서가 되게 한다.
                batch.set(logsRef.document(millis.toString()), mapOf(
                    "deviceId" to deviceId,
                    "loggedAt" to Timestamp(Date(millis))
                ))
            }
            batch.commit().await()
            true
        } catch (e: Exception) {
            false
        }
    }
}
