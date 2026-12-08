// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// M3E (2026-12-09): grouped settings cards, per DESIGN.md §0 / §4.7.
// A group has a small title above it; its rows are separate cards with a 4dp gap,
// connected as one group: outer corners large, adjoining inner corners small.
// Shapes come only from MaterialTheme.shapes.* tokens, never hand-written dp radii.

/** One row inside a [SettingsGroup]: its shape depends on its position in the group. */
@Composable
fun GroupedRow(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shapes = MaterialTheme.shapes
    val shape = when {
        count <= 1 -> shapes.large
        index == 0 -> RoundedCornerShape(
            topStart = shapes.large.topStart,
            topEnd = shapes.large.topEnd,
            bottomStart = shapes.small.bottomStart,
            bottomEnd = shapes.small.bottomEnd,
        )
        index == count - 1 -> RoundedCornerShape(
            topStart = shapes.small.topStart,
            topEnd = shapes.small.topEnd,
            bottomStart = shapes.large.bottomStart,
            bottomEnd = shapes.large.bottomEnd,
        )
        else -> shapes.small
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = shape,
        modifier = modifier.fillMaxWidth(),
    ) {
        content()
    }
}

/**
 * A settings group: small title above, rows as connected cards with 4dp gaps.
 * Rows are given as a list so the position/count is always right, including
 * conditional rows (pass listOfNotNull for those).
 * A null [title] renders the group without a title (used for pages whose
 * rows come before any category header).
 */
@Composable
fun SettingsGroup(
    title: String?,
    modifier: Modifier = Modifier,
    rows: List<@Composable () -> Unit>,
) {
    Column(modifier) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            rows.forEachIndexed { index, row ->
                GroupedRow(index = index, count = rows.size) { row() }
            }
        }
    }
}
