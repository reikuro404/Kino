package com.reikuro.kino.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class KinoTutorialStep(
    val tabIndex: Int?,
    val icon: ImageVector,
    val title: String,
    val body: String,
)

private val KINO_STEPS = listOf(
    KinoTutorialStep(
        tabIndex = 0,
        icon = Icons.Default.Folder,
        title = "Folders & Universal Codecs",
        body = "Browse local videos grouped by folder. Powered by Media3 + Jellyfin FFmpeg to play MKV, AVI, FLV, WebM, HEVC, AV1, AC3, DTS, and ASS/SRT subtitles.",
    ),
    KinoTutorialStep(
        tabIndex = 2,
        icon = Icons.Default.Download,
        title = "YouTube Multi-Quality, Audio & Channels",
        body = "Live search YouTube, tap any video to preview, tap ↓ for 1080p/720p/360p or Audio Only (M4A), hold to multi-select, or tap a channel name to browse its catalog.",
    ),
    KinoTutorialStep(
        tabIndex = null,
        icon = Icons.Default.Public,
        title = "Network & Tor (.onion) Streaming",
        body = "Tap the Globe icon in the top bar to stream HTTP, HLS, DASH, RTSP, or .onion URLs automatically routed via Tor SOCKS5 (Orbot 127.0.0.1:9050).",
    ),
    KinoTutorialStep(
        tabIndex = null,
        icon = Icons.Default.TouchApp,
        title = "Next Player Gestures",
        body = "In the player: swipe left for Brightness, swipe right for Volume, swipe horizontally to Seek, double-tap to jump 10s, and hold anywhere for 2.0x speed.",
    ),
    KinoTutorialStep(
        tabIndex = null,
        icon = Icons.Default.Equalizer,
        title = "200% Boost, EQ, Subtitles & PiP",
        body = "Boost quiet videos up to 200%, apply EQ presets, switch audio/subtitle tracks, search OpenSubtitles online, or pop into Picture-in-Picture.",
    ),
)

@Composable
fun TermsDialog(
    canDismiss: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (canDismiss) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = canDismiss, dismissOnClickOutside = canDismiss)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF14141C))
                .border(1.dp, Color(0xFF27272A), RoundedCornerShape(22.dp))
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Security, null, tint = Color(0xFF22D3EE))
                Spacer(Modifier.width(10.dp))
                Text("Terms, Privacy & Disclaimer", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            }
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("1. Personal Use & Copyright", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    "Kino is a free, ad-free personal media player. You are solely responsible for ensuring that any media you stream or download complies with applicable laws and source platform terms.",
                    color = Color(0xFFA1A1AA), fontSize = 12.sp, lineHeight = 18.sp
                )
                Text("2. Zero Ads, Zero Telemetry", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    "Kino contains no ads, no analytics, and no tracking. Playback history and preferences remain strictly on your device.",
                    color = Color(0xFFA1A1AA), fontSize = 12.sp, lineHeight = 18.sp
                )
                Text("3. Network, Tor & Third-Party APIs", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    "YouTube search/downloads, OpenSubtitles search, and Tor SOCKS5 proxy connections are initiated directly from your device to user-requested endpoints. Kino does not host any media or run any proxy nodes.",
                    color = Color(0xFFA1A1AA), fontSize = 12.sp, lineHeight = 18.sp
                )
                Text("4. No Warranty", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    "Provided \"as is\" without warranty of any kind. Made by Reikuro404.",
                    color = Color(0xFFA1A1AA), fontSize = 12.sp, lineHeight = 18.sp
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = { if (canDismiss) onDismiss() else onAccept() }) {
                    Text(if (canDismiss) "Close" else "I Agree & Continue")
                }
            }
        }
    }
}

@Composable
fun TutorialOverlay(
    step: Int,
    onStepChange: (Int) -> Unit,
    onFinish: () -> Unit,
    onSwitchTab: (Int) -> Unit,
) {
    val cur = KINO_STEPS[step.coerceIn(0, KINO_STEPS.lastIndex)]
    LaunchedEffect(step) {
        cur.tabIndex?.let(onSwitchTab)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xAA000000)),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .navigationBarsPadding()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF14141C))
                .border(1.5.dp, Color(0xFF22D3EE), RoundedCornerShape(20.dp))
                .padding(18.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x2222D3EE))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(cur.icon, null, tint = Color(0xFF22D3EE), modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("STEP ${step + 1} OF ${KINO_STEPS.size}", color = Color(0xFF22D3EE), fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                }
                TextButton(onClick = onFinish) { Text("Skip", color = Color(0xFFA1A1AA)) }
            }
            Spacer(Modifier.height(8.dp))
            Text(cur.title, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            Spacer(Modifier.height(6.dp))
            Text(cur.body, color = Color(0xFFA1A1AA), fontSize = 13.sp, lineHeight = 19.sp)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (step > 0) {
                    OutlinedButton(onClick = { onStepChange(step - 1) }) { Text("Back") }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                Button(onClick = {
                    if (step >= KINO_STEPS.lastIndex) onFinish() else onStepChange(step + 1)
                }) {
                    Text(if (step >= KINO_STEPS.lastIndex) "Finish" else "Next")
                }
            }
        }
    }
}
