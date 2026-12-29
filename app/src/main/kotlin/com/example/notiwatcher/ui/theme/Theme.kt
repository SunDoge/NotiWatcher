/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.example.notiwatcher.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = primaryDark,
    onPrimary = Color(0xFF00344A),
    secondaryContainer = Color(0xFF294351),
    onSecondaryContainer = Color(0xFFBDD8EA),
    surface = Color(0xFF101416),
    surfaceContainer = Color(0xFF192126),
    outline = Color(0xFF89939A),
    surfaceContainerHigh = Color(0xFF272A2D),
    onSurface = Color(0xFFE0E3E6),
    onSurfaceVariant = Color(0xFFBFC8CF),
    outlineVariant = Color(0xFF40484E),
    primaryContainer = primaryContainerDark,
    secondary = secondaryDark,
    tertiary = tertiaryDark
)

private val LightColorScheme = lightColorScheme(
    primary = primaryLight,
    secondaryContainer = Color(0xFFCFEAFD),
    onSecondaryContainer = Color(0xFF344D5C),
    surface = Color(0xFFF7F9FD),
    surfaceContainer = Color(0xFFEBF1F7),
    outline = Color(0xFF707981),
    surfaceContainerHigh = Color(0xFFE6E8EC),
    onSurface = Color(0xFF191C1F),
    onSurfaceVariant = Color(0xFF40484E),
    outlineVariant = Color(0xFFBFC8CF),
    primaryContainer = primaryContainerLight,
    secondary = secondaryLight,
    tertiary = tertiaryLight
)

@Composable
fun NotiWatcherTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

