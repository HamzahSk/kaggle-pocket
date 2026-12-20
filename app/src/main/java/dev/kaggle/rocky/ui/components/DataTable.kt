package dev.kaggle.rocky.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Compact data table used for Markdown tables and pandas HTML output. */
@Composable
fun DataTable(
    header: List<String>,
    rows: List<List<String>>,
    modifier: Modifier = Modifier,
    maxRows: Int = 60,
    cellWidth: Dp = 132.dp,
) {
    val columns = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    if (columns == 0) return
    val shape = RoundedCornerShape(10.dp)

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .horizontalScroll(rememberScrollState())
                .clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
        ) {
            Row(Modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
                for (column in 0 until columns) {
                    TableCell(header.getOrNull(column).orEmpty(), header = true, width = cellWidth)
                }
            }
            rows.take(maxRows).forEachIndexed { index, row ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier.background(
                        if (index % 2 == 0) MaterialTheme.colorScheme.surface
                        else MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
                    )
                ) {
                    for (column in 0 until columns) {
                        TableCell(row.getOrNull(column).orEmpty(), header = false, width = cellWidth)
                    }
                }
            }
        }
        if (rows.size > maxRows) {
            Text(
                text = "… ${rows.size - maxRows} baris lainnya",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun TableCell(text: String, header: Boolean, width: Dp) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 8,
        modifier = Modifier
            .width(width)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}
