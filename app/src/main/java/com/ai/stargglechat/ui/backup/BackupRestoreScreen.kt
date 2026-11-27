package com.ai.stargglechat.ui.backup

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.stargglechat.MainActivity
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.ui.aiitem.rememberThemeColors
import com.ai.stargglechat.ui.common.OfflineBanner
import com.ai.stargglechat.ui.util.findActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupRestoreScreen(
    viewModel: BackupRestoreViewModel,
    onNavigateBack: () -> Unit
) {
    val colors = rememberThemeColors()
    val context = LocalContext.current

    val isWorking by viewModel.isWorking.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val restoreCompleted by viewModel.restoreCompleted.collectAsState()
    val rooms by viewModel.rooms.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.loadRooms()
    }

    var pendingWorkRoomId by remember { mutableStateOf<String?>(null) }

    var includeImages by remember { mutableStateOf(true) }
    var usePassword by remember { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    var passwordConfirm by remember { mutableStateOf("") }

    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var restoreNeedsPassword by remember { mutableStateOf(false) }
    var showRestorePasswordDialog by remember { mutableStateOf(false) }
    var restorePassword by remember { mutableStateOf("") }
    var showRestoreConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            viewModel.clearToast()
        }
    }

    LaunchedEffect(restoreCompleted) {
        if (!restoreCompleted) return@LaunchedEffect
        val activity = context.findActivity() ?: return@LaunchedEffect
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
            )
        )
        activity.finish()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        viewModel.exportFull(
            uri = uri,
            password = if (usePassword) password else null,
            includeImages = includeImages
        )
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        viewModel.checkEncrypted(uri) { encrypted ->
            pendingRestoreUri = uri
            restoreNeedsPassword = encrypted
            if (encrypted) {
                restorePassword = ""
                showRestorePasswordDialog = true
            } else {
                showRestoreConfirm = true
            }
        }
    }

    val workExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val roomId = pendingWorkRoomId
        if (uri != null && roomId != null) {
            viewModel.exportWork(uri, roomId)
        }
    }

    val workImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importWork(it) }
    }

    fun beginExport() {
        if (isWorking) return
        if (usePassword) {
            if (password.length < 4) {
                Toast.makeText(context, AppLocale.string(R.string.backup_password_min_length), Toast.LENGTH_SHORT).show()
                return
            }
            if (password != passwordConfirm) {
                Toast.makeText(context, AppLocale.string(R.string.item_password_mismatch), Toast.LENGTH_SHORT).show()
                return
            }
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        exportLauncher.launch("starggle_backup_$stamp.scbak")
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.settings_data_section_title), color = colors.onBackground, fontWeight = FontWeight.Bold)
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.Default.ArrowBackIosNew,
                            contentDescription = stringResource(R.string.settings_back),
                            tint = colors.onBackground
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(
                    Brush.verticalGradient(
                        listOf(colors.backgroundStart, colors.backgroundEnd)
                    )
                )
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            OfflineBanner()
            Spacer(modifier = Modifier.height(12.dp))

            SectionCard(
                title = stringResource(R.string.backup_full_title),
                description = stringResource(R.string.backup_full_desc),
                colors = colors
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.backup_include_images),
                        color = colors.onBackground,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = includeImages, onCheckedChange = { includeImages = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.backup_use_password),
                        color = colors.onBackground,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = usePassword,
                        onCheckedChange = { usePassword = it }
                    )
                }
                if (usePassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.backup_password_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                        colors = backupFieldColors(colors)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = passwordConfirm,
                        onValueChange = { passwordConfirm = it },
                        label = { Text(stringResource(R.string.auth_password_repeat)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                        colors = backupFieldColors(colors)
                    )
                } else {
                    Text(
                        stringResource(R.string.backup_unencrypted_warning),
                        color = colors.error.copy(alpha = 0.9f),
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { beginExport() },
                    enabled = !isWorking,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.backup_export_full), fontWeight = FontWeight.Bold)
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { restoreLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) },
                    enabled = !isWorking,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                    border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.backup_restore_from))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            SectionCard(
                title = stringResource(R.string.backup_work_title),
                description = stringResource(R.string.backup_work_desc),
                colors = colors
            ) {
                if (rooms.isEmpty()) {
                    Text(
                        stringResource(R.string.backup_no_rooms),
                        color = colors.onSurface.copy(alpha = 0.7f),
                        fontSize = 13.sp
                    )
                } else {
                    rooms.take(20).forEach { room ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                // 「未命名作品」是 ViewModel 侧的 DB 兜底哨兵（同时进导出文件名，
                                // 不能改存储值），仅显示层映射为当前 locale 文案
                                if (room.name == "未命名作品") stringResource(R.string.backup_unnamed_work) else room.name,
                                color = colors.onBackground,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                enabled = !isWorking,
                                onClick = {
                                    pendingWorkRoomId = room.roomId
                                    val safe = room.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                                    workExportLauncher.launch("$safe.scwork")
                                }
                            ) {
                                Text(stringResource(R.string.backup_export), color = colors.accent)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { workImportLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) },
                    enabled = !isWorking,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                    border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.backup_import_work))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            SectionCard(
                title = stringResource(R.string.backup_restore_notice_title),
                description = stringResource(R.string.backup_restore_notice_desc),
                colors = colors
            ) {
                Text(
                    stringResource(R.string.backup_restore_restart_note),
                    color = colors.onSurface.copy(alpha = 0.75f),
                    fontSize = 13.sp
                )
            }

            if (isWorking) {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surface.copy(alpha = 0.6f)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            progress?.stage ?: stringResource(R.string.backup_working),
                            color = colors.onBackground,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.accent
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showRestorePasswordDialog) {
        var localPassword by remember { mutableStateOf(restorePassword) }
        AlertDialog(
            onDismissRequest = { showRestorePasswordDialog = false },
            containerColor = colors.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text(stringResource(R.string.backup_enter_password_title), color = colors.onBackground) },
            text = {
                OutlinedTextField(
                    value = localPassword,
                    onValueChange = { localPassword = it },
                    label = { Text(stringResource(R.string.auth_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = backupFieldColors(colors)
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (localPassword.isBlank()) {
                            Toast.makeText(context, AppLocale.string(R.string.backup_password_required), Toast.LENGTH_SHORT).show()
                        } else {
                            restorePassword = localPassword
                            showRestorePasswordDialog = false
                            showRestoreConfirm = true
                        }
                    }
                ) { Text(stringResource(R.string.backup_next), color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showRestorePasswordDialog = false }) {
                    Text(stringResource(R.string.common_cancel), color = colors.onBackground)
                }
            }
        )
    }

    if (showRestoreConfirm) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirm = false },
            containerColor = colors.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text(stringResource(R.string.backup_overwrite_title), color = colors.onBackground, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    stringResource(R.string.backup_overwrite_body),
                    color = colors.onSurface,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestoreConfirm = false
                        val uri = pendingRestoreUri
                        if (uri != null) {
                            viewModel.restoreFull(
                                uri = uri,
                                password = if (restoreNeedsPassword) restorePassword else null
                            )
                        }
                    }
                ) {
                    Text(stringResource(R.string.backup_confirm_restore), color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirm = false }) {
                    Text(stringResource(R.string.common_cancel), color = colors.onBackground)
                }
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    description: String,
    colors: com.ai.stargglechat.ui.aiitem.ThemeColors,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.55f)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, color = colors.onBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                description,
                color = colors.onSurface.copy(alpha = 0.75f),
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun backupFieldColors(colors: com.ai.stargglechat.ui.aiitem.ThemeColors) =
    OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.onBackground,
        unfocusedTextColor = colors.onBackground,
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f),
        focusedLabelColor = colors.accent,
        unfocusedLabelColor = colors.onSurface.copy(alpha = 0.6f)
    )
