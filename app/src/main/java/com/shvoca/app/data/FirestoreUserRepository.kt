package com.shvoca.app.data

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await

// firebase/firestore.rules 문서 구조에 맞춘 실제 원격 저장소 구현체.
// config/app { enabled, maxUsers, registeredCount }, nicknames/{nickname} { createdAt }
class FirestoreUserRepository : RemoteUserRepository {
    private val db = FirebaseFirestore.getInstance()
    private val configRef = db.collection("config").document("app")
    private fun nicknameRef(nickname: String) = db.collection("nicknames").document(nickname)

    override suspend fun register(nickname: String): RegisterResult = try {
        val outcome = db.runTransaction { tx ->
            val config = tx.get(configRef)
            val enabled = config.getBoolean("enabled") ?: false
            val maxUsers = config.getLong("maxUsers") ?: 0L
            val registeredCount = config.getLong("registeredCount") ?: 0L

            when {
                !enabled -> "DISABLED"
                registeredCount >= maxUsers -> "QUOTA_FULL"
                tx.get(nicknameRef(nickname)).exists() -> "TAKEN"
                else -> {
                    tx.set(nicknameRef(nickname), mapOf("createdAt" to FieldValue.serverTimestamp()))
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
            else -> RegisterResult.Error("알 수 없는 오류가 발생했어요.")
        }
    } catch (e: Exception) {
        RegisterResult.Error(e.message ?: "등록에 실패했어요.")
    }

    override suspend fun verify(nickname: String): VerifyResult = try {
        val config = configRef.get().await()
        val enabled = config.getBoolean("enabled") ?: false
        if (!enabled) {
            VerifyResult.ServiceDisabled
        } else if (nicknameRef(nickname).get().await().exists()) {
            VerifyResult.Valid
        } else {
            VerifyResult.NotFound
        }
    } catch (e: Exception) {
        VerifyResult.Error(e.message ?: "확인에 실패했어요.")
    }
}
