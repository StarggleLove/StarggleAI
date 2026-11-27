@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.ai.stargglechat.ui.aiitem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ai.stargglechat.data.model.MyItemCard
import com.ai.stargglechat.data.model.MyRolesAndRoomsData
import com.ai.stargglechat.R

data class PersonalCardItem(
    val type: String,
    val roleId: String? = null,
    val roomId: String? = null,
    val sceneId: String? = null,
    val name: String,
    val avatar: String? = null,
    val age: String? = null,
    val description: String? = null
)

@Composable
fun PersonalItemsScreen(
    myItemsData: MyRolesAndRoomsData?,
    isLoading: Boolean,
    onItemClick: (MyItemCard) -> Unit,
    onNavigateToEditRole: (roleId: String, userId: String) -> Unit,
    onNavigateToEditRoom: (userId: String, roomId: String) -> Unit = { _, _ -> },
    onNavigateToRoom: (userId: String, roomId: String, newRoomChat: Boolean, sceneId: String?) -> Unit = { _, _, _, _ -> },
    userId: String,
    colors: ThemeColors,
    onDeleteRole: (roleId: String, userId: String) -> Unit = { _, _ -> },
    onDeleteRoom: (roomId: String, userId: String) -> Unit = { _, _ -> },
    personalSubTab: String = "myRooms",
    onPersonalSubTabChange: (String) -> Unit = {}
) {
    val subTabParam = personalSubTab // capture for remember init
    var personalSubTab by remember { mutableStateOf(subTabParam) }
    var showBottomSheet by remember { mutableStateOf(false) }
    var selectedItem by remember { mutableStateOf<PersonalCardItem?>(null) }
    val context = LocalContext.current

    // 删除确认对话框状态
    var showDeleteDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(
                onClick = {
                    personalSubTab = "myRooms"
                    onPersonalSubTabChange("myRooms")
                },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = if (personalSubTab == "myRooms") colors.accent else colors.onSurface
                )
            ) {
                Text(stringResource(R.string.personal_tab_rooms), fontWeight = if (personalSubTab == "myRooms") FontWeight.Bold else FontWeight.Normal)
            }
            TextButton(
                onClick = {
                    personalSubTab = "myRoles"
                    onPersonalSubTabChange("myRoles")
                },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = if (personalSubTab == "myRoles") colors.accent else colors.onSurface
                )
            ) {
                Text(stringResource(R.string.personal_tab_roles), fontWeight = if (personalSubTab == "myRoles") FontWeight.Bold else FontWeight.Normal)
            }
        }
        if (isLoading || myItemsData == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.accent)
            }
        } else {
            val items: List<PersonalCardItem> = when (personalSubTab) {
                "myRoles" -> myItemsData.roleData?.map { role ->
                    PersonalCardItem(
                        type = "role",
                        roleId = role.roleId,
                        name = role.roleName,
                        avatar = role.roleHeadImg,
                        age = role.roleAge,
                        description = role.customContent
                    )
                } ?: emptyList()
                "myRooms" -> myItemsData.roomData?.map { room ->
                    PersonalCardItem(
                        type = "room",
                        roomId = room.roomId,
                        name = room.roomName,
                        avatar = room.roomHeadImg,
                        description = room.roomOpeningLine
                    )
                } ?: emptyList()
                else -> emptyList()
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp)
            ) {
                items(items, key = { "${it.type}_${it.roleId}_${it.roomId}_${it.sceneId}" }) { item ->
                    PersonalCard(
                        item = item,
                        onClick = {
                            val myItem = MyItemCard(
                                type = item.type,
                                roleId = item.roleId,
                                roomId = item.roomId,
                                sceneId = item.sceneId,
                                roleName = if (item.type == "role") item.name else null,
                                roomName = if (item.type == "room") item.name else null,
                                roleHeadImg = if (item.type == "role") item.avatar else null,
                                roomHeadImg = if (item.type == "room") item.avatar else null
                            )
                            onItemClick(myItem)
                        },
                        onLongClick = {
                            selectedItem = item
                            showBottomSheet = true
                        },
                        colors = colors
                    )
                }
            }
        }
    }

    // 底部菜单（新增删除按钮）
    if (showBottomSheet && selectedItem != null) {
        ModalBottomSheet(
            onDismissRequest = { showBottomSheet = false },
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
                // 编辑
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF212121),
                    onClick = {
                        showBottomSheet = false
                        val item = selectedItem ?: return@Surface
                        when (item.type) {
                            "role" -> onNavigateToEditRole(item.roleId ?: "", userId)
                            "room" -> {
                                item.roomId?.let { roomId ->
                                    onNavigateToEditRoom(userId, roomId)
                                }
                            }
                        }
                    }
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(R.string.common_edit), fontSize = 16.sp, color = Color.White)
                    }
                }

                // 删除按钮（我的角色 和 我的故事 均支持）
                if (selectedItem?.type == "role" || selectedItem?.type == "room") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF212121),
                        onClick = {
                            showBottomSheet = false
                            showDeleteDialog = true   // 弹出确认对话框
                        }
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(stringResource(R.string.common_delete), fontSize = 16.sp, color = Color(0xFFFF6B6B))
                        }
                    }
                }

                // 取消
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF212121),
                    onClick = { showBottomSheet = false }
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

    // 删除确认对话框（参考 AIListScreen 风格，支持角色和聊天室）
    if (showDeleteDialog && selectedItem != null) {
        val item = selectedItem
        val confirmText = when (item?.type) {
            "role" -> stringResource(R.string.personal_delete_role_confirm)
            "room" -> stringResource(R.string.personal_delete_room_confirm)
            else -> stringResource(R.string.personal_delete_default_confirm)
        }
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
                    confirmText,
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
                            val selected = selectedItem
                            if (selected != null) {
                                when (selected.type) {
                                    "role" -> {
                                        if (selected.roleId != null) {
                                            onDeleteRole(selected.roleId, userId)
                                        }
                                    }
                                    "room" -> {
                                        if (selected.roomId != null) {
                                            onDeleteRoom(selected.roomId, userId)
                                        }
                                    }
                                    else -> { /* 不支持的类型 */ }
                                }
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
private fun PersonalCard(
    item: PersonalCardItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    colors: ThemeColors
) {
    Card(
        modifier = Modifier
            .padding(4.dp)
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        colors = CardDefaults.cardColors(containerColor = colors.card),
        shape = RoundedCornerShape(20.dp)
    ) {
        Box {
            AsyncImage(
                model = item.avatar,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(20.dp)),
                contentScale = ContentScale.Crop,
                placeholder = painterResource(R.drawable.default_avatar),
                error = painterResource(R.drawable.default_avatar)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.3f)),
                            startY = 100f,
                            endY = 200f
                        )
                    )
                    .align(Alignment.BottomStart)
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
            ) {
                Text(
                    text = item.name,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 1
                )
                item.description?.let {
                    Text(
                        text = it,
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 12.sp,
                        maxLines = 2
                    )
                }
            }
        }
    }
}