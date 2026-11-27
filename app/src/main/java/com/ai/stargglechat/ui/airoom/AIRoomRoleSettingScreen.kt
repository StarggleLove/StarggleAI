package com.ai.stargglechat.ui.airoom

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import com.ai.stargglechat.R
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.ui.aiitem.rememberThemeColors
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIRoomRoleSettingScreen(
    viewModel: AIRoomRoleSettingViewModel,
    roomId: String,
    userId: String,
    onNavigateBack: () -> Unit,
    onSaveComplete: () -> Unit = {}
) {
    val colors = rememberThemeColors()
    val context = LocalContext.current

    val availableRoles by viewModel.availableRoles.collectAsState()
    val selectedRoles by viewModel.selectedRoles.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()

    var searchKeyword by remember { mutableStateOf("") }
    var displayKeyword by remember { mutableStateOf("") }

    LaunchedEffect(roomId, userId) {
        viewModel.loadData(roomId, userId)
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    // Debounced local search
    LaunchedEffect(searchKeyword) {
        delay(300)
        displayKeyword = searchKeyword
    }

    // Merge selected first, then available — selected always show at top
    val allRoles = remember(selectedRoles, availableRoles) {
        selectedRoles + availableRoles
    }

    val filteredRoles = remember(allRoles, displayKeyword) {
        if (displayKeyword.isBlank()) allRoles
        else allRoles.filter {
            it.roleName.contains(displayKeyword, ignoreCase = true)
        }
    }

    val selectedIds = remember(selectedRoles) {
        selectedRoles.map { it.roleId }.toSet()
    }

    val isAtMax = selectedRoles.size >= 1

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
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
            .imePadding()
            .navigationBarsPadding(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.room_scene_members_title), color = colors.onBackground, fontWeight = FontWeight.Bold)
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBackIosNew, contentDescription = stringResource(R.string.room_back_desc), tint = colors.onBackground)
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
                .padding(horizontal = 16.dp)
        ) {
            // Status summary
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.room_selected_roles),
                    color = colors.onBackground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.width(10.dp))
                Surface(
                    color = if (selectedRoles.size >= 1) Color(0xFF10B981) else Color(0xFFEF4444),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        "${selectedRoles.size}/1",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (selectedRoles.size < 1) {
                    Text(
                        stringResource(R.string.room_min_one_role),
                        color = Color(0xFFEF4444).copy(alpha = 0.85f),
                        fontSize = 12.sp
                    )
                } else if (isAtMax) {
                    Text(
                        stringResource(R.string.room_max_reached),
                        color = colors.onSurface.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }
            }

            // Search bar
            OutlinedTextField(
                value = searchKeyword,
                onValueChange = { searchKeyword = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.room_search_roles_hint), color = colors.onSurface.copy(alpha = 0.5f)) },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = colors.onSurface.copy(alpha = 0.5f))
                },
                trailingIcon = {
                    if (searchKeyword.isNotBlank()) {
                        IconButton(onClick = { searchKeyword = "" }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.room_clear_desc), tint = colors.onSurface.copy(alpha = 0.6f))
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                    focusedContainerColor = Color.White.copy(alpha = 0.06f),
                    unfocusedContainerColor = Color.White.copy(alpha = 0.04f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = colors.accent
                ),
                shape = RoundedCornerShape(25.dp)
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Unified role list
            if (filteredRoles.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.SearchOff,
                            contentDescription = null,
                            tint = colors.onSurface.copy(alpha = 0.3f),
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.room_no_matching_roles),
                            color = colors.onSurface.copy(alpha = 0.4f),
                            fontSize = 14.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(filteredRoles, key = { it.roleId }) { role ->
                        val isSelected = role.roleId in selectedIds
                        RoleCard(
                            role = role,
                            isSelected = isSelected,
                            disabled = !isSelected && isAtMax,
                            onToggle = {
                                if (isSelected) {
                                    viewModel.removeRoles(listOf(role.roleId))
                                } else {
                                    viewModel.addRoles(listOf(role.roleId))
                                }
                            },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // Loading overlay
    if (isLoading) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = colors.accent)
        }
    }
}

@Composable
private fun RoleCard(
    role: RoleCardEntity,
    isSelected: Boolean,
    disabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = rememberThemeColors()
    val borderColor = when {
        isSelected -> colors.accent.copy(alpha = 0.5f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val bgColor = when {
        isSelected -> colors.accent.copy(alpha = 0.08f)
        disabled -> Color.White.copy(alpha = 0.02f)
        else -> Color.White.copy(alpha = 0.04f)
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .border(1.5.dp, borderColor, RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !disabled) { onToggle() }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = role.roleHeadImg.ifBlank { null },
                contentDescription = role.roleName,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, Color.White.copy(alpha = 0.15f), CircleShape),
                contentScale = ContentScale.Crop,
                placeholder = painterResource(R.drawable.default_avatar),
                error = painterResource(R.drawable.default_avatar),
                fallback = painterResource(R.drawable.default_avatar)
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    role.roleName,
                    color = if (disabled) Color.White.copy(alpha = 0.35f) else Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!role.customContent.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        role.customContent,
                        color = Color.White.copy(alpha = if (disabled) 0.25f else 0.5f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        color = Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            role.roleSex ?: stringResource(R.string.room_unknown),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            color = Color.White.copy(alpha = if (disabled) 0.3f else 0.7f),
                            fontSize = 11.sp
                        )
                    }
                    Surface(
                        color = Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            if (!role.roleAge.isNullOrBlank()) stringResource(R.string.room_age_years, role.roleAge) else stringResource(R.string.room_age_unknown),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            color = Color.White.copy(alpha = if (disabled) 0.3f else 0.7f),
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Switch(
                checked = isSelected,
                onCheckedChange = { onToggle() },
                enabled = !disabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = colors.accent,
                    uncheckedThumbColor = Color.White.copy(alpha = 0.5f),
                    uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
                    disabledCheckedThumbColor = Color.White.copy(alpha = 0.3f),
                    disabledCheckedTrackColor = colors.accent.copy(alpha = 0.2f),
                    disabledUncheckedThumbColor = Color.White.copy(alpha = 0.15f),
                    disabledUncheckedTrackColor = Color.White.copy(alpha = 0.05f)
                )
            )
        }
    }
}
