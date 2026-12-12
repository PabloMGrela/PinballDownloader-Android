package io.github.pablomgrela.pinballdl.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.pablomgrela.pinballdl.catalog.Catalog
import io.github.pablomgrela.pinballdl.catalog.CatalogRelease

@Composable
fun SearchScreen(vm: MainViewModel, onQueued: () -> Unit) {
    val ctx = LocalContext.current
    val f by vm.filters.collectAsState()
    val res by vm.results.collectAsState()
    val cat by vm.catalog.collectAsState()
    val (list, total) = res ?: (emptyList<CatalogRelease>() to 0)
    val waiting = res == null && cat.loading
    var pending by remember { mutableStateOf<CatalogRelease?>(null) }
    var askBattery by remember { mutableStateOf<CatalogRelease?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(f) { listState.scrollToItem(0) }

    fun startDownload(r: CatalogRelease) {
        if (Battery.shouldAsk(ctx)) {
            askBattery = r
            return
        }
        vm.enqueue(r)
        Toast.makeText(ctx, "Añadida a Descargas: ${r.gameName}", Toast.LENGTH_SHORT).show()
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = f.query,
            onValueChange = { vm.setFilters(f.copy(query = it)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            placeholder = { Text("Mesa, fabricante, autor, año…") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (f.query.isNotEmpty()) IconButton(onClick = { vm.setFilters(f.copy(query = "")) }) {
                    Icon(Icons.Default.Clear, "Borrar")
                }
            },
            singleLine = true,
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (s in Catalog.SITE_FILTERS) {
                FilterChip(selected = f.site == s, onClick = { vm.setFilters(f.copy(site = s)) }, label = { Text(s) })
            }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(f.onlyFetchable, { vm.setFilters(f.copy(onlyFetchable = !f.onlyFetchable)) }, { Text("Descargables aquí") })
            FilterChip(f.onlyVpw, { vm.setFilters(f.copy(onlyVpw = !f.onlyVpw)) }, { Text("Solo VPW") })
            FilterChip(f.noRom, { vm.setFilters(f.copy(noRom = !f.noRom)) }, { Text("Sin ROM") })
            FilterChip(f.noPup, { vm.setFilters(f.copy(noPup = !f.noPup)) }, { Text("Sin PuP-Pack") })
            val sortIdx = Catalog.SORTS.indexOfFirst { it.first == f.sort }.coerceAtLeast(0)
            FilterChip(
                selected = true,
                onClick = { vm.setFilters(f.copy(sort = Catalog.SORTS[(sortIdx + 1) % Catalog.SORTS.size].first)) },
                label = { Text("Orden: ${Catalog.SORTS[sortIdx].second}") },
            )
        }
        val info = when {
            waiting -> "Cargando catálogo VPSdb…"
            else -> "$total mesas" + (if (total > list.size) " · mostrando ${list.size}" else "") +
                (if (cat.loading) " · actualizando catálogo…" else "")
        }
        Text(
            info + if (cat.message.isNotEmpty()) "\n${cat.message}" else "",
            style = MaterialTheme.typography.labelMedium,
            color = if (cat.message.isNotEmpty()) Warn else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (waiting) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(list, key = { i, r -> "$i:${r.gameId}:${r.fileId}" }) { _, r ->
                    ReleaseCard(
                        r,
                        onDownload = {
                            if (vm.missingCredentials(r).isEmpty()) startDownload(r) else pending = r
                        },
                        onWeb = {
                            r.validLinks.firstOrNull()?.let {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.url)))
                            }
                        },
                    )
                }
            }
        }
    }

    askBattery?.let { r ->
        AlertDialog(
            onDismissRequest = { Battery.markAsked(ctx); askBattery = null; startDownload(r) },
            title = { Text("Descargar con la pantalla apagada") },
            text = {
                Text(
                    "Las mesas pesan cientos de MB. Para que Android no pare la descarga al bloquear el móvil, " +
                        "permite que Pinball Downloader use la batería sin restricciones. Solo se usa mientras descarga."
                )
            },
            confirmButton = {
                Button(onClick = { Battery.request(ctx); askBattery = null; startDownload(r) }) { Text("Permitir") }
            },
            dismissButton = {
                TextButton(onClick = { Battery.markAsked(ctx); askBattery = null; startDownload(r) }) { Text("Ahora no") }
            },
        )
    }

    pending?.let { r ->
        var refresh by remember { mutableIntStateOf(0) }
        val needed = remember(r) { vm.missingCredentials(r) }
        val missing = remember(refresh) { vm.missingCredentials(r) }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Cuenta necesaria") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Para descargar ${r.gameName} hace falta tu cuenta de ${needed.joinToString(" y ")}. Se guarda cifrada solo en este móvil.")
                    for (site in needed) AccountCard(site, vm) { refresh++ }
                }
            },
            confirmButton = {
                Button(enabled = missing.isEmpty(), onClick = {
                    pending = null
                    startDownload(r)
                }) { Text("Descargar") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
fun ReleaseCard(r: CatalogRelease, onDownload: () -> Unit, onWeb: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.padding(10.dp)) {
            AsyncImage(
                model = r.imgUrl.ifEmpty { null },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 104.dp, height = 78.dp).clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(r.gameName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(r.manufacturer, r.year).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    listOf(r.version.let { if (it.isNotEmpty()) "v$it" else "" }, r.authorsStr).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, maxLines = if (expanded) 4 else 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    (r.badges + r.sites.take(2)).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = Accent,
                )
            }
        }
        if (expanded) {
            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (r.comment.isNotEmpty()) Text(r.comment, style = MaterialTheme.typography.bodySmall)
                if (r.features.isNotEmpty()) Text("Incluye: " + r.features.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                if (r.romNames.isNotEmpty()) Text("ROMs en VPSdb: " + r.romNames.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                if (r.needsPup) Text("Usa PuP-Pack (vídeos aparte, no se descarga).", style = MaterialTheme.typography.bodySmall, color = Warn)
                if (!r.fetchable) Text("Solo en ${r.sites.joinToString()}: ábrela en la web.", style = MaterialTheme.typography.bodySmall, color = Warn)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onWeb) {
                Icon(Icons.AutoMirrored.Filled.ExitToApp, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Web")
            }
            Button(onClick = onDownload, enabled = r.fetchable) { Text("Descargar") }
        }
    }
}
