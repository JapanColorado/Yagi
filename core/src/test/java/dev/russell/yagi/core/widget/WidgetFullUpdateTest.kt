package dev.russell.yagi.core.widget

import dev.russell.yagi.core.widget.base.BaseAppWidget
import dev.russell.yagi.core.widget.base.BaseAppWidget.WidgetContent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetFullUpdateTest {

    private val playing = WidgetContent(7L, "Episode", "https://example.com/cover.png", true, true, false, 17, listOf(3))

    @Test
    fun theTickingProgressAloneDoesNotRedrawTheWidget() {
        assertFalse(BaseAppWidget.needsFullUpdate(false, playing, playing.copy(), 1_000))
    }

    @Test
    fun anythingTheWidgetShowsChangingRedrawsIt() {
        assertTrue(BaseAppWidget.needsFullUpdate(false, null, playing, 0))
        assertTrue(BaseAppWidget.needsFullUpdate(false, playing, playing.copy(playing = false), 1_000))
        assertTrue(BaseAppWidget.needsFullUpdate(false, playing, playing.copy(mediaIdentifier = 8L), 1_000))
        assertTrue(BaseAppWidget.needsFullUpdate(false, playing, playing.copy(widgetIds = listOf(3, 4)), 1_000))
        assertTrue(BaseAppWidget.needsFullUpdate(false, playing, playing.copy(uiMode = 33), 1_000))
    }

    @Test
    fun forcedAndPeriodicUpdatesAlwaysRedraw() {
        assertTrue(BaseAppWidget.needsFullUpdate(true, playing, playing, 1_000))
        assertTrue(BaseAppWidget.needsFullUpdate(false, playing, playing, BaseAppWidget.FULL_UPDATE_INTERVAL_MS))
    }
}
