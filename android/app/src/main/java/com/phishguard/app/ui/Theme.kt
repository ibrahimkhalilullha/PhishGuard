package com.phishguard.app.ui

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
import com.phishguard.app.data.RiskLevel

val ThreatRed = Color(0xFFD32F2F)
val SuspiciousAmber = Color(0xFFF59E0B)
val SafeGreen = Color(0xFF2E7D32)

fun RiskLevel.color() = when (this) {
    RiskLevel.THREAT -> ThreatRed
    RiskLevel.SUSPICIOUS -> SuspiciousAmber
    RiskLevel.SAFE -> SafeGreen
}

fun RiskLevel.label() = when (this) {
    RiskLevel.THREAT -> "Threat"
    RiskLevel.SUSPICIOUS -> "Suspicious"
    RiskLevel.SAFE -> "Safe"
}

@Composable
fun PhishGuardTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFF8AB4F8))
        else -> lightColorScheme(primary = Color(0xFF1A56DB))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
