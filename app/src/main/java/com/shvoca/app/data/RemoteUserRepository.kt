package com.shvoca.app.data

sealed class RegisterResult {
    object Success : RegisterResult()
    object AlreadyTaken : RegisterResult()
    object QuotaFull : RegisterResult()
    object ServiceDisabled : RegisterResult()
    object DeviceBlocked : RegisterResult()
    data class Error(val message: String) : RegisterResult()
}

sealed class VerifyResult {
    object Valid : VerifyResult()
    object NotFound : VerifyResult()
    object ServiceDisabled : VerifyResult()
    object DeviceBlocked : VerifyResult()
    data class Error(val message: String) : VerifyResult()
}

// 원격(서버) 사용자 저장소. Firebase Firestore 연동 전까지는 StubRemoteUserRepository로 대체해서
// 게이트 로직/화면을 먼저 검증하고, 나중에 실제 Firestore 구현체로 교체한다.
interface RemoteUserRepository {
    suspend fun register(nickname: String, deviceId: String): RegisterResult
    suspend fun verify(nickname: String, deviceId: String): VerifyResult
}

// TODO: Firebase Firestore 연동 완료 후 FirestoreUserRepository로 교체
class StubRemoteUserRepository : RemoteUserRepository {
    override suspend fun register(nickname: String, deviceId: String): RegisterResult = RegisterResult.Success
    override suspend fun verify(nickname: String, deviceId: String): VerifyResult = VerifyResult.Valid
}
