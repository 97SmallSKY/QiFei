package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.CrystallizationCard
import com.example.domain.UserProfile
import com.example.ui.components.PermissionCenterCard
import com.example.ui.theme.LocalQiFeiColors

@Composable
fun CrystalArchiveScreen(
    profile: UserProfile?,
    cards: List<CrystallizationCard>,
    userEmail: String?,
    isGuestMode: Boolean,
    onPromptGoogleSignIn: () -> Unit,
    onLaunchReforge: (CrystallizationCard) -> Unit,
    onStartFromTeaser: (String, String) -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier
) {
    val qiFeiColors = LocalQiFeiColors.current
    val unripeCards = cards.filter { it.unripeFruit }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Only-ever-growing Lifelong Scholar Monument
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.LocalFireDepartment, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("蓄火里程碑（只增不减）", style = MaterialTheme.typography.titleLarge)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        BigStat("累计思考", "${profile?.totalThinkMinutes ?: 0} 分钟")
                        BigStat("顿悟结晶", "${profile?.totalEpiphanies ?: 0} 张")
                        BigStat("余温火种", "${profile?.emberCount ?: 0} 颗")
                    }
                    Text(
                        text = "每连续守约 5 天自动积蓄 1 颗「余温火种」，偶遇突发断签时自动消耗保全连胜。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 2. Unripe Fruit Delayed Reforge Queue
        if (unripeCards.isNotEmpty()) {
            item {
                Text("未熟之果 · 延迟重炼队列（${unripeCards.size}）", style = MaterialTheme.typography.titleMedium, color = qiFeiColors.sealAccent)
            }
            items(unripeCards, key = { "unripe_${it.id}" }) { card ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = qiFeiColors.sealContainer.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, qiFeiColors.sealAccent.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("本题曾动用 L3 提示或触发熔断，需间隔重炼变式题直至彻底内化。", style = MaterialTheme.typography.bodySmall)
                        Button(
                            onClick = { onLaunchReforge(card) },
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("reforge_card_${card.id}")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("立即发起变式重炼")
                        }
                    }
                }
            }
        }

        // 3. Crystallization Cards Library
        item {
            Text("个人认知结晶馆（${cards.size} 张）", style = MaterialTheme.typography.titleMedium)
        }

        if (cards.isEmpty()) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "还没有认知结晶卡。前往「今日闭关」完成一次独立推演与费曼复述，你的原始卡点、顿悟瞬间与明日引子将凝结于此。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(cards, key = { it.id }) { card ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = card.domain,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (card.reforgedCount > 0) {
                                Text("已重炼 ${card.reforgedCount} 次", style = MaterialTheme.typography.labelSmall, color = qiFeiColors.jadePositive)
                            }
                        }

                        Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        CrystalSection("原始卡点", card.originalStuckPoint)
                        CrystalSection("顿悟瞬间", card.ahaMoment)
                        CrystalSection("最终表述", card.finalArticulation)

                        HorizontalDivider(color = qiFeiColors.borderSubtle)

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("明日问题引子（蔡格尼克效应）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(card.tomorrowTeaser, style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(
                                    onClick = { onStartFromTeaser(card.domain, card.tomorrowTeaser) },
                                    modifier = Modifier.fillMaxWidth().height(48.dp)
                                ) {
                                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("以此引子开启新闭关")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Unified Permission & Privacy Authorization Center
        item {
            PermissionCenterCard()
        }

        // 5. Account & Cloud Sync / Sign Out
        item {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isGuestMode) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${profile?.displayName ?: "游客学子"}（游客模式）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "当前所有推演、规则分与契约记录均保存在本机；需要多设备云端同步时可随时登录 Google 账号。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onPromptGoogleSignIn,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("prompt_google_sync_button")
                            ) {
                                Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("登录 Google 开启云同步")
                            }
                            OutlinedButton(
                                onClick = onSignOut,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("exit_guest_mode_button")
                            ) {
                                Text("返回登录页")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile?.displayName ?: "书院学子", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(userEmail ?: "Google 云端同步已开启", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = onSignOut,
                            modifier = Modifier.height(48.dp).testTag("sign_out_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("退出登录")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BigStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CrystalSection(label: String, content: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(content, style = MaterialTheme.typography.bodyMedium)
    }
}
