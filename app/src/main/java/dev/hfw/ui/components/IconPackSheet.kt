package dev.hfw.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.hfw.R
import dev.hfw.app.IconPackIndex
import dev.hfw.app.IconPackInfo
import dev.hfw.app.IconPackRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val thumbCache = LruCache<String, ImageBitmap>(384)

@Composable
private fun PackThumb(repo: IconPackRepo, pack: String, name: String, size: androidx.compose.ui.unit.Dp) {
    val key = "$pack/$name"
    val bmp by produceState<ImageBitmap?>(thumbCache.get(key), key) {
        if (value == null) {
            value = withContext(Dispatchers.IO) { repo.render(pack, name, 96)?.asImageBitmap() }
                ?.also { thumbCache.put(key, it) }
        }
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it, contentDescription = name, modifier = Modifier.size(size)) }
    }
}

/** App icon of an installed icon pack, shown next to its name. */
@Composable
private fun PackAppIcon(pkg: String, size: androidx.compose.ui.unit.Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            try {
                val d = ctx.packageManager.getApplicationIcon(pkg)
                val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, 96, 96); d.draw(Canvas(b))
                b.asImageBitmap()
            } catch (_: Throwable) { null }
        }
    }
    Box(Modifier.size(size)) { bmp?.let { Image(it, contentDescription = null, modifier = Modifier.size(size)) } }
}

/**
 * Two steps in one sheet: the installed icon packs, then the icons of the one picked.
 * [suggestFor] is the package whose own icon the pack may have a match for.
 */
@Composable
fun IconPackSheet(
    repo: IconPackRepo,
    packs: List<IconPackInfo>,
    suggestFor: String,
    onPick: (pack: String, drawable: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp)) {
            val pack = packs.firstOrNull { it.pkg == selected }
            if (pack == null) {
                Text(stringResource(R.string.icon_pack_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
                Spacer(Modifier.height(8.dp))
                if (packs.isEmpty()) {
                    Text(
                        stringResource(R.string.icon_pack_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        items(packs, key = { it.pkg }) { p ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { selected = p.pkg }.padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PackAppIcon(p.pkg, 44.dp)
                                Spacer(Modifier.width(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(p.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            } else {
                PackIcons(repo, pack, suggestFor, onBack = { selected = null }, onPick = { onPick(pack.pkg, it) })
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ColumnScope.PackIcons(repo: IconPackRepo, pack: IconPackInfo, suggestFor: String, onBack: () -> Unit, onPick: (String) -> Unit) {
    val index by produceState<IconPackIndex?>(null, pack.pkg) { value = withContext(Dispatchers.IO) { repo.index(pack.pkg) } }
    val suggestion by produceState<String?>(null, pack.pkg, suggestFor) { value = withContext(Dispatchers.IO) { repo.suggestion(pack.pkg, suggestFor) } }
    var query by rememberSaveable { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.icon_pack_back)) }
        Text(pack.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val idx = index
    if (idx == null) {
        Text(
            stringResource(R.string.icon_pack_unreadable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            textAlign = TextAlign.Center,
        )
        return
    }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        singleLine = true,
        label = { Text(stringResource(R.string.icon_pack_search)) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    )
    val shown = remember(idx, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) idx.drawables else idx.drawables.filter { q in it.lowercase() }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(68.dp),
        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val s = suggestion
        if (s != null && query.isBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.icon_pack_suggested), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp))
            }
            item { Cell(repo, pack.pkg, s, onPick) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.icon_pack_all, idx.drawables.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp))
            }
        }
        items(shown, key = { it }) { name -> Cell(repo, pack.pkg, name, onPick) }
    }
}

@Composable
private fun Cell(repo: IconPackRepo, pack: String, name: String, onPick: (String) -> Unit) {
    Box(
        Modifier.size(68.dp).clip(RoundedCornerShape(16.dp)).clickable { onPick(name) },
        contentAlignment = Alignment.Center,
    ) { PackThumb(repo, pack, name, 52.dp) }
}
