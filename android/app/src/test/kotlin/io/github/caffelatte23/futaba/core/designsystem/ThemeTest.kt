package io.github.caffelatte23.futaba.core.designsystem

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemeTest {
    @Test
    fun lightSchemeUsesAccentForContainer() {
        assertThat(LightScheme.primaryContainer).isEqualTo(FutabaColors.Accent)
        assertThat(LightScheme.onPrimaryContainer).isEqualTo(LightScheme.onPrimary)
    }

    @Test
    fun darkSchemeUsesAccentForContainer() {
        assertThat(DarkScheme.primaryContainer).isEqualTo(FutabaColors.Accent)
        assertThat(DarkScheme.onPrimaryContainer).isEqualTo(DarkScheme.onPrimary)
    }
}
