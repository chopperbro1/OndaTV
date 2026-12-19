package com.ondatv.ui.onboarding

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.remote.pairing.PairingInfo
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaOnSurfaceMuted

/**
 * The panel that points a phone at a page served by this TV, shown during
 * onboarding and in Settings. Purely informational and never focusable, so it
 * does not change where the D-pad goes. [footer] goes below the code.
 */
@Composable
internal fun PhoneEntrySection(
    info: PairingInfo,
    title: String,
    footer: @Composable ColumnScope.() -> Unit,
) {
    val qrCode = remember(info.url) { qrCodeBitmap(info.url) }
    Row(
        Modifier
            .width(760.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(OndaGlass)
            .padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (qrCode != null) {
            Image(
                bitmap = qrCode,
                contentDescription = "QR code for ${info.url}",
                filterQuality = FilterQuality.None,
                modifier = Modifier
                    .size(180.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(
                "On the same network, scan the code or open this address:",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )
            Text(info.url, style = MaterialTheme.typography.titleMedium)
            Text(
                "Then enter this code:",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )
            Text(
                // Grouped for reading across a room; the phone form ignores the space.
                info.code.chunked(3).joinToString(" "),
                style = MaterialTheme.typography.displayLarge,
            )
            footer()
        }
    }
}
