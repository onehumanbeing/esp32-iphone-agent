// A .intent row in Files (iOS UI/IntentFileLabel.swift): the first intent's icon, colour and name, "+N" and a second
// tile peeking out behind when the file holds more. Read off the main thread (a file with screenshots can be 25 MB);
// until then, and for a file that doesn't read, the plain file name on an orange tile.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.IntentArchive
import ai.manina.agent.files.AgentFiles
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val FileEntry.intentFile get() = !isDirectory && ext in setOf("intent", "esp32intent")

@Composable
fun IntentFileLabel(e: FileEntry, size: String) {
    val items by produceState<List<IntentArchive.Item>>(emptyList(), e.relative) {
        value = withContext(Dispatchers.IO) {
            runCatching { AgentFiles.sandbox().resolve(e.relative)?.readBytes()?.let(IntentArchive::decode) }.getOrNull().orEmpty()
        }
    }
    Box(Modifier.size(34.dp)) {
        items.getOrNull(1)?.let { Tile(it, 26.dp, Modifier.align(Alignment.Center).offset(7.dp, (-6).dp)) }
        Tile(items.firstOrNull(), 28.dp, Modifier.align(Alignment.Center).offset((-3).dp, 3.dp))
    }
    Column(Modifier.padding(start = Space.m), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(items.firstOrNull()?.name ?: e.name, style = Type.body, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, false))
            if (items.size > 1) Text("+${items.size - 1}", style = Type.body, color = p.muted)
        }
        Text(stringResource(R.string.files_intent_detail, size), style = Type.footnote, color = p.muted, maxLines = 1)
    }
}

@Composable
private fun Tile(item: IntentArchive.Item?, side: Dp, modifier: Modifier) =
    Box(modifier.size(side).clip(RoundedCornerShape(side / 4)).background(if (item == null) Color(0xFFFF9500) else intentTint(item.color)),
        contentAlignment = Alignment.Center) {
        Icon(item?.let { intentIcon(it.icon) } ?: Icons.Filled.Bolt, null, tint = Color.White, modifier = Modifier.size(side * 0.55f))
    }
