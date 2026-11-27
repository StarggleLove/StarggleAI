package com.ai.stargglechat.ui.about

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.ui.aiitem.rememberThemeColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onNavigateBack: () -> Unit) {
    val colors = rememberThemeColors()
    val context = LocalContext.current
    var placeholderTitle by remember { mutableStateOf<String?>(null) }

    val versionName = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) {
            "1.0"
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about_title), color = colors.onBackground, fontWeight = FontWeight.Bold) },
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
            Text(
                "StarggleChat",
                color = colors.onBackground,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(R.string.about_version, versionName),
                color = colors.onSurface.copy(alpha = 0.7f),
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(20.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = colors.surface.copy(alpha = 0.55f)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        stringResource(R.string.about_data_title),
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.about_data_desc),
                        color = colors.onSurface.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            LegalRow(stringResource(R.string.about_terms)) { placeholderTitle = AppLocale.string(R.string.about_terms) }
            LegalRow(stringResource(R.string.about_privacy)) { placeholderTitle = AppLocale.string(R.string.about_privacy) }

            Spacer(modifier = Modifier.height(20.dp))
            Text(
                stringResource(R.string.about_placeholder_note),
                color = colors.onSurface.copy(alpha = 0.55f),
                fontSize = 12.sp
            )
        }
    }

    placeholderTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { placeholderTitle = null },
            containerColor = colors.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text(title, color = colors.onBackground) },
            text = {
                Text(
                    stringResource(R.string.about_legal_placeholder_body),
                    color = colors.onSurface,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { placeholderTitle = null }) {
                    Text(stringResource(R.string.about_got_it), color = colors.accent)
                }
            }
        )
    }
}

@Composable
private fun LegalRow(
    title: String,
    onClick: () -> Unit
) {
    val colors = rememberThemeColors()
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = colors.surface.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.15f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                color = colors.onBackground,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = colors.onSurface.copy(alpha = 0.5f)
            )
        }
    }
}
