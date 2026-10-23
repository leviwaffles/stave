package com.stave.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.stave.data.render.PageRenderer
import com.stave.domain.model.Page
import com.stave.ui.theme.StaveTheme

/** A single page rendered small (with its rotation and crop), for page strips and the editor. */
@Composable
fun PageThumb(page: Page, renderer: PageRenderer, modifier: Modifier = Modifier, widthPx: Int = 320) {
    // When the page changes (rotated, cropped, filtered) the old bitmap must be replaced,
    // not kept: produceState keeps its last value across key changes.
    val bitmap by produceState(renderer.cached(page, widthPx), page, widthPx) {
        value = renderer.cached(page, widthPx) ?: renderer.render(page, widthPx)
    }
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .shadow(1.dp, shape, clip = false, ambientColor = StaveTheme.colors.hairline, spotColor = StaveTheme.colors.hairline)
            .clip(shape)
            .background(StaveTheme.colors.paper),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.MusicNote, null, tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), modifier = Modifier.size(24.dp))
        }
    }
}
