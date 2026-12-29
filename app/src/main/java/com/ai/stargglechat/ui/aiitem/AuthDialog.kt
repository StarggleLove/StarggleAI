package com.ai.stargglechat.ui.aiitem

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.ai.stargglechat.R

@Composable
fun AuthDialog(
    isLogin: Boolean,
    codeCountdown: Int,
    onToggleMode: () -> Unit,
    onLogin: (String, String) -> Unit,
    onRegister: (String, String, String, String, String) -> Unit,
    onSendVerificationCode: (String) -> Unit,
    onDismiss: () -> Unit,
    colors: ThemeColors
) {
    var loginEmail by remember { mutableStateOf("") }
    var loginPassword by remember { mutableStateOf("") }

    var regEmail by remember { mutableStateOf("") }
    var regPassword by remember { mutableStateOf("") }
    var regNickname by remember { mutableStateOf("") }
    var regPasswordRepeat by remember { mutableStateOf("") }
    var regVerificationCode by remember { mutableStateOf("") }
    var agreeTerms by remember { mutableStateOf(false) }

    // 验证码倒计时由 ViewModel 维护（关闭弹窗后重新打开仍保持剩余秒数）
    val isCounting = codeCountdown > 0

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (isLogin) stringResource(R.string.auth_login_title) else stringResource(R.string.auth_register_title),
                    color = colors.onBackground,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.auth_close),
                        tint = colors.onBackground.copy(alpha = 0.7f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isLogin) {
                    // 登录：邮箱
                    OutlinedTextField(
                        value = loginEmail,
                        onValueChange = { loginEmail = it },
                        label = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.auth_email), color = colors.onSurface.copy(alpha = 0.7f))
                                Text("*", color = Color.Red)
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onBackground,
                            unfocusedTextColor = colors.onBackground,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    // 登录：密码
                    OutlinedTextField(
                        value = loginPassword,
                        onValueChange = { loginPassword = it },
                        label = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.auth_password), color = colors.onSurface.copy(alpha = 0.7f))
                                Text("*", color = Color.Red)
                            }
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onBackground,
                            unfocusedTextColor = colors.onBackground,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    // 注册：邮箱
                    OutlinedTextField(
                        value = regEmail,
                        onValueChange = { regEmail = it },
                        label = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.auth_email), color = colors.onSurface.copy(alpha = 0.7f))
                                Text("*", color = Color.Red)
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onBackground,
                            unfocusedTextColor = colors.onBackground,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    )
                    // 注册：验证码 + 发送按钮
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = regVerificationCode,
                            onValueChange = { regVerificationCode = it },
                            label = {
                                Text(stringResource(R.string.auth_verification_code), color = colors.onSurface.copy(alpha = 0.7f))
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = colors.onBackground,
                                unfocusedTextColor = colors.onBackground,
                                focusedBorderColor = colors.accent,
                                unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (!isCounting && regEmail.isNotBlank()) {
                                    onSendVerificationCode(regEmail)
                                }
                            },
                            enabled = !isCounting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                disabledContainerColor = colors.onSurface.copy(alpha = 0.3f)
                            ),
                            modifier = Modifier.height(56.dp)
                        ) {
                            Text(
                                if (isCounting) stringResource(R.string.auth_code_countdown, codeCountdown) else stringResource(R.string.auth_get_code),
                                fontSize = 13.sp,
                                color = if (isCounting) colors.onSurface.copy(alpha = 0.5f) else Color.White
                            )
                        }
                    }
                    // 注册：密码
                    OutlinedTextField(
                        value = regPassword,
                        onValueChange = { regPassword = it },
                        label = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.auth_password), color = colors.onSurface.copy(alpha = 0.7f))
                                Text("*", color = Color.Red)
                            }
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onBackground,
                            unfocusedTextColor = colors.onBackground,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    )
                    // 注册：再次输入密码
                    OutlinedTextField(
                        value = regPasswordRepeat,
                        onValueChange = { regPasswordRepeat = it },
                        label = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.auth_password_repeat), color = colors.onSurface.copy(alpha = 0.7f))
                                Text("*", color = Color.Red)
                            }
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onBackground,
                            unfocusedTextColor = colors.onBackground,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    )
                    // 注册：昵称（选填）
                    OutlinedTextField(
                        value = regNickname,
                        onValueChange = { regNickname = it },
                        label = {
                            Text(stringResource(R.string.auth_nickname_optional), color = colors.onSurface.copy(alpha = 0.7f))
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onBackground,
                            unfocusedTextColor = colors.onBackground,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    )
                    // 用户协议勾选
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = agreeTerms,
                            onCheckedChange = { agreeTerms = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = colors.accent,
                                uncheckedColor = colors.onSurface.copy(alpha = 0.5f)
                            )
                        )
                        Text(
                            stringResource(R.string.auth_agree_terms),
                            color = colors.onSurface.copy(alpha = 0.7f),
                            fontSize = 13.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (isLogin) {
                        onLogin(loginEmail, loginPassword)
                    } else {
                        if (!agreeTerms) return@TextButton
                        onRegister(regEmail, regPassword, regNickname, regPasswordRepeat, regVerificationCode)
                    }
                }
            ) {
                Text(
                    if (isLogin) stringResource(R.string.auth_login) else stringResource(R.string.auth_register),
                    color = colors.accent
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onToggleMode) {
                Text(
                    if (isLogin) stringResource(R.string.auth_to_register) else stringResource(R.string.auth_to_login),
                    color = colors.onBackground.copy(0.8f)
                )
            }
        },
        containerColor = colors.surface
    )
}
