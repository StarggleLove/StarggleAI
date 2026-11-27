package com.ai.stargglechat.ui.modelmanage

import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.stargglechat.R
import com.ai.stargglechat.config.ModelPurposeCatalog
import com.ai.stargglechat.config.ModelPurposeDescriptor
import com.ai.stargglechat.data.model.CompanyInfo
import com.ai.stargglechat.data.model.ModelInfo
import com.ai.stargglechat.ui.aiitem.ThemeColors
import com.ai.stargglechat.ui.aiitem.rememberThemeColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIModelManageScreen(
    viewModel: AIModelManageViewModel,
    onNavigateBack: () -> Unit
) {
    val colors = rememberThemeColors()

    val companyList by viewModel.companyList.collectAsState()
    val textModels by viewModel.textModels.collectAsState()
    val voiceModels by viewModel.voiceModels.collectAsState()
    val purposeBindings by viewModel.purposeBindings.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()
    val showEditDialog by viewModel.showEditDialog.collectAsState()
    val showDeleteDialog by viewModel.showDeleteDialog.collectAsState()
    val showPreviewDialog by viewModel.showPreviewDialog.collectAsState()
    val editType by viewModel.editType.collectAsState()
    val editingModel by viewModel.editingModel.collectAsState()
    val deletingModel by viewModel.deletingModel.collectAsState()
    val previewModel by viewModel.previewModel.collectAsState()
    val previewPlaying by viewModel.previewPlaying.collectAsState()
    val previewStatus by viewModel.previewStatus.collectAsState()

    val previewVoiceTone by viewModel.previewVoiceTone.collectAsState()
    val previewSpeed by viewModel.previewSpeed.collectAsState()
    val previewPitch by viewModel.previewPitch.collectAsState()

    // 每次进入界面都刷新数据
    LaunchedEffect(Unit) {
        viewModel.refreshData()
    }

    // Toast 由 MainActivity 统一消费，避免同一条消息弹两次

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_model_section_title), color = Color.White, fontWeight = FontWeight.Bold) },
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
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = colors.accent,
                modifier = Modifier.padding(horizontal = 16.dp)
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { viewModel.selectTab(0) },
                    text = { Text(stringResource(R.string.model_tab_text), fontWeight = FontWeight.Bold) },
                    selectedContentColor = colors.accent,
                    unselectedContentColor = colors.onBackground.copy(alpha = 0.6f)
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { viewModel.selectTab(1) },
                    text = { Text(stringResource(R.string.model_tab_voice), fontWeight = FontWeight.Bold) },
                    selectedContentColor = colors.accent,
                    unselectedContentColor = colors.onBackground.copy(alpha = 0.6f)
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { viewModel.selectTab(2) },
                    text = { Text(stringResource(R.string.model_tab_purpose), fontWeight = FontWeight.Bold) },
                    selectedContentColor = colors.accent,
                    unselectedContentColor = colors.onBackground.copy(alpha = 0.6f)
                )
            }

            when (selectedTab) {
                0 -> TextModelTab(viewModel, colors, textModels, companyList)
                1 -> VoiceModelTab(viewModel, colors, voiceModels, companyList)
                2 -> PurposeRoutingTab(viewModel, colors, textModels, purposeBindings)
            }
        }
    }

    if (showEditDialog) {
        EditModelDialog(
            type = editType,
            editingModel = editingModel,
            companyList = companyList,
            viewModel = viewModel,
            colors = colors
        )
    }

    if (showDeleteDialog) {
        val currentDeletingModel = deletingModel
        if (currentDeletingModel != null) {
            AlertDialog(
                onDismissRequest = { viewModel.cancelDelete() },
                containerColor = Color(0xFF1A0A1E),
                title = {
                    Text(stringResource(R.string.model_delete_title), color = Color.White, fontWeight = FontWeight.Bold)
                },
                text = {
                    Text(
                        stringResource(R.string.model_delete_confirm_body),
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

    if (showPreviewDialog) {
        val currentPreviewModel = previewModel
        if (currentPreviewModel != null) {
            PreviewDialog(
                model = currentPreviewModel,
                isPlaying = previewPlaying,
                // 空串=VM 初始 idle 态：组合期按当前 locale 渲染，规避构造期取串跨 recreate 过期
                status = previewStatus.ifEmpty { stringResource(R.string.model_preview_status_idle) },
                voiceTone = previewVoiceTone,
                speed = previewSpeed,
                pitch = previewPitch,
                onVoiceToneChange = { viewModel.setPreviewVoiceTone(it) },
                onSpeedChange = { viewModel.setPreviewSpeed(it) },
                onPitchChange = { viewModel.setPreviewPitch(it) },
                onPlayToggle = { viewModel.togglePreviewPlay() },
                onClose = { viewModel.closePreview() },
                colors = colors
            )
        }
    }
}

@Composable
private fun TextModelTab(
    viewModel: AIModelManageViewModel,
    colors: ThemeColors,
    models: List<ModelInfo>,
    companyList: List<CompanyInfo>
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        val activeModel = models.find { it.isUsing == "1" }
        if (activeModel != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.model_current_in_use),
                            color = colors.onBackground,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "${activeModel.aiModelName}",
                            color = colors.accent,
                            fontSize = 16.sp
                        )
                        Text(
                            stringResource(
                                R.string.model_provider_value,
                                activeModel.comName ?: viewModel.getCompanyName(activeModel.comId)
                            ),
                            color = colors.onBackground.copy(alpha = 0.7f),
                            fontSize = 12.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEF5350))
                            .clickable { viewModel.toggleUsingModel(activeModel, false) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = stringResource(R.string.model_deactivate),
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        Button(
            onClick = { viewModel.openAddDialog("text") },
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFE0DBAC),
                contentColor = Color(0xFF1B0723)
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.model_add_text), fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (models.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.model_empty_text), color = colors.onBackground.copy(alpha = 0.5f))
            }
        } else {
            LazyColumn {
                items(models.size) { index ->
                    val model = models[index]
                    ModelItem(
                        model = model,
                        colors = colors,
                        getCompanyName = { viewModel.getCompanyName(it) },
                        onUse = { viewModel.toggleUsingModel(model, true) },
                        onDeactivate = { viewModel.toggleUsingModel(model, false) },
                        onEdit = { viewModel.openEditDialog(model) },
                        onDelete = { viewModel.confirmDelete(model) }
                    )
                }
            }
        }
    }
}

/**
 * 分路模型配置页：16 路（主叙事 + async1..async15）各自可绑定一个文本模型。
 *
 * 默认不写绑定 = 跟随当前启用模型；只有显式选择才落库。
 * 绑定失效（模型被删/改成语音）由 LlmConfigResolver 静默回落，页面无需做无效校验。
 */
@Composable
private fun PurposeRoutingTab(
    viewModel: AIModelManageViewModel,
    colors: ThemeColors,
    models: List<ModelInfo>,
    bindings: Map<String, String>
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.6f)),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    stringResource(R.string.model_purpose_advanced_title),
                    color = colors.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    if (viewModel.freeAdventureModeEnabled) {
                        stringResource(R.string.model_purpose_desc_free)
                    } else {
                        stringResource(R.string.model_purpose_desc_default)
                    },
                    color = colors.onBackground.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.clearPurposeBindings() },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(stringResource(R.string.model_purpose_reset_all), fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (models.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.model_need_text_model_first), color = colors.onBackground.copy(alpha = 0.5f))
            }
        } else {
            val groups = if (viewModel.freeAdventureModeEnabled) {
                ModelPurposeCatalog.freeAdventureGroups
            } else {
                ModelPurposeCatalog.groups
            }
            LazyColumn(modifier = Modifier.weight(1f)) {
                groups.forEach { (group, descriptors) ->
                    item(key = "group-$group") {
                        Text(
                            group,
                            color = colors.accent,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 8.dp, bottom = 6.dp)
                        )
                    }
                    items(descriptors, key = { it.purpose }) { descriptor ->
                        PurposeBindingRow(
                            descriptor = descriptor,
                            selectedModelId = bindings[descriptor.purpose],
                            models = models,
                            colors = colors,
                            onSelect = { viewModel.setPurposeBinding(descriptor.purpose, it) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PurposeBindingRow(
    descriptor: ModelPurposeDescriptor,
    selectedModelId: String?,
    models: List<ModelInfo>,
    colors: ThemeColors,
    onSelect: (String?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val activeModelName = models.find { it.isUsing == "1" }?.aiModelName
    val fallbackLabel = if (activeModelName != null) {
        stringResource(R.string.model_follow_active_with_name, activeModelName)
    } else {
        stringResource(R.string.model_follow_active)
    }
    val boundModel = selectedModelId?.let { id -> models.find { it.aiModelId == id } }
    val selectedName = when {
        selectedModelId == null -> fallbackLabel
        boundModel != null -> boundModel.aiModelName
        // 绑定还在库里，但目标模型已删除/改为语音：解析层会回落，这里明确提示而不是伪装成未绑定
        else -> stringResource(R.string.model_binding_stale)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                descriptor.title,
                color = colors.onBackground,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Text(
                descriptor.description,
                color = colors.onBackground.copy(alpha = 0.6f),
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it }
            ) {
                OutlinedTextField(
                    value = selectedName,
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier
                        .menuAnchor()
                        .fillMaxWidth(),
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                    },
                    textStyle = MaterialTheme.typography.bodySmall,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.onBackground,
                        unfocusedTextColor = colors.onBackground.copy(alpha = 0.8f),
                        cursorColor = colors.accent,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.onBackground.copy(alpha = 0.25f),
                        focusedContainerColor = colors.surface.copy(alpha = 0.3f),
                        unfocusedContainerColor = colors.surface.copy(alpha = 0.3f)
                    ),
                    shape = RoundedCornerShape(10.dp)
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(fallbackLabel) },
                        onClick = {
                            expanded = false
                            onSelect(null)
                        }
                    )
                    models.forEach { model ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    model.aiModelName +
                                            if (model.isUsing == "1") stringResource(R.string.model_active_suffix) else ""
                                )
                            },
                            onClick = {
                                expanded = false
                                onSelect(model.aiModelId)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceModelTab(
    viewModel: AIModelManageViewModel,
    colors: ThemeColors,
    models: List<ModelInfo>,
    companyList: List<CompanyInfo>
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Button(
            onClick = { viewModel.openAddDialog("voice") },
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.model_add_voice), color = Color.White, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (models.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.model_empty_voice), color = colors.onBackground.copy(alpha = 0.5f))
            }
        } else {
            LazyColumn {
                items(models.size) { index ->
                    val model = models[index]
                    VoiceModelItem(
                        model = model,
                        colors = colors,
                        getCompanyName = { viewModel.getCompanyName(it) },
                        onUse = { viewModel.toggleUsingModel(model, true) },
                        onDeactivate = { viewModel.toggleUsingModel(model, false) },
                        onEdit = { viewModel.openEditDialog(model) },
                        onDelete = { viewModel.confirmDelete(model) },
                        onPreview = { viewModel.openPreview(model) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelItem(
    model: ModelInfo,
    colors: ThemeColors,
    getCompanyName: (String) -> String,
    onUse: () -> Unit,
    onDeactivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        model.aiModelName,
                        color = colors.onBackground,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                    Text(
                        getCompanyName(model.comId),
                        color = colors.onBackground.copy(alpha = 0.6f),
                        fontSize = 13.sp
                    )
                }
                if (model.isUsing == "1") {
                    AssistChip(
                        onClick = {},
                        label = { Text(stringResource(R.string.model_in_use), color = Color.White, fontWeight = FontWeight.Bold) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = Color(0xFF4CAF50).copy(alpha = 0.8f)
                        )
                    )
                } else {
                    AssistChip(
                        onClick = {},
                        label = { Text(stringResource(R.string.model_not_in_use), color = colors.onBackground.copy(alpha = 0.6f)) },
                        colors = AssistChipDefaults.assistChipColors(containerColor = Color.Transparent)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (model.isUsing == "0") {
                    OutlinedButton(
                        onClick = onUse,
                        modifier = Modifier.weight(1f).height(36.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                        border = BorderStroke(1.dp, colors.accent),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(stringResource(R.string.model_enable), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = onDeactivate,
                        modifier = Modifier.weight(1f).height(36.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF5350)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(stringResource(R.string.model_deactivate), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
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

@Composable
private fun VoiceModelItem(
    model: ModelInfo,
    colors: ThemeColors,
    getCompanyName: (String) -> String,
    onUse: () -> Unit,
    onDeactivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onPreview: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        model.aiModelName,
                        color = colors.onBackground,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        getCompanyName(model.comId),
                        color = colors.onBackground.copy(alpha = 0.6f),
                        fontSize = 13.sp
                    )
                }
                if (model.isUsing == "1") {
                    AssistChip(
                        onClick = {},
                        label = { Text(stringResource(R.string.model_in_use), color = Color.White, fontWeight = FontWeight.Bold) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = Color(0xFF4CAF50).copy(alpha = 0.8f)
                        )
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = onPreview, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.model_preview_cd), tint = colors.accent)
                }
                if (model.isUsing == "0") {
                    OutlinedButton(
                        onClick = onUse,
                        modifier = Modifier.weight(1f).height(36.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                        border = BorderStroke(1.dp, colors.accent),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(stringResource(R.string.model_enable), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = onDeactivate,
                        modifier = Modifier.weight(1f).height(36.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF5350)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(stringResource(R.string.model_deactivate), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier.weight(1f).height(36.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground.copy(alpha = 0.8f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(stringResource(R.string.common_edit), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier.weight(1f).height(36.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF5350)),
                    border = BorderStroke(1.dp, Color(0xFFEF5350)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(stringResource(R.string.common_delete), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditModelDialog(
    type: String,
    editingModel: ModelInfo?,
    companyList: List<CompanyInfo>,
    viewModel: AIModelManageViewModel,
    colors: ThemeColors
) {
    var selectedComId by remember { mutableStateOf(editingModel?.comId ?: "") }
    var modelName by remember { mutableStateOf(editingModel?.aiModelName ?: "") }
    var apiKey by remember { mutableStateOf("") }
    var apiKeyVisible by remember { mutableStateOf(false) }

    // 从 ViewModel 获取远程模型列表状态
    val fetchedModels by viewModel.fetchedModels.collectAsState()
    val fetchingModels by viewModel.fetchingModels.collectAsState()
    val fetchError by viewModel.fetchError.collectAsState()

    // 是否需要自动触发获取（下拉为空时）
    var needAutoFetch by remember { mutableStateOf(fetchedModels.isEmpty()) }

    // 运营商改变或 API Key 失去焦点后，若列表空则自动获取（不弹 toast）
    fun tryAutoFetch() {
        if (fetchedModels.isEmpty() && selectedComId.isNotBlank() && selectedComId != "edge_tts") {
            viewModel.fetchModels(selectedComId, apiKey.ifBlank { null }, showErrorToast = false)
        }
    }

    // 监听运营商选择变化，重置 auto-fetch 标志
    LaunchedEffect(selectedComId) {
        needAutoFetch = true
        if (needAutoFetch) {
            tryAutoFetch()
        }
    }

    // 模型选择弹窗状态
    var showModelSelectDialog by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { viewModel.closeEditDialog() },
        containerColor = Color(0xFF4D2D56),
        title = {
            Text(
                if (editingModel != null) stringResource(R.string.model_edit_title) else stringResource(R.string.model_add_title),
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                // ── 运营商选择 ──
                Text(
                    stringResource(R.string.model_provider_label),
                    color = Color.White.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(4.dp))
                var companyExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = companyExpanded,
                    onExpandedChange = { companyExpanded = it }
                ) {
                    OutlinedTextField(
                        value = companyList.find { it.comId == selectedComId }?.comName ?: selectedComId,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = companyExpanded)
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
                        expanded = companyExpanded,
                        onDismissRequest = { companyExpanded = false }
                    ) {
                        companyList.forEach { company ->
                            DropdownMenuItem(
                                text = { Text(company.comName) },
                                onClick = {
                                    selectedComId = company.comId
                                    companyExpanded = false
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // ── API Key 输入 ──
                Text(
                    "API Key",
                    color = Color.White.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    stringResource(R.string.model_api_key_hint),
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                // 记录焦点变化以触发自动获取
                var apiKeyFocused by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            if (apiKeyFocused && !focusState.isFocused) {
                                // 失去焦点时尝试自动获取
                                if (fetchedModels.isEmpty() && selectedComId.isNotBlank()) {
                                    tryAutoFetch()
                                }
                            }
                            apiKeyFocused = focusState.isFocused
                        },
                    singleLine = true,
                    visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                            Icon(
                                imageVector = if (apiKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (apiKeyVisible) stringResource(R.string.model_hide_key) else stringResource(R.string.model_show_key),
                                tint = Color(0xFF1B0723).copy(alpha = 0.7f)
                            )
                        }
                    },
                    placeholder = { Text(stringResource(R.string.model_api_key_placeholder), color = Color(0xFF1B0723).copy(alpha = 0.4f)) },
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

                Spacer(modifier = Modifier.height(16.dp))

                // ── 模型名称（点击弹出搜索选择窗口） ──
                Text(
                    stringResource(R.string.model_name_label),
                    color = Color.White.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = {},
                        readOnly = true,
                        enabled = false,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showModelSelectDialog = true },
                        trailingIcon = {
                            Icon(
                                Icons.Default.ArrowDropDown,
                                contentDescription = stringResource(R.string.model_select_model),
                                tint = Color(0xFF1B0723).copy(alpha = 0.7f)
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            disabledTextColor = Color(0xFF1B0723),
                            disabledBorderColor = Color.White.copy(alpha = 0.3f),
                            disabledContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f),
                            disabledTrailingIconColor = Color(0xFF1B0723).copy(alpha = 0.7f)
                        ),
                        placeholder = {
                            Text(
                                when {
                                    fetchingModels -> stringResource(R.string.model_loading)
                                    fetchError != null -> stringResource(R.string.model_fetch_failed_value, fetchError ?: "")
                                    fetchedModels.isEmpty() -> stringResource(R.string.model_need_provider_key_first)
                                    else -> stringResource(R.string.model_select_model)
                                },
                                color = Color(0xFF1B0723).copy(alpha = 0.4f)
                            )
                        },
                        shape = RoundedCornerShape(12.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    // 刷新按钮
                    IconButton(
                        onClick = {
                            if (selectedComId.isNotBlank()) {
                                viewModel.fetchModels(selectedComId, apiKey.ifBlank { null })
                            }
                        },
                        enabled = selectedComId.isNotBlank()
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.model_refresh_list_cd),
                            tint = if (selectedComId.isNotBlank()) colors.accent else Color.Gray
                        )
                    }
                }
                if (fetchError != null) {
                    Text(
                        stringResource(R.string.model_fetch_failed_detail, fetchError ?: ""),
                        color = Color(0xFFEF5350),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                // ── 模型搜索选择弹窗 ──
                if (showModelSelectDialog) {
                    ModelSelectDialog(
                        models = fetchedModels,
                        onSelect = {
                            modelName = it
                            showModelSelectDialog = false
                        },
                        onDismiss = { showModelSelectDialog = false }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    viewModel.saveModel(
                        comId = selectedComId,
                        modelName = modelName,
                        apiKey = apiKey.trim()
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFFFF176),
                    contentColor = Color(0xFF1B0723)
                ),
                border = BorderStroke(1.dp, Color(0xFFFFF176)),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(stringResource(R.string.model_save), fontWeight = FontWeight.Bold)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewDialog(
    model: ModelInfo,
    isPlaying: Boolean,
    status: String,
    voiceTone: String,
    speed: Float,
    pitch: Int,
    onVoiceToneChange: (String) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPitchChange: (Int) -> Unit,
    onPlayToggle: () -> Unit,
    onClose: () -> Unit,
    colors: ThemeColors
) {
    val toneMap = mapOf(
        "female-warm" to stringResource(R.string.model_tone_female_warm),
        "female-clear" to stringResource(R.string.model_tone_female_clear),
        "male-deep" to stringResource(R.string.model_tone_male_deep),
        "male-bright" to stringResource(R.string.model_tone_male_bright),
        "child" to stringResource(R.string.model_tone_child),
        "elderly" to stringResource(R.string.model_tone_elderly)
    )

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF1A0A1E),
        title = {
            Text(stringResource(R.string.model_preview_title), color = Color.White, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    model.aiModelName,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    status,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    stringResource(R.string.model_tone_label),
                    color = Color.White.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium
                )
                var toneExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = toneExpanded,
                    onExpandedChange = { toneExpanded = it }
                ) {
                    OutlinedTextField(
                        value = toneMap[voiceTone] ?: voiceTone,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = toneExpanded)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color(0xFF1B0723),
                            unfocusedTextColor = Color(0xFF1B0723).copy(alpha = 0.7f),
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                            focusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f),
                            unfocusedContainerColor = Color(0xFFF3E5F5).copy(alpha = 0.8f)
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                    ExposedDropdownMenu(
                        expanded = toneExpanded,
                        onDismissRequest = { toneExpanded = false }
                    ) {
                        toneMap.forEach { (key, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    onVoiceToneChange(key)
                                    toneExpanded = false
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    stringResource(R.string.model_speed_value, String.format("%.1f", speed)),
                    color = Color.White.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = speed,
                    onValueChange = onSpeedChange,
                    valueRange = 0.5f..2.0f,
                    modifier = Modifier.fillMaxWidth(),
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent
                    )
                )

                Text(
                    stringResource(R.string.model_pitch_value, pitch),
                    color = Color.White.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = pitch.toFloat(),
                    onValueChange = { onPitchChange(it.toInt()) },
                    valueRange = -12f..12f,
                    modifier = Modifier.fillMaxWidth(),
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent
                    )
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(vertical = 8.dp)
                ) {
                    repeat(12) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height(if (isPlaying) (10..30).random().dp else 8.dp)
                                .background(colors.accent, RoundedCornerShape(2.dp))
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onPlayToggle,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFFFF176),
                    contentColor = Color(0xFF1B0723)
                ),
                border = BorderStroke(1.dp, Color(0xFFFFF176)),
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(
                    if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isPlaying) stringResource(R.string.model_stop) else stringResource(R.string.model_play), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onClose,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF1B0723)
                ),
                border = BorderStroke(1.dp, Color.Gray),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(stringResource(R.string.model_close), fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun ModelSelectDialog(
    models: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }

    val filteredModels = remember(models, searchQuery) {
        if (searchQuery.isBlank()) models
        else models.filter { it.contains(searchQuery, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A0A1E),
        title = {
            Text(stringResource(R.string.model_select_model), color = Color.White, fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.model_search_placeholder), color = Color.White.copy(alpha = 0.5f)) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.7f)
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.model_clear_cd),
                                    tint = Color.White.copy(alpha = 0.7f)
                                )
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Color.White,
                        focusedBorderColor = Color.White.copy(alpha = 0.5f),
                        unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                        focusedContainerColor = Color.White.copy(alpha = 0.1f),
                        unfocusedContainerColor = Color.White.copy(alpha = 0.1f)
                    ),
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))

                if (filteredModels.isEmpty()) {
                    Text(
                        stringResource(R.string.model_no_match),
                        color = Color.White.copy(alpha = 0.5f),
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 300.dp)
                    ) {
                        items(filteredModels.size) { index ->
                            val model = filteredModels[index]
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(model) },
                                color = if (index % 2 == 0) Color.White.copy(alpha = 0.05f) else Color.Transparent,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = model,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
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