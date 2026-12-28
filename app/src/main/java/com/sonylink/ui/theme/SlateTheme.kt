package com.sonylink.ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

/**
 * Dark Slate palette inspired by Readest / ddia.vonng.com.
 */
object SlateColors {
    val BgPrimary = Color(0xFF0B1119)
    val BgDeep = Color(0xFF080D14)
    val PureBlack = Color(0xFF000000)

    val SurfaceBar = Color(0xFF0E1622)
    val SurfaceCard = Color(0xFF131D2B)
    val SurfaceChip = Color(0xFF162232)
    val SurfaceSelected = Color(0xFF182538)

    val BorderSubtle = Color(0xFF1F2E40)
    val BorderCard = Color(0xFF243447)
    val BorderAccentMuted = Color(0xFF4A6F98)

    val TextStrong = Color(0xFFF4F8FC)
    val TextPrimary = Color(0xFFE8EEF6)
    val TextCode = Color(0xFFE2EBF5)
    val TextMuted = Color(0xFF9EB1C7)

    val Accent = Color(0xFF8DB9E8)
    val AccentBar = Color(0xFF638EC0)
    val Heart = Color(0xFFE06C75)
    val OnlineMint = Color(0xFF72C69B)
}

private val DarkSlateColorScheme = darkColorScheme(
    primary = SlateColors.Accent,
    onPrimary = SlateColors.BgDeep,
    secondary = SlateColors.AccentBar,
    onSecondary = SlateColors.TextStrong,
    background = SlateColors.BgPrimary,
    onBackground = SlateColors.TextPrimary,
    surface = SlateColors.SurfaceCard,
    onSurface = SlateColors.TextPrimary,
    surfaceVariant = SlateColors.SurfaceChip,
    onSurfaceVariant = SlateColors.TextMuted,
    outline = SlateColors.BorderCard,
    outlineVariant = SlateColors.BorderSubtle,
    error = SlateColors.Heart
)

val SlateTypography = Typography(
    titleMedium = TextStyle(
        color = SlateColors.TextStrong,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp
    ),
    bodyMedium = TextStyle(
        color = SlateColors.TextPrimary,
        fontSize = 14.sp,
        lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        color = SlateColors.TextMuted,
        fontSize = 12.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        color = SlateColors.TextCode,
        fontSize = 12.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        color = SlateColors.TextMuted,
        fontSize = 10.sp
    )
)

@Composable
fun SonyLinkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkSlateColorScheme,
        typography = SlateTypography,
        content = content
    )
}

/**
 * Readest / Adwaita ripple-free click modifier (DESIGN.md §2.5 & §9):
 * suppresses Material radial ripple inks and scale transforms, using a calm 150ms opacity shift.
 */
fun Modifier.slateClickable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val alpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.72f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "slatePressAlpha"
    )
    this
        .graphicsLayer { this.alpha = alpha }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick
        )
}

/**
 * Ripple-free combined tap + long-press modifier for entering batch selection mode in photo grids.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.slateCombinedClickable(
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val alpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.78f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "slateCombinedPressAlpha"
    )
    this
        .graphicsLayer { this.alpha = alpha }
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onLongClick = onLongClick,
            onClick = onClick
        )
}

/**
 * Protects edge-anchored bars from camera punch-holes and side navigation bars when rotated to landscape.
 */
@Composable
fun Modifier.horizontalSafeCutoutPadding(): Modifier =
    this.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

/**
 * Minimal Readest Dark Slate confirmation dialog for destructive actions (DESIGN.md §4.6 & §6).
 */
@Composable
fun SlateDeleteConfirmDialog(
    title: String,
    description: String,
    confirmLabel: String = "删除",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SlateColors.SurfaceCard)
                .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(12.dp))
                .padding(20.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = SlateColors.TextStrong
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = SlateColors.TextMuted
            )
            Spacer(modifier = Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                        .slateClickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "取消",
                        fontSize = 13.sp,
                        color = SlateColors.TextPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SlateColors.Heart.copy(alpha = 0.16f))
                        .border(1.dp, SlateColors.Heart.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                        .slateClickable(onClick = onConfirm),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = confirmLabel,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SlateColors.Heart
                    )
                }
            }
        }
    }
}
