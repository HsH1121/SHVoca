package com.shvoca.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shvoca.app.data.FirestoreUserRepository
import com.shvoca.app.data.KanjiDatabase
import com.shvoca.app.data.LoginLog
import com.shvoca.app.data.RegisterResult
import com.shvoca.app.data.RemoteUserRepository
import com.shvoca.app.data.UserProfile
import com.shvoca.app.data.VerifyResult
import com.shvoca.app.ui.theme.*
import com.shvoca.app.util.getDeviceId
import com.shvoca.app.util.rememberIsOnline
import kotlinx.coroutines.launch

// 프로세스가 살아있는 동안 딱 한 번만 "앱 켠 시각"을 기록하기 위한 표시.
// 화면 회전 등으로 AppGate가 다시 컴포즈돼도 중복 기록되지 않도록 하고,
// 프로세스가 실제로 죽었다 다시 뜰 때만(콜드 스타트) 자연히 초기화된다.
private object AppOpenLogGuard {
    @Volatile var logged = false
}

// 오프라인 큐에 쌓인 로그인 시각들을 서버에 한 번에 올리고, 성공한 경우에만 로컬에서 지운다.
private suspend fun flushLoginLogs(
    db: KanjiDatabase,
    remoteRepo: RemoteUserRepository,
    nickname: String,
    deviceId: String
) {
    val dao = db.kanjiDao()
    val pending = dao.getLoginLogs()
    if (pending.isEmpty()) return
    if (remoteRepo.logAppOpens(nickname, deviceId, pending.map { it.loggedAtMillis })) {
        dao.deleteLoginLogs(pending.map { it.id })
    }
}

private sealed class GateState {
    object Loading : GateState()
    object NoNicknameOffline : GateState()
    data class NicknameEntry(val error: String? = null, val loading: Boolean = false) : GateState()
    object ServiceDisabled : GateState()
    object DeviceBlocked : GateState()
    data class Ready(val nickname: String, val canWrite: Boolean) : GateState()
}

// 앱 진입 게이트. 닉네임 등록 여부/서버 검증 결과에 따라 닉네임 입력 화면, 차단 화면,
// 실제 앱 화면(content) 중 하나를 보여준다. content에는 오프라인 시 단어/단어장 쓰기 기능을
// 막기 위한 canWrite 플래그가 전달된다.
@Composable
fun AppGate(
    remoteRepo: RemoteUserRepository = remember { FirestoreUserRepository() },
    content: @Composable (canWrite: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { KanjiDatabase.getInstance(context.applicationContext) }
    val deviceId = remember { getDeviceId(context) }
    val online by rememberIsOnline()

    var localNickname by remember { mutableStateOf<String?>(null) }
    var localBlocked by remember { mutableStateOf(false) }
    var localLoaded by remember { mutableStateOf(false) }
    var gate by remember { mutableStateOf<GateState>(GateState.Loading) }

    LaunchedEffect(Unit) {
        val profile = db.kanjiDao().getUserProfileOnce()
        localNickname = profile?.nickname
        localBlocked = profile?.blocked ?: false
        // 닉네임이 이미 등록된 상태에서 앱이 콜드 스타트될 때마다 켠 시각을 로컬 큐에 남긴다.
        // 온라인이면 아래 검증 LaunchedEffect가 곧바로 이 큐를 비워 서버로 올린다.
        if (profile?.nickname != null && !AppOpenLogGuard.logged) {
            AppOpenLogGuard.logged = true
            db.kanjiDao().insertLoginLog(LoginLog(loggedAtMillis = System.currentTimeMillis()))
        }
        localLoaded = true
    }

    // 온라인 상태나 로컬 닉네임이 바뀔 때마다(오프라인->온라인 전환 포함) 게이트 상태를 다시 계산.
    // 온라인일 때 서버가 기기 차단을 확인해주면 localBlocked를 로컬에도 남겨서, 이후 오프라인이어도
    // 그 값을 우선 적용해 차단이 풀리지 않도록 한다. 반대로 차단이 아닌 결과가 오면(verify는 차단
    // 여부를 제일 먼저 체크하므로, DeviceBlocked가 아니라는 것 자체가 "현재 차단 아님"의 확실한
    // 신호다) localBlocked를 즉시 해제한다.
    LaunchedEffect(localLoaded, localNickname, online) {
        if (!localLoaded) return@LaunchedEffect
        val nickname = localNickname
        if (nickname == null) {
            gate = if (online) GateState.NicknameEntry() else GateState.NoNicknameOffline
            return@LaunchedEffect
        }
        // 온라인이 될 때마다(콜드 스타트 시점 포함, 이후 오프라인->온라인 전환 시에도) 큐를 비운다.
        // 차단 검증과는 무관하게 동작해도 되는 부수 작업이라 결과를 기다리지 않고 흘려보낸다.
        if (online) scope.launch { flushLoginLogs(db, remoteRepo, nickname, deviceId) }
        if (!online) {
            gate = if (localBlocked) GateState.DeviceBlocked else GateState.Ready(nickname, canWrite = false)
            return@LaunchedEffect
        }

        suspend fun clearLocalBlockIfNeeded() {
            if (localBlocked) {
                localBlocked = false
                db.kanjiDao().setBlocked(false)
            }
        }

        gate = when (remoteRepo.verify(nickname, deviceId)) {
            VerifyResult.Valid -> {
                clearLocalBlockIfNeeded()
                GateState.Ready(nickname, canWrite = true)
            }
            VerifyResult.NotFound -> {
                clearLocalBlockIfNeeded()
                GateState.NicknameEntry(error = "등록 정보를 확인할 수 없어요. 닉네임을 다시 등록해주세요.")
            }
            VerifyResult.ServiceDisabled -> {
                clearLocalBlockIfNeeded()
                GateState.ServiceDisabled
            }
            VerifyResult.DeviceBlocked -> {
                if (!localBlocked) {
                    localBlocked = true
                    db.kanjiDao().setBlocked(true)
                }
                GateState.DeviceBlocked
            }
            is VerifyResult.Error -> {
                if (localBlocked) GateState.DeviceBlocked else GateState.Ready(nickname, canWrite = false)
            }
        }
    }

    fun submitNickname(name: String) {
        gate = GateState.NicknameEntry(loading = true)
        scope.launch {
            when (val result = remoteRepo.register(name, deviceId)) {
                RegisterResult.Success -> {
                    db.kanjiDao().setUserProfile(UserProfile(nickname = name))
                    localNickname = name
                }
                RegisterResult.AlreadyTaken -> gate = GateState.NicknameEntry(error = "이미 사용 중인 닉네임이에요.")
                RegisterResult.QuotaFull -> gate = GateState.NicknameEntry(error = "등록 가능한 인원이 가득 찼어요.")
                RegisterResult.ServiceDisabled -> gate = GateState.ServiceDisabled
                RegisterResult.DeviceBlocked -> gate = GateState.DeviceBlocked
                is RegisterResult.Error -> gate = GateState.NicknameEntry(error = result.message)
            }
        }
    }

    when (val state = gate) {
        GateState.Loading -> LoadingScreen()
        GateState.NoNicknameOffline -> BlockedScreen(
            title = "인터넷 연결이 필요해요",
            message = "처음 사용하려면 인터넷에 연결한 뒤 닉네임을 등록해야 해요."
        )
        GateState.ServiceDisabled -> BlockedScreen(
            title = "서비스를 이용할 수 없어요",
            message = "현재 이용이 제한되어 있어요."
        )
        GateState.DeviceBlocked -> BlockedScreen(
            title = "이용이 제한된 기기예요",
            message = "이 기기는 서비스 이용이 제한되었어요."
        )
        is GateState.NicknameEntry -> NicknameEntryScreen(
            error = state.error,
            loading = state.loading,
            onSubmit = { submitNickname(it) }
        )
        is GateState.Ready -> content(state.canWrite)
    }
}

@Composable
private fun LoadingScreen() {
    Box(
        modifier = Modifier.fillMaxSize().background(Paper),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(color = Gold)
    }
}

@Composable
private fun BlockedScreen(title: String, message: String) {
    Box(
        modifier = Modifier.fillMaxSize().background(Paper).padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(10.dp))
            Text(message, color = Muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun NicknameEntryScreen(error: String?, loading: Boolean, onSubmit: (String) -> Unit) {
    var nickname by remember { mutableStateOf("") }

    Box(
        modifier = Modifier.fillMaxSize().background(Paper).padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text("닉네임을 등록해주세요", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(6.dp))
            Text("처음 사용하기 전에 닉네임 등록이 필요해요.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = nickname,
                onValueChange = { nickname = it },
                singleLine = true,
                placeholder = { Text("닉네임 입력", color = Muted, fontSize = 14.sp) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Gold, unfocusedBorderColor = Line,
                    focusedTextColor = Ink, unfocusedTextColor = Ink,
                    cursorColor = Gold,
                    focusedContainerColor = Paper, unfocusedContainerColor = Paper
                )
            )
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(error, color = Red, fontSize = 13.sp)
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { if (nickname.isNotBlank()) onSubmit(nickname.trim()) },
                enabled = !loading && nickname.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                if (loading) {
                    CircularProgressIndicator(color = Paper, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text("등록", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
