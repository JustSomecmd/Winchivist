package dev.jdtech.tubedroid.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Home's "Up next": one thing to carry on with, large, across the top of the page. [picture] fills
 * it, shown whole at the right and faded to dark at the left where the words are; then a small line
 * in [accent] ([eyebrow]), the [title], [byline] (who made it and how long is left), how far it
 * got, and its [buttons].
 */
@Composable
fun Billboard(
    eyebrow: String,
    title: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    picture: @Composable BoxScope.() -> Unit,
    byline: @Composable RowScope.() -> Unit = {},
    buttons: @Composable RowScope.() -> Unit,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(BILLBOARD_HEIGHT)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black)
                .clickable(onClick = onClick)
    ) {
        // The picture whole, at the right, over a blurred and dimmed copy of it that fills the
        // rest, so a wide window doesn't crop it
        Box(modifier = Modifier.fillMaxSize().blur(40.dp).alpha(0.35f)) { picture() }
        Box(modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().aspectRatio(16f / 9f)) {
            picture()
            // Its left edge fading into the dark side, with no line between them
            Box(
                modifier =
                    Modifier.fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to Color.Black.copy(alpha = 0.85f),
                                0.3f to Color.Transparent,
                            )
                        )
            )
        }
        // Dark at the left, where the words go, and along the bottom
        Box(
            modifier =
                Modifier.fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = 0.92f),
                            0.45f to Color.Black.copy(alpha = 0.7f),
                            1f to Color.Black.copy(alpha = 0.05f),
                        )
                    )
        )
        Box(
            modifier =
                Modifier.fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.55f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.6f),
                        )
                    )
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .widthIn(max = 560.dp)
                    .padding(start = 32.dp, end = 32.dp, bottom = 28.dp),
        ) {
            Text(
                text = eyebrow.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                byline()
            }
            progress?.let {
                Box(
                    modifier =
                        Modifier.widthIn(max = 360.dp)
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.25f))
                ) {
                    Box(
                        modifier =
                            Modifier.fillMaxHeight()
                                .fillMaxWidth(it.coerceIn(0f, 1f))
                                .background(accent)
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                buttons()
            }
        }
    }
}

/** The billboard's main button: play, in its accent. */
@Composable
fun BillboardPlay(label: String, accent: Color, onClick: () -> Unit, icon: String = "ic_play") {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        AppIcon(name = icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text = label, modifier = Modifier.padding(start = 8.dp))
    }
}

/** One of the billboard's other buttons, on a light glass. */
@Composable
fun BillboardButton(label: String, icon: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = Color.White.copy(alpha = 0.16f),
                contentColor = Color.White,
            ),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        AppIcon(name = icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text = label, modifier = Modifier.padding(start = 8.dp))
    }
}

/** The billboard's byline text, in white on its dark side. */
@Composable
fun BillboardText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White.copy(alpha = 0.8f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** How tall Home's "Up next" is. */
val BILLBOARD_HEIGHT = 300.dp
