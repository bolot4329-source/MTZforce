package com.bluequark.mtzforge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.bluequark.mtzforge.ui.MainScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val scheme = if (isSystemInDarkTheme()) {
                darkColorScheme(
                    primary = Color(0xFF5B9BFF),
                    onPrimary = Color(0xFF061B38),
                    primaryContainer = Color(0xFF1A345C),
                    onPrimaryContainer = Color(0xFFD8E7FF),
                    secondary = Color(0xFFF2B84B),
                    onSecondary = Color(0xFF2B1D00),
                    secondaryContainer = Color(0xFF3E2D0A),
                    onSecondaryContainer = Color(0xFFFFE5B4),
                    background = Color(0xFF0E1116),
                    onBackground = Color(0xFFEDF1F7),
                    surface = Color(0xFF141820),
                    onSurface = Color(0xFFEDF1F7),
                    surfaceVariant = Color(0xFF1E2430),
                    onSurfaceVariant = Color(0xFFA3B0C2),
                    outline = Color(0xFF364152),
                    error = Color(0xFFF87171),
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF1D64D8),
                    onPrimary = Color(0xFFFFFFFF),
                    primaryContainer = Color(0xFFDCE8FF),
                    onPrimaryContainer = Color(0xFF0B2A63),
                    secondary = Color(0xFFB47B09),
                    onSecondary = Color(0xFFFFFFFF),
                    secondaryContainer = Color(0xFFFFEBC2),
                    onSecondaryContainer = Color(0xFF3A2500),
                    background = Color(0xFFF6F8FB),
                    onBackground = Color(0xFF111827),
                    surface = Color(0xFFFFFFFF),
                    onSurface = Color(0xFF111827),
                    surfaceVariant = Color(0xFFE9EEF5),
                    onSurfaceVariant = Color(0xFF4B5565),
                    outline = Color(0xFFC5CEDB),
                    error = Color(0xFFC62828),
                )
            }
            MaterialTheme(colorScheme = scheme) {
                MainScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ThemeApply.ensureKeeper(this)
    }
}
