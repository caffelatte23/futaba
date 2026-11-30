package io.github.caffelatte23.futaba.entry.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.SizeMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CaptureWidgetSizeTest {
    @Test
    fun `uses three responsive sizes`() {
        assertThat(CaptureWidget().sizeMode)
            .isEqualTo(SizeMode.Responsive(setOf(DpSize(40.dp, 40.dp), DpSize(180.dp, 40.dp), DpSize(224.dp, 110.dp))))
    }
}
