package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A habit's day as one read-only mark: a check when one answer is the whole day, a ring with the count when the day
 * asks for several. It never takes a tap; the card around it does.
 */
@Composable
fun HabitProgress(count: Int, target: Int, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    if (target <= 1) {
        Icon(
            if (count >= target) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            modifier = modifier.size(26.dp),
            tint = if (count >= target) cs.primary else cs.onSurfaceVariant,
        )
    } else {
        Box(modifier.size(44.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                progress = { (count.toFloat() / target).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 4.dp,
                color = cs.primary,
                trackColor = cs.surfaceContainerHighest,
            )
            Text("$count", style = MaterialTheme.typography.labelMedium, color = cs.onSurface)
        }
    }
}
