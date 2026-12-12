package io.github.pablomgrela.pinballdl.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.runtime.LaunchedEffect
import io.github.pablomgrela.pinballdl.catalog.RomIndex
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.pablomgrela.pinballdl.dl.Installer
import io.github.pablomgrela.pinballdl.dl.Job
import io.github.pablomgrela.pinballdl.dl.JobState
import io.github.pablomgrela.pinballdl.dl.Jobs

private fun sizeStr(b: Long): String = when {
    b >= 1048576 -> "%.1f MB".format(b / 1048576.0)
    b >= 1024 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

@Composable
fun DownloadsScreen(vm: MainViewModel) {
    val jobs by Jobs.state.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Descargas", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Se guardan en Download/${Installer.ROOT}/<Mesa>/",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (jobs.any { !it.active }) TextButton(onClick = { Jobs.clearFinished() }) { Text("Limpiar lista") }
        }
        if (jobs.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Aún no hay descargas.\nBusca una mesa y pulsa Descargar.",
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(jobs.reversed(), key = { it.id }) { JobCard(it, vm) }
            }
        }
    }
}

@Composable
private fun JobCard(job: Job, vm: MainViewModel) {
    val ctx = LocalContext.current
    val zipping by vm.zipping.collectAsState()
    val romBusy by vm.romBusy.collectAsState()
    var showFiles by remember { mutableStateOf(false) }
    var addRom by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(job.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                val (label, color) = when (job.state) {
                    JobState.QUEUED -> "En cola" to MaterialTheme.colorScheme.onSurfaceVariant
                    JobState.RUNNING -> "Descargando" to Accent
                    JobState.DONE -> (if (job.warnings.isEmpty()) "Lista" else "Lista ⚠") to Good
                    JobState.FAILED -> "Error" to Bad
                    JobState.CANCELLED -> "Cancelada" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(label, style = MaterialTheme.typography.labelLarge, color = color)
                if (!job.active) IconButton(onClick = { Jobs.remove(job.id) }) { Icon(Icons.Default.Close, "Quitar de la lista") }
            }

            when (job.state) {
                JobState.QUEUED, JobState.RUNNING -> {
                    val p = job.progress
                    if (job.state == JobState.RUNNING) {
                        if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    }
                    Text(job.status, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { Jobs.cancel(job.id) }) { Text("Cancelar") }
                    }
                }

                JobState.DONE -> {
                    Text(job.status, style = MaterialTheme.typography.bodySmall)
                    job.warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = Warn) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.shareFiles(ctx, job.title, job.files.map { Uri.parse(it.uri) }) }) {
                            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Compartir")
                        }
                        OutlinedButton(onClick = { vm.shareZip(ctx, job) }, enabled = zipping == null) {
                            if (zipping == job.id) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text("Como ZIP")
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { showFiles = !showFiles }) {
                            Icon(if (showFiles) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, "Archivos")
                        }
                    }
                    val busy = romBusy[job.id]
                    if (busy != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(busy, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        TextButton(onClick = { addRom = true }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                            Text(if (job.warnings.any { "ROM" in it }) "Añadir la ROM que falta…" else "Añadir ROM…")
                        }
                    }
                    if (showFiles) {
                        for (f in job.files) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.relPath, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(sizeStr(f.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = {
                                    vm.shareFiles(ctx, f.relPath.substringAfterLast('/'), listOf(Uri.parse(f.uri)))
                                }) { Icon(Icons.Default.Share, "Compartir ${f.relPath}") }
                            }
                        }
                    }
                }

                JobState.FAILED, JobState.CANCELLED -> {
                    // (no table saved, nothing to add a ROM to)
                    job.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Bad) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (job.firstUrl.isNotEmpty()) TextButton(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(job.firstUrl)))
                        }) { Text("Abrir en la web") }
                        TextButton(onClick = {
                            if (!vm.retry(job)) Toast.makeText(ctx, "La mesa ya no está en el catálogo", Toast.LENGTH_SHORT).show()
                        }) { Text("Reintentar") }
                    }
                }
            }
        }
    }
    if (addRom) AddRomDialog(job, vm, onDismiss = { addRom = false })
}

@Composable
private fun AddRomDialog(job: Job, vm: MainViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val suggestions = remember(job.id) { vm.romSuggestions(job) }
    val missing = remember(job.id) {
        job.warnings.firstNotNullOfOrNull { Regex("""ROM ([A-Za-z0-9_\-]{2,32}):""").find(it)?.groupValues?.get(1) }
    }
    var name by remember { mutableStateOf(missing ?: suggestions.firstOrNull() ?: "") }
    val index by RomIndex.state.collectAsState()
    LaunchedEffect(Unit) { vm.refreshRomIndex() }
    val matches = remember(name, index.count) { if (name.length >= 2) vm.searchRoms(name) else emptyList() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.importRom(ctx, job, name, uri)
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Añadir ROM") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Escribe el nombre de la ROM (p. ej. mm_109c) o busca por mesa. Se guarda en pinmame/roms/ de ${job.title}.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it.trim() }, singleLine = true,
                    label = { Text("ROM o mesa") }, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    when {
                        index.building -> "Cargando la lista de ROMs de VPForums… (~1 min)"
                        index.count > 0 -> "Buscando en VPSdb y en ${index.count} ROMs de VPForums"
                        index.message.isNotEmpty() -> index.message
                        else -> "Buscando en VPSdb (añade tu cuenta de VPForums para buscar también allí)"
                    },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (suggestions.isNotEmpty()) {
                    Text("Según VPSdb, esta mesa usa:", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        suggestions.forEach { r -> FilterChip(selected = name == r, onClick = { name = r }, label = { Text(r) }) }
                    }
                }
                val exact = matches.any { it.first.equals(name, true) }
                if (name.length >= 2 && !index.building) {
                    Text(
                        if (exact) "✓ $name está disponible para descargar" else "✗ No encuentro una ROM llamada exactamente «$name»",
                        style = MaterialTheme.typography.bodySmall, color = if (exact) Good else Warn,
                    )
                }
                val others = matches.filter { !it.first.equals(name, true) }
                if (others.isNotEmpty()) {
                    Text("Parecidas:", style = MaterialTheme.typography.labelMedium)
                    others.take(15).forEach { (rom, game, source) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { name = rom }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(rom, style = MaterialTheme.typography.bodyMedium, color = Accent, modifier = Modifier.width(100.dp))
                            Text(game, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f))
                            Text(source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Text("¿No está? Descárgala tú y la coloco:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = name.isNotBlank(), onClick = {
                        val q = Uri.encode("\"${name.removeSuffix(".zip")}.zip\" pinball rom")
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
                    }) { Text("Buscar en la web") }
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Importar archivo…") }
                }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = {
                vm.addRom(ctx, job, name)
                onDismiss()
            }) { Text("Descargar ROM") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
