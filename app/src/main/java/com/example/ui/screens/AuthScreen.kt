package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.GoogleLoginActions

@Composable
fun AuthScreen(onAuthSuccess: () -> Unit, onContinueAsGuest: () -> Unit, allowAutoSignIn: Boolean = true) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
        contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
        ) {
            Image(painterResource(R.drawable.ic_qifei_icon_clean), null, Modifier.size(84.dp).clip(MaterialTheme.shapes.extraLarge))
            Text("启悱", style = MaterialTheme.typography.displayLarge, color = MaterialTheme.colorScheme.onBackground)
            Text("写下思路，卡住时再看提示。", textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("登录后可跨设备同步。游客记录保存在本机，服务器备份可在笔记设置中管理。", Modifier.padding(top = 24.dp),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            GoogleLoginActions(onAuthSuccess, onContinueAsGuest, guest = false, allowAutoSignIn = allowAutoSignIn)
        }
    }
}
