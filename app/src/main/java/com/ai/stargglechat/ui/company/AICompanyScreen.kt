package com.ai.stargglechat.ui.company

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.stargglechat.R
import com.ai.stargglechat.data.model.CompanyFullInfo
import com.ai.stargglechat.ui.aiitem.ThemeColors
import com.ai.stargglechat.ui.aiitem.rememberThemeColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AICompanyScreen(
    viewModel: AICompanyViewModel,
    onNavigateBack: () -> Unit
) {
    val colors = rememberThemeColors()

    val companyList by viewModel.companyList.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val showEditDialog by viewModel.showEditDialog.collectAsState()
    val showDeleteDialog by viewModel.showDeleteDialog.collectAsState()
    val editingCompany by viewModel.editingCompany.collectAsState()
    val deletingCompany by viewModel.deletingCompany.collectAsState()

    // Toast 由 MainActivity 统一消费，避免同一条消息弹两次

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_providers), color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBackIosNew, contentDescription = stringResource(R.string.settings_back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1B0723),
                    titleContentColor = Color.White
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to colors.backgroundStart,
                            0.7f to Color(0xFF23092E),
                            1f to colors.backgroundEnd
                        ),
                        radius = Float.POSITIVE_INFINITY
                    )
                )
                .padding(16.dp)
        ) {
            // 添加按钮
            Button(
                onClick = { viewModel.openAddDialog() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFE0DBAC),
                    contentColor = Color(0xFF1B0723)
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.company_add_provider), fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (companyList.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(stringResource(R.string.company_empty), color = colors.onBackground.copy(alpha = 0.5f))
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(companyList.size) { index ->
                        val company = companyList[index]
                        CompanyCard(
                            company = company,
                            colors = colors,
                            onEdit = { viewModel.openEditDialog(company) },
                            onDelete = { viewModel.confirmDelete(company) }
                        )
                    }
                }
            }
        }
    }

    // 添加/编辑对话框
    if (showEditDialog) {
        EditCompanyDialog(
            editingCompany = editingCompany,
            viewModel = viewModel,
            colors = colors
        )
    }

    // 删除确认对话框
    if (showDeleteDialog) {
        val currentDeleting = deletingCompany
        if (currentDeleting != null) {
            AlertDialog(
                onDismissRequest = { viewModel.cancelDelete() },
                containerColor = Color(0xFF1A0A1E),
                title = {
                    Text(stringResource(R.string.company_delete_title), color = Color.White, fontWeight = FontWeight.Bold)
                },
                text = {
                    Text(
                        stringResource(R.string.company_delete_confirm_body, currentDeleting.comName),
                        color = Color.White.copy(alpha = 0.9f)
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { viewModel.executeDelete() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFFF176),
                            contentColor = Color(0xFF1B0723)
                        ),
                        border = BorderStroke(1.dp, Color(0xFFFFF176)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(stringResource(R.string.common_confirm), fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { viewModel.cancelDelete() },
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color.White,
                            contentColor = Color(0xFF1B0723)
                        ),
                        border = BorderStroke(1.dp, Color.Gray),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(stringResource(R.string.common_cancel), fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    }
}

@Composable
private fun CompanyCard(
    company: CompanyFullInfo,
    colors: ThemeColors,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                company.comName,
                color = colors.onBackground,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                company.comUrl,
                color = colors.onBackground.copy(alpha = 0.7f),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                stringResource(R.string.company_api_key_value, company.apiKey),
                color = colors.onBackground.copy(alpha = 0.5f),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier.weight(1f).height(36.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground.copy(alpha = 0.8f)),
                    border = BorderStroke(1.dp, colors.onBackground.copy(alpha = 0.4f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(stringResource(R.string.common_edit), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier.weight(1f).height(36.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF5350)),
                    border = BorderStroke(1.dp, Color(0xFFEF5350)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(stringResource(R.string.common_delete), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditCompanyDialog(
    editingCompany: CompanyFullInfo?,
    viewModel: AICompanyViewModel,
    colors: ThemeColors
) {
    var comName by remember { mutableStateOf(editingCompany?.comName ?: "") }
    var comUrl by remember { mutableStateOf(editingCompany?.comUrl ?: "") }
    var apiKey by remember { mutableStateOf(editingCompany?.apiKey ?: "") }
    var passwordVisible by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { viewModel.closeEditDialog() },
        containerColor = Color(0xFF4D2D56),
        title = {
            Text(
                if (editingCompany != null) stringResource(R.string.company_edit_title) else stringResource(R.string.company_add_provider),
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                // 运营商名称：下拉选择常用运营商自动带出地址，支持边输入边过滤，也可直接手输
                Text(stringResource(R.string.company_name_label), color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(4.dp))
                var nameExpanded by remember { mutableStateOf(false) }
                val query = comName.trim()
                val filteredPresets = remember(query) { CompanyPresets.filter(query) }
                ExposedDropdownMenuBox(
                    expanded = nameExpanded,
                    onExpandedChange = { nameExpanded = it }
                ) {
                    OutlinedTextField(
                        value = comName,
                        onValueChange = {
                            comName = it
                            if (!nameExpanded) nameExpanded = true
                        },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text(
                                stringResource(R.string.company_name_placeholder),
                                color = Color(0xFF1B0723).copy(alpha = 0.4f),
                                fontSize = 14.sp
                            )
                        },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = nameExpanded)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color(0xFF1B0723),
                            unfocusedTextColor = Color(0xFF1B0723).copy(alpha = 0.7f),
                            cursorColor = colors.accent,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                            focusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f),
                            unfocusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f)
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                    ExposedDropdownMenu(
                        expanded = nameExpanded,
                        onDismissRequest = { nameExpanded = false },
                        modifier = Modifier.heightIn(max = 320.dp),
                        containerColor = Color(0xFF2A1233),
                        tonalElevation = 8.dp,
                        shadowElevation = 12.dp,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.35f))
                    ) {
                        Text(
                            if (query.isBlank()) stringResource(R.string.company_presets_all) else stringResource(R.string.company_presets_matched, filteredPresets.size),
                            color = Color.White.copy(alpha = 0.5f),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                        if (filteredPresets.isEmpty()) {
                            Text(
                                stringResource(R.string.company_no_match_hint),
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        } else {
                            filteredPresets.forEach { preset ->
                                val selected = preset.name == comName && preset.url == comUrl
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                preset.name,
                                                color = if (selected) colors.accent else Color.White,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                fontSize = 14.sp
                                            )
                                            Text(
                                                preset.url,
                                                color = Color.White.copy(alpha = 0.45f),
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    },
                                    onClick = {
                                        comName = preset.name
                                        comUrl = preset.url
                                        nameExpanded = false
                                    },
                                    trailingIcon = {
                                        if (selected) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    },
                                    colors = MenuDefaults.itemColors(
                                        textColor = Color.White,
                                        leadingIconColor = colors.accent,
                                        trailingIconColor = colors.accent
                                    ),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 运营商地址
                Text(stringResource(R.string.company_url_label), color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = comUrl,
                    onValueChange = { comUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color(0xFF1B0723),
                        unfocusedTextColor = Color(0xFF1B0723).copy(alpha = 0.7f),
                        cursorColor = colors.accent,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                        focusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f),
                        unfocusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f)
                    ),
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))

                // API密钥
                Text(stringResource(R.string.company_api_key_label), color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = stringResource(R.string.company_toggle_key_visibility),
                                tint = colors.onSurface.copy(alpha = 0.6f)
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color(0xFF1B0723),
                        unfocusedTextColor = Color(0xFF1B0723).copy(alpha = 0.7f),
                        cursorColor = colors.accent,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                        focusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f),
                        unfocusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { viewModel.saveCompany(comName, comUrl, apiKey) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFFFF176),
                    contentColor = Color(0xFF1B0723)
                ),
                border = BorderStroke(1.dp, Color(0xFFFFF176)),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(stringResource(R.string.company_save), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { viewModel.closeEditDialog() },
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF1B0723)
                ),
                border = BorderStroke(1.dp, Color.Gray),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(stringResource(R.string.common_cancel), fontWeight = FontWeight.Bold)
            }
        }
    )
}