package com.stave.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.stave.data.AppLinks
import com.stave.data.settings.SettingsStore
import com.stave.domain.model.Score
import com.stave.domain.model.Setlist
import com.stave.domain.repository.ScoreRepository
import com.stave.domain.repository.SetlistRepository
import com.stave.ui.theme.StavePalette
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun scores(): ScoreRepository
    fun setlists(): SetlistRepository
    fun settings(): SettingsStore
}

/** What the widget shows: where you left off, recent scores and setlists. */
private class WidgetData(val recent: List<Score>, val setlists: List<Setlist>, val accent: Color)

/**
 * Home-screen widget: "continue" with the score you were reading (at your page), then recent
 * scores and setlists, each one tap away. Small sizes show just the first; bigger ones more.
 */
class StaveWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val all = app.scores().observeScores().first()
        val data = WidgetData(
            recent = all.filter { it.lastOpened != null }.sortedByDescending { it.lastOpened }.ifEmpty { all.sortedByDescending { it.dateAdded } }.take(5),
            setlists = app.setlists().observeSetlists().first().sortedByDescending { it.dateModified }.take(3),
            accent = Color(app.settings().settings.first().accentArgb),
        )
        provideContent { Content(context, data) }
    }

    @Composable
    private fun Content(context: Context, d: WidgetData) {
        val size = LocalSize.current
        val paper = ColorProvider(StavePalette.Cream, StavePalette.Night)
        val ink = ColorProvider(StavePalette.Ink, StavePalette.NightInk)
        val subtle = ColorProvider(Color(0xFF6B6A64), Color(0xFF9C9A92))
        // Dark accents (like the default navy) are lifted at night so they stay readable.
        val accent = ColorProvider(d.accent, androidx.compose.ui.graphics.lerp(d.accent, StavePalette.NightInk, if (d.accent.luminance() < 0.2f) 0.55f else 0.1f))
        val mono = FontFamily.Monospace

        Column(
            GlanceModifier.fillMaxSize().background(paper).cornerRadius(16.dp).padding(14.dp),
        ) {
            val first = d.recent.firstOrNull()
            if (first == null) {
                Box(GlanceModifier.fillMaxSize().clickable(actionStartActivity(android.content.Intent(context, com.stave.MainActivity::class.java))), contentAlignment = Alignment.Center) {
                    Text("Stave\nImport music to start", style = TextStyle(color = subtle, fontFamily = mono, fontSize = 13.sp))
                }
                return@Column
            }
            // Continue where you left off.
            Row(
                GlanceModifier.fillMaxWidth().clickable(actionStartActivity(AppLinks.score(context, first.id)))
                    .semantics { contentDescription = "Continue ${first.title}" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(GlanceModifier.size(6.dp, 34.dp).background(accent).cornerRadius(3.dp)) {}
                Spacer(GlanceModifier.width(10.dp))
                Column {
                    Text("CONTINUE", style = TextStyle(color = accent, fontFamily = mono, fontSize = 10.sp, fontWeight = FontWeight.Bold))
                    Text(first.title, maxLines = 1, style = TextStyle(color = ink, fontFamily = mono, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                    Text(
                        listOf(first.composer, if (first.pageCount > 1) "page ${first.lastPage + 1} of ${first.pageCount}" else "").filter { it.isNotBlank() }.joinToString(" · "),
                        maxLines = 1, style = TextStyle(color = subtle, fontFamily = mono, fontSize = 11.sp),
                    )
                }
            }
            if (size.height < MEDIUM.height) return@Column

            val rest = d.recent.drop(1).take(if (size.height >= LARGE.height) 4 else 2)
            if (rest.isNotEmpty()) {
                Spacer(GlanceModifier.height(12.dp))
                Text("RECENT", style = TextStyle(color = subtle, fontFamily = mono, fontSize = 10.sp))
                rest.forEach { s ->
                    Text(
                        s.title, maxLines = 1,
                        style = TextStyle(color = ink, fontFamily = mono, fontSize = 13.sp),
                        modifier = GlanceModifier.fillMaxWidth().padding(vertical = 5.dp).clickable(actionStartActivity(AppLinks.score(context, s.id))),
                    )
                }
            }
            if (size.height >= LARGE.height && d.setlists.isNotEmpty()) {
                Spacer(GlanceModifier.height(10.dp))
                Text("SETLISTS", style = TextStyle(color = subtle, fontFamily = mono, fontSize = 10.sp))
                d.setlists.forEach { s ->
                    Text(
                        s.name, maxLines = 1,
                        style = TextStyle(color = accent, fontFamily = mono, fontSize = 13.sp),
                        modifier = GlanceModifier.fillMaxWidth().padding(vertical = 5.dp).clickable(actionStartActivity(AppLinks.setlist(context, s.id))),
                    )
                }
            }
        }
    }

    companion object {
        private val SMALL = DpSize(180.dp, 70.dp)
        private val MEDIUM = DpSize(180.dp, 150.dp)
        private val LARGE = DpSize(250.dp, 250.dp)

        /** Redraws every placed widget, e.g. after a score is opened or the library changes. */
        suspend fun refresh(context: Context) = runCatching { StaveWidget().updateAll(context) }
    }
}

class StaveWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StaveWidget()
}
