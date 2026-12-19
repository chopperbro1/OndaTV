package com.ondatv.ui.onboarding

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.remote.pairing.PairingInfo
import com.ondatv.ui.common.hairlineBorder
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaAccentBorder
import com.ondatv.ui.theme.OndaBackground
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaSurfaceElevated
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The panel that points a phone at a page served by this TV, shown during
 * onboarding and in Settings. Purely informational and never focusable, so it
 * does not change where the D-pad goes. [footer] goes below the code.
 */
@Composable
internal fun PhoneEntrySection(
    info: PairingInfo,
    title: String,
    modifier: Modifier = Modifier,
    footer: @Composable ColumnScope.() -> Unit,
) {
    val qrCode by produceState<ImageBitmap?>(initialValue = null, key1 = info.url) {
        value = withContext(Dispatchers.Default) { qrCodeBitmap(info.url) }
    }
    val cardShape = RoundedCornerShape(OndaRadius.lg)
    val qrFrameShape = RoundedCornerShape(OndaRadius.md)
    val codeShape = RoundedCornerShape(OndaRadius.sm)

    Row(
        modifier
            .widthIn(max = 864.dp)
            .fillMaxWidth()
            .clip(cardShape)
            .background(OndaSurfaceElevated.copy(alpha = 0.88f))
            .hairlineBorder(OndaAccentBorder.copy(alpha = 0.34f), cardShape)
            .padding(22.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        qrCode?.let { bitmap ->
            Box(
                Modifier
                    .clip(qrFrameShape)
                    .background(Color.White)
                    .padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "QR code for ${info.url}",
                    filterQuality = FilterQuality.None,
                    modifier = Modifier.size(160.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = OndaOnSurface)
            Text(
                "On the same network, scan the code or open this address:",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )
            Text(
                text = info.url,
                style = MaterialTheme.typography.titleMedium,
                color = OndaAccent,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "Then enter this code:",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )
            Box(
                Modifier
                    .clip(codeShape)
                    .background(OndaBackground.copy(alpha = 0.72f))
                    .hairlineBorder(OndaAccentBorder, codeShape)
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    // Grouped for reading across a room; the phone form ignores the space.
                    info.code.chunked(3).joinToString(" "),
                    style = MaterialTheme.typography.headlineLarge,
                    color = OndaOnSurface,
                )
            }
            Spacer(Modifier.height(2.dp))
            footer()
        }
    }
}
