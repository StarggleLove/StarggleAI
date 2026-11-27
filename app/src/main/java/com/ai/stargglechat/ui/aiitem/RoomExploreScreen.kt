@file:OptIn(ExperimentalMaterial3Api::class)

package com.ai.stargglechat.ui.aiitem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ai.stargglechat.data.model.RoomCardItem
import com.ai.stargglechat.R

private val ADVENTURE_TAGS = listOf("全部", "都市", "言情", "科幻", "奇幻", "玄幻", "仙侠", "末世", "游戏", "其他")

/** 标签显示名映射：DB 哨兵值（中文）→ 当前 locale 文案；未登记值原样返回（数据值不动）。 */
@Composable
private fun adventureTagDisplayName(tag: String): String = when (tag) {
    "全部" -> stringResource(R.string.explore_tag_all)
    "都市" -> stringResource(R.string.tag_urban)
    "言情" -> stringResource(R.string.tag_romance)
    "科幻" -> stringResource(R.string.tag_scifi)
    "奇幻" -> stringResource(R.string.tag_fantasy)
    "玄幻" -> stringResource(R.string.tag_xuanhuan)
    "仙侠" -> stringResource(R.string.tag_xianxia)
    "末世" -> stringResource(R.string.tag_apocalypse)
    "游戏" -> stringResource(R.string.tag_game)
    "其他" -> stringResource(R.string.tag_other)
    else -> tag
}

@Composable
fun RoomExploreScreen(
    rooms: List<RoomCardItem>,
    isLoading: Boolean,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRoomClick: (RoomCardItem) -> Unit,
    colors: ThemeColors,
    selectedTag: String = "全部",
    onTagClick: (String) -> Unit = {},
    showTagBar: Boolean = false,
    hasMore: Boolean = true,
    isLoadingMore: Boolean = false,
    onLoadMore: () -> Unit = {}
) {
    val gridState = rememberLazyGridState()

    // 防抖：防止 LaunchedEffect 在 isLoadingMore 快速切换时反复触发
    var lastLoadTime by remember { mutableLongStateOf(0L) }

    // 检测滚动到底，触发加载更多
    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val totalItems = gridState.layoutInfo.totalItemsCount
            lastVisible >= totalItems - 3 && hasMore && !isLoadingMore && totalItems > 0
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) {
            val now = System.currentTimeMillis()
            if (now - lastLoadTime > 500) {
                lastLoadTime = now
                onLoadMore()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text(stringResource(R.string.explore_search_rooms), color = colors.onSurface.copy(alpha = 0.5f)) },
            singleLine = true,
            shape = RoundedCornerShape(20.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.onBackground,
                unfocusedTextColor = colors.onBackground,
                cursorColor = colors.onBackground,
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f),
                focusedContainerColor = colors.surface.copy(alpha = 0.4f),
                unfocusedContainerColor = colors.surface.copy(alpha = 0.4f)
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() })
        )

        if (showTagBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ADVENTURE_TAGS.forEach { tag ->
                    val isSelected = tag == selectedTag
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (isSelected) colors.accent
                                else colors.surface.copy(alpha = 0.6f)
                            )
                            .clickable { onTagClick(tag) }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            adventureTagDisplayName(tag),
                            color = if (isSelected) Color.White else colors.onSurface,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.accent)
            }
        } else if (rooms.isEmpty()) {
            // 空态：区分"暂无数据"与"搜索/筛选无结果"
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (searchQuery.isBlank()) stringResource(R.string.explore_no_rooms)
                    else stringResource(R.string.explore_no_results),
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontSize = 15.sp
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp)
            ) {
                items(rooms, key = { it.roomId }) { room ->
                    RoomCard(room = room, onClick = { onRoomClick(room) }, colors = colors)
                }
                // 底部加载状态
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            isLoadingMore -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = colors.accent,
                                        strokeWidth = 2.dp
                                    )
                                    Text(
                                        stringResource(R.string.explore_loading_more),
                                        color = colors.onSurface.copy(alpha = 0.6f),
                                        fontSize = 14.sp
                                    )
                                }
                            }
                            !hasMore && rooms.isNotEmpty() -> {
                                Text(
                                    stringResource(R.string.explore_no_more),
                                    color = colors.onSurface.copy(alpha = 0.5f),
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomCard(room: RoomCardItem, onClick: () -> Unit, colors: ThemeColors) {
    Card(
        modifier = Modifier
            .padding(4.dp)
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = colors.card),
        shape = RoundedCornerShape(20.dp)
    ) {
        Box {
            AsyncImage(
                model = room.roomHeadImg,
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
                Text(room.roomName, color = Color.White, fontWeight = FontWeight.Bold)
                room.roomOpeningLine?.let {
                    Text(it, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 2)
                }
                room.tagList?.let { tags ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        tags.split(",").take(3).forEach { tag ->
                            val t = tag.trim()
                            if (t.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.25f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        t,
                                        color = Color.White,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
