package io.github.caffelatte23.futaba.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.caffelatte23.futaba.R

/** Header logo: the yellow sprout (decorative) and the bold wordmark, which is read as a heading. */
@Composable
fun FutabaLogo(
    modifier: Modifier = Modifier,
    glyphSize: Dp = 30.dp,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(R.drawable.ic_futaba_glyph),
            contentDescription = null,
            modifier = Modifier.size(glyphSize).testTag(GLYPH_TAG),
            tint = FutabaColors.Accent,
        )
        Text(
            "Futaba",
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}

internal const val GLYPH_TAG = "futaba-logo-glyph"
