@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.ai.stargglechat.ui.aiitem

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ai.stargglechat.data.model.MyItemCard
import com.ai.stargglechat.data.model.MyRolesAndRoomsData
import com.ai.stargglechat.config.AppLocale
import java.text.SimpleDateFormat
import java.util.*
import com.ai.stargglechat.R

@Composable
fun MyChatsScreen(
    myItemsData: MyRolesAndRoomsData?,
    isLoading: Boolean,
    onItemClick: (MyItemCard) -> Unit,
    userId: String,
    onDeleteScene: (sceneId: String, roleId: String, userId: String) -> Unit,
    onDeleteRoomScene: (sceneId: String, roomId: String, userId: String) -> Unit = { _, _, _ -> },
    // 批量删除相关参数
    isBatchMode: Boolean = false,
    selectedItems: List<MyItemCard> = emptyList(),
    onEnterBatchMode: () -> Unit = {},
    onSelectionChange: (MyItemCard, Boolean) -> Unit = { _, _ -> },
    colors: ThemeColors
) {
    var showDeleteSheet by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var selectedItem by remember { mutableStateOf<MyItemCard?>(null) }
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        if (isLoading || myItemsData == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.accent)
            }
        } else {
            val roleChats = myItemsData.roleChatData?.map { it.copy(type = "role") } ?: emptyList()
            val roomChats = myItemsData.roomChatData?.map { it.copy(type = "room") } ?: emptyList()
            val items = (roleChats + roomChats).sortedByDescending { item ->
                item.lastChatTime?.toLongOrNull() ?: 0L
            }

            if (items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.chats_empty), color = colors.onSurface, fontSize = 16.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(items, key = { "${it.type}_${it.roleId}_${it.roomId}_${it.sceneId}" }) { item ->
                        MessageRow(
                            item = item,
                            onClick = {
                                if (!isBatchMode) onItemClick(item)
                            },
                            onLongClick = if (isBatchMode) null else ({
                                selectedItem = item
                                showDeleteSheet = true
                            }),
                            isBatchMode = isBatchMode,
                            isSelected = selectedItems.any { it.sceneId == item.sceneId && it.roleId == item.roleId },
                            onCheckChange = { checked -> onSelectionChange(item, checked) },
                            colors = colors
                        )
                    }
                }
            }
        }
    }

    // 底部删除菜单（样式参考 PersonalItemsScreen 的底部弹出菜单）
    if (showDeleteSheet && selectedItem != null) {
        ModalBottomSheet(
            onDismissRequest = { showDeleteSheet = false },
            containerColor = Color(0xFF0F0817),
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(vertical = 12.dp)
                        .width(32.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.2f))
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 删除按钮
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF212121),          // 暗色背景，与编辑/取消统一
                    onClick = {
                        showDeleteSheet = false
                        showDeleteDialog = true
                    }
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(R.string.common_delete), fontSize = 16.sp, color = Color(0xFFFF6B6B))   // 红色文字警示
                    }
                }

                // 批量删除按钮
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF212121),
                    onClick = {
                        showDeleteSheet = false
                        onEnterBatchMode()
                    }
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(R.string.chats_batch_delete), fontSize = 16.sp, color = Color.White)
                    }
                }

                // 取消按钮
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF212121),
                    onClick = { showDeleteSheet = false }
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(R.string.common_cancel), fontSize = 16.sp, color = Color.White)
                    }
                }
            }
        }
    }

    // 删除确认对话框（参考 AIListScreen 样式）
    if (showDeleteDialog && selectedItem != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = colors.surface,
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 8.dp,
            title = {
                Text(
                    stringResource(R.string.common_confirm_delete_title),
                    color = colors.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp
                )
            },
            text = {
                Text(
                    stringResource(R.string.chats_delete_confirm),
                    color = colors.onSurface,
                    fontSize = 15.sp
                )
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { showDeleteDialog = false },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.3f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = colors.onBackground
                        )
                    ) {
                        Text(stringResource(R.string.common_cancel), fontSize = 16.sp)
                    }
                    Button(
                        onClick = {
                            showDeleteDialog = false
                            val item = selectedItem ?: return@Button
                            if (item.type == "role" && item.sceneId != null) {
                                onDeleteScene(item.sceneId, item.roleId ?: "", userId)
                            } else if (item.type == "room" && item.sceneId != null && item.roomId != null) {
                                onDeleteRoomScene(item.sceneId, item.roomId, userId)
                            } else {
                                Toast.makeText(context, AppLocale.string(R.string.chats_delete_unsupported), Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.error.copy(alpha = 0.15f),
                            contentColor = colors.error
                        )
                    ) {
                        Text(stringResource(R.string.common_delete), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
    item: MyItemCard,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    isBatchMode: Boolean,
    isSelected: Boolean,
    onCheckChange: (Boolean) -> Unit,
    colors: ThemeColors
) {
    val name = item.roleName ?: item.roomName ?: ""
    val avatar = item.roleHeadImg?.ifBlank { null } ?: item.roomHeadImg?.ifBlank { null } ?: ""
    val lastMsg = item.lastMessage ?: ""
    val timeText = formatTimestamp(item.lastChatTime)

    // 角色或聊天室类型的聊天记录，拥有场景ID才能参与批量删除
    val canBatchSelect = isBatchMode && item.sceneId != null &&
        ((item.type == "role" && item.roleId != null) || (item.type == "room" && item.roomId != null))

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 批量选择复选框
            if (canBatchSelect) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = onCheckChange,
                    colors = CheckboxDefaults.colors(
                        checkedColor = colors.accent,
                        uncheckedColor = Color.White.copy(alpha = 0.5f),
                        checkmarkColor = Color.White
                    )
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            AsyncImage(
                model = avatar,
                contentDescription = null,
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
                placeholder = painterResource(R.drawable.default_avatar),
                error = painterResource(R.drawable.default_avatar)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = name,
                    color = colors.onBackground,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (lastMsg.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = lastMsg,
                        color = colors.onSurface.copy(alpha = 0.7f),
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (timeText.isNotEmpty()) {
                Text(
                    text = timeText,
                    color = colors.onSurface.copy(alpha = 0.5f),
                    fontSize = 12.sp
                )
            }
        }
    }
}

private fun formatTimestamp(timestamp: String?): String {
    if (timestamp.isNullOrBlank()) return ""

    val date: Date? = try {
        val raw = timestamp.toLongOrNull()
        if (raw != null) {
            val millis = if (raw < 10_000_000_000L) raw * 1000 else raw
            Date(millis)
        } else {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault())
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            sdf.parse(timestamp)
        }
    } catch (e: Exception) {
        null
    } ?: return ""

    return try {
        val now = Date()
        val msgCalendar = Calendar.getInstance().apply { time = date }
        val nowCalendar = Calendar.getInstance().apply { time = now }

        val isSameDay = msgCalendar.get(Calendar.YEAR) == nowCalendar.get(Calendar.YEAR) &&
                msgCalendar.get(Calendar.DAY_OF_YEAR) == nowCalendar.get(Calendar.DAY_OF_YEAR)
        val isSameYear = msgCalendar.get(Calendar.YEAR) == nowCalendar.get(Calendar.YEAR)

        when {
            isSameDay -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(date)
            isSameYear -> SimpleDateFormat("MM/dd", Locale.getDefault()).format(date)
            else -> SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()).format(date)
        }
    } catch (e: Exception) {
        ""
    }
}