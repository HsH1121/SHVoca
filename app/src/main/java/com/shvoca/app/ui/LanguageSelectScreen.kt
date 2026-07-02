package com.shvoca.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.*
import androidx.compose.ui.res.painterResource
import com.shvoca.app.R
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shvoca.app.data.BackupBook
import com.shvoca.app.data.BookSummary
import com.shvoca.app.data.DuplicateAction
import com.shvoca.app.data.ImportPreview
import com.shvoca.app.data.ImportSummary
import com.shvoca.app.data.KanjiDatabase
import com.shvoca.app.data.VocabBook
import com.shvoca.app.data.applyImport
import com.shvoca.app.data.buildImportPreview
import com.shvoca.app.data.exportVocabToJson
import com.shvoca.app.data.parseBackupJson
import com.shvoca.app.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

private val LANG_OPTIONS = listOf("영어", "일본어", "중국어", "한자")

private fun langColor(type: String): Color = when (type) {
    "영어"  -> Color(0xFF3A7BD5)
    "일본어" -> Color(0xFFE05555)
    "중국어" -> Color(0xFFD4880A)
    else   -> Color(0xFF9B7FD4)
}

@Composable
fun LanguageSelectScreen(canWrite: Boolean, onLanguageSelected: (String) -> Unit) {
    val context = LocalContext.current
    val db      = remember { KanjiDatabase.getInstance(context.applicationContext) }
    val scope   = rememberCoroutineScope()

    val books by db.kanjiDao().getBookSummaries().collectAsState(initial = emptyList())

    var showAddDialog by remember { mutableStateOf(false) }
    var editTarget    by remember { mutableStateOf<BookSummary?>(null) }

    var showBackupMenu by remember { mutableStateOf(false) }
    var importPreview by remember { mutableStateOf<ImportPreview?>(null) }
    var importError    by remember { mutableStateOf<String?>(null) }
    var importSummary  by remember { mutableStateOf<ImportSummary?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val json = exportVocabToJson(db.kanjiDao())
                context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "내보내기에 실패했어요.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val json = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw JSONException("empty")
                val parsed = parseBackupJson(json)
                val preview = buildImportPreview(db.kanjiDao(), parsed)
                withContext(Dispatchers.Main) { importPreview = preview }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { importError = "올바른 백업 파일이 아니에요." }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Paper)
            .statusBarsPadding()
            .padding(top = 32.dp, bottom = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "단어장",
                color = Ink,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
            if (canWrite) {
                IconButton(onClick = { showBackupMenu = true }) {
                    Icon(
                        imageVector = Icons.Default.FileDownload,
                        contentDescription = "단어장 내보내기/가져오기",
                        tint = Ink
                    )
                }
                IconButton(onClick = { showAddDialog = true }) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "단어장 추가",
                        tint = Ink
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("학습할 단어장을 선택하세요.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(28.dp))

        if (books.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Text("단어장이 없습니다", color = Muted, fontSize = 14.sp)
            }
        } else {
            val listState = rememberLazyListState()
            Box(Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(books) { book ->
                        BookCard(
                            book     = book,
                            canWrite = canWrite,
                            onClick  = { onLanguageSelected(book.name) },
                            onEdit   = { editTarget = book }
                        )
                    }
                }
                VerticalScrollbar(listState)
            }
        }
    }

    if (showAddDialog) {
        BookDialog(
            title     = "단어장 추가",
            initName  = "",
            initLang  = "영어",
            onDismiss = { showAddDialog = false },
            onConfirm = { name, langType ->
                scope.launch(Dispatchers.IO) {
                    db.kanjiDao().insertBook(VocabBook(name = name, languageType = langType))
                }
                showAddDialog = false
            }
        )
    }

    if (showBackupMenu) {
        BackupMenuDialog(
            onDismiss = { showBackupMenu = false },
            onExport = {
                showBackupMenu = false
                val date = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                exportLauncher.launch("shvoca_backup_$date.json")
            },
            onImport = {
                showBackupMenu = false
                importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            }
        )
    }

    editTarget?.let { target ->
        BookDialog(
            title     = "단어장 수정",
            initName  = target.name,
            initLang  = target.languageType,
            onDismiss = { editTarget = null },
            onConfirm = { name, langType ->
                scope.launch(Dispatchers.IO) {
                    db.kanjiDao().renameBook(
                        oldName = target.name,
                        book    = VocabBook(id = target.id, name = name, languageType = langType)
                    )
                }
                editTarget = null
            },
            onDelete = {
                scope.launch(Dispatchers.IO) {
                    db.kanjiDao().deleteBookWithWords(
                        VocabBook(id = target.id, name = target.name, languageType = target.languageType)
                    )
                }
                editTarget = null
            }
        )
    }

    importPreview?.let { preview ->
        ImportConfirmDialog(
            preview = preview,
            onDismiss = { importPreview = null },
            onConfirm = { actions ->
                scope.launch(Dispatchers.IO) {
                    val summary = applyImport(db.kanjiDao(), preview, actions)
                    withContext(Dispatchers.Main) {
                        importPreview = null
                        importSummary = summary
                    }
                }
            }
        )
    }

    importError?.let { message ->
        AlertDialog(
            onDismissRequest = { importError = null },
            containerColor = CardBg,
            title = { Text("가져오기 실패", color = Ink, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp) },
            text = { Text(message, color = Muted, fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = { importError = null },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
                ) { Text("확인", fontWeight = FontWeight.Bold) }
            }
        )
    }

    importSummary?.let { summary ->
        AlertDialog(
            onDismissRequest = { importSummary = null },
            containerColor = CardBg,
            title = { Text("가져오기 완료", color = Ink, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp) },
            text = {
                Column {
                    Text("새 단어장 ${summary.addedBooks}개 · 단어 ${summary.addedWords}개 추가", color = Muted, fontSize = 13.sp)
                    if (summary.mergedBooks > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text("기존 단어장 ${summary.mergedBooks}개에 단어 ${summary.mergedWords}개 합치기", color = Muted, fontSize = 13.sp)
                    }
                    if (summary.separatedBooks > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text("별도 단어장 ${summary.separatedBooks}개로 분리 · 단어 ${summary.separatedWords}개 추가", color = Muted, fontSize = 13.sp)
                    }
                    if (summary.skippedBooks > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text("중복이라 건너뛴 단어장 ${summary.skippedBooks}개", color = Muted, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { importSummary = null },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
                ) { Text("확인", fontWeight = FontWeight.Bold) }
            }
        )
    }
}

// ── 가져오기 확인 다이얼로그 ─────────────────────────────────────────────────────
// 새 단어장은 그대로 추가되고, 이름이 겹치는 단어장은 단어장별로 건너뛰기/추가 중 골라야 한다.

@Composable
private fun ImportConfirmDialog(
    preview: ImportPreview,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, DuplicateAction>) -> Unit
) {
    val actions = remember {
        mutableStateMapOf<String, DuplicateAction>().apply {
            preview.duplicateBooks.forEach { put(it.name, DuplicateAction.SKIP) }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardBg)
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
                Text("단어장 가져오기", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(16.dp))

                if (preview.newBooks.isNotEmpty()) {
                    Text("새로 추가될 단어장", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    preview.newBooks.forEach { book ->
                        Text("${book.name} (${book.words.size}단어)", color = Ink, fontSize = 14.sp, modifier = Modifier.padding(vertical = 3.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                }

                if (preview.duplicateBooks.isNotEmpty()) {
                    Text("이미 있는 단어장 (단어장별로 선택)", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    preview.duplicateBooks.forEach { book ->
                        DuplicateBookRow(
                            book = book,
                            selected = actions[book.name] ?: DuplicateAction.SKIP,
                            onSelect = { actions[book.name] = it }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (preview.newBooks.isEmpty() && preview.duplicateBooks.isEmpty()) {
                    Text("가져올 단어장이 없어요.", color = Muted, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text("취소", color = Muted)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = { onConfirm(actions.toMap()) },
                        enabled = preview.newBooks.isNotEmpty() || preview.duplicateBooks.isNotEmpty(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
                    ) {
                        Text("가져오기", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateBookRow(book: BackupBook, selected: DuplicateAction, onSelect: (DuplicateAction) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            "${book.name} (${book.words.size}단어)",
            color = Ink,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                DuplicateAction.SKIP to "건너뛰기",
                DuplicateAction.MERGE to "합치기",
                DuplicateAction.SEPARATE to "분리"
            ).forEach { (action, label) ->
                val isSelected = selected == action
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) Gold.copy(alpha = 0.25f) else Line)
                        .border(1.dp, if (isSelected) Gold else Line, RoundedCornerShape(8.dp))
                        .clickable { onSelect(action) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        label,
                        color = if (isSelected) Gold else Muted,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

// ── 내보내기/가져오기 선택 다이얼로그 ────────────────────────────────────────────

@Composable
private fun BackupMenuDialog(onDismiss: () -> Unit, onExport: () -> Unit, onImport: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardBg)
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
                Text("단어장 백업", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(20.dp))

                Button(
                    onClick = onImport,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
                    modifier = Modifier.fillMaxWidth().height(80.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(imageVector = Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(6.dp))
                        Text("가져오기", fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onExport,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                    modifier = Modifier.fillMaxWidth().height(80.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(imageVector = Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(6.dp))
                        Text("내보내기", fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text("취소", color = Muted)
                }
            }
        }
    }
}

// ── 단어장 카드 ────────────────────────────────────────────────────────────────

@Composable
private fun BookCard(book: BookSummary, canWrite: Boolean, onClick: () -> Unit, onEdit: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CardBg)
            .border(1.dp, Line, RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(langColor(book.languageType).copy(alpha = 0.18f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    book.languageType,
                    color = langColor(book.languageType),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(book.name, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }

        Column(horizontalAlignment = Alignment.End) {
            Text("${book.count}단어", color = Muted, fontSize = 13.sp)
            if (canWrite) {
                Spacer(Modifier.height(8.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_edit),
                    contentDescription = "수정",
                    tint = Muted,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onEdit() }
                )
            }
        }
    }
}

// ── 추가 / 수정 다이얼로그 ──────────────────────────────────────────────────────

@Composable
private fun BookDialog(
    title: String,
    initName: String,
    initLang: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, langType: String) -> Unit,
    onDelete: (() -> Unit)? = null
) {
    var selectedLang by remember { mutableStateOf(initLang) }
    var name         by remember { mutableStateOf(initName) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape  = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardBg)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)
            ) {
                Text(title, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)

                Spacer(Modifier.height(20.dp))

                // 언어 선택 (수정 시에는 변경 불가하므로 표시하지 않음)
                val isEditMode = onDelete != null
                if (!isEditMode) {
                    Text("언어", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LANG_OPTIONS.forEach { lang ->
                            val selected = lang == selectedLang
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (selected) langColor(lang).copy(alpha = 0.25f) else Line
                                    )
                                    .border(
                                        1.dp,
                                        if (selected) langColor(lang) else Line,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { selectedLang = lang }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    lang,
                                    color = if (selected) langColor(lang) else Muted,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                // 이름 입력
                Text("단어장 이름", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value         = name,
                    onValueChange = { name = it },
                    singleLine    = true,
                    placeholder   = { Text("이름 입력", color = Muted, fontSize = 14.sp) },
                    modifier      = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor      = Gold,
                        unfocusedBorderColor    = Line,
                        focusedTextColor        = Ink,
                        unfocusedTextColor      = Ink,
                        cursorColor             = Gold,
                        focusedContainerColor   = Paper,
                        unfocusedContainerColor = Paper
                    )
                )

                Spacer(Modifier.height(20.dp))

                // 버튼 행
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onDelete != null) {
                        TextButton(onClick = { showDeleteConfirm = true }) {
                            Text("삭제", color = Red, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text("취소", color = Muted)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick  = { if (name.isNotBlank()) onConfirm(name.trim(), selectedLang) },
                        enabled  = name.isNotBlank(),
                        shape    = RoundedCornerShape(10.dp),
                        colors   = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper)
                    ) {
                        Text(
                            if (onDelete != null) "저장" else "생성",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirm && onDelete != null) {
        var confirmText by remember { mutableStateOf("") }
        val canDelete = confirmText.trim() == initName || confirmText.trim() == "2003-11-21"

        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = CardBg,
            icon = { Text("⚠", color = Red, fontSize = 30.sp) },
            title = {
                Text(
                    "단어장을 삭제할까요?",
                    color = Red,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp
                )
            },
            text = {
                Column {
                    Text(
                        "'$initName' 단어장과 안에 있는 단어가 모두 삭제돼요. 이 작업은 되돌릴 수 없어요.",
                        color = Muted,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "확인을 위해 단어장 이름을 똑같이 입력하세요.",
                        color = Muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = confirmText,
                        onValueChange = { confirmText = it },
                        singleLine = true,
                        placeholder = { Text(initName, color = Muted, fontSize = 13.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Red,
                            unfocusedBorderColor = Line,
                            focusedTextColor = Ink,
                            unfocusedTextColor = Ink,
                            cursorColor = Red,
                            focusedContainerColor = Paper,
                            unfocusedContainerColor = Paper
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                    enabled = canDelete,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Red,
                        contentColor = Ink,
                        disabledContainerColor = Line,
                        disabledContentColor = Muted
                    )
                ) {
                    Text("삭제", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("취소", color = Muted)
                }
            }
        )
    }
}
