@file:OptIn(ExperimentalMaterial3Api::class)
package com.ai.stargglechat.ui.aiitem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import com.ai.stargglechat.data.model.RoleCardItem
import com.ai.stargglechat.R

@Composable
fun RoleExploreScreen(
    roles: List<RoleCardItem>,
    isLoading: Boolean,
    searchQuery: String,
    activeFilters: Set<String>,
    onSearchChange: (String) -> Unit,
    onSearch: () -> Unit,
    onFilterToggle: (String) -> Unit,
    onRoleClick: (RoleCardItem) -> Unit,
    colors: ThemeColors,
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
            placeholder = { Text(stringResource(R.string.explore_search_roles), color = colors.onSurface.copy(alpha = 0.5f)) },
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

        ScrollableTags(
            tags = listOf("all", "男性", "女性", "可爱", "成熟", "冷酷", "病娇"),
            activeFilters = activeFilters,
            onToggle = onFilterToggle,
            colors = colors
        )

        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.accent)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp)
            ) {
                items(roles, key = { it.roleId }) { role ->
                    RoleCard(role = role, onClick = { onRoleClick(role) }, colors = colors)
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
                            !hasMore && roles.isNotEmpty() -> {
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

/** 标签显示名映射：API/DB 哨兵值 → 当前 locale 文案；未登记值原样返回（数据值不动）。 */
@Composable
private fun roleTagDisplayName(tag: String): String = when (tag) {
    "all" -> stringResource(R.string.explore_tag_all)
    "男性" -> stringResource(R.string.tag_male)
    "女性" -> stringResource(R.string.tag_female)
    "可爱" -> stringResource(R.string.tag_cute)
    "成熟" -> stringResource(R.string.tag_mature)
    "冷酷" -> stringResource(R.string.tag_cold)
    "病娇" -> stringResource(R.string.tag_yandere)
    else -> tag
}

@Composable
private fun ScrollableTags(
    tags: List<String>,
    activeFilters: Set<String>,
    onToggle: (String) -> Unit,
    colors: ThemeColors
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        tags.forEach { tag ->
            val selected = if (tag == "all") activeFilters.isEmpty() else activeFilters.contains(tag)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        if (selected) colors.accent
                        else colors.surface.copy(alpha = 0.6f)
                    )
                    .clickable { onToggle(tag) }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    roleTagDisplayName(tag),
                    color = if (selected) Color.White else colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun RoleCard(role: RoleCardItem, onClick: () -> Unit, colors: ThemeColors) {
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
                model = role.roleHeadImg,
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
                    role.roleName,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 1
                )
                role.customContent?.let {
                    Text(it, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 2)
                }
            }
        }
    }
}