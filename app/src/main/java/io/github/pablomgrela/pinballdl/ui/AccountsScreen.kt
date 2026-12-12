package io.github.pablomgrela.pinballdl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.pablomgrela.pinballdl.net.Credentials
import io.github.pablomgrela.pinballdl.net.Sites
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun AccountsScreen(vm: MainViewModel) {
    val cat by vm.catalog.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Cuentas", style = MaterialTheme.typography.titleLarge)
        Text(
            "VPUniverse y VPForums solo dejan descargar con sesión iniciada. Tu usuario y contraseña se guardan " +
                "cifrados solo en este móvil y únicamente se envían a la propia web. Si tu cuenta tiene " +
                "verificación en dos pasos (2FA), el inicio de sesión automático no funcionará.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (site in Sites.SUPPORTED) AccountCard(site, vm)

        Text("Descargas en segundo plano", style = MaterialTheme.typography.titleLarge)
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var unrestricted by remember { mutableStateOf(Battery.unrestricted(ctx)) }
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
        androidx.compose.runtime.DisposableEffect(lifecycle) {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) unrestricted = Battery.unrestricted(ctx)
            }
            lifecycle.lifecycle.addObserver(obs)
            onDispose { lifecycle.lifecycle.removeObserver(obs) }
        }
        Text(
            if (unrestricted) "✓ Batería sin restricciones: las descargas siguen con la pantalla apagada."
            else "La app tiene restricciones de batería: Android puede parar las descargas al bloquear el móvil.",
            style = MaterialTheme.typography.bodySmall, color = if (unrestricted) Good else Warn,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!unrestricted) Button(onClick = { Battery.request(ctx) }) { Text("Quitar restricciones") }
            OutlinedButton(onClick = { Battery.openDontKillMyApp(ctx) }) { Text("Consejos para mi marca") }
        }
        Text(
            "En Samsung, Xiaomi, Huawei u OnePlus puede hacer falta además desactivar «apps en suspensión» " +
                "o el ahorro de batería de la marca para esta app.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("Catálogo", style = MaterialTheme.typography.titleLarge)
        Text(
            "VPSdb (Virtual Pinball Spreadsheet): ${cat.count} mesas" +
                if (cat.fetchedAt > 0) " · actualizado " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(cat.fetchedAt)) else "",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (cat.message.isNotEmpty()) Text(cat.message, style = MaterialTheme.typography.bodySmall, color = Warn)
        OutlinedButton(onClick = { vm.refreshCatalog(force = true) }, enabled = !cat.loading) {
            if (cat.loading) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Actualizar catálogo")
        }
        val idx by io.github.pablomgrela.pinballdl.catalog.RomIndex.state.collectAsState()
        Text(
            "ROMs de VPForums: " + when {
                idx.building -> "cargando…"
                idx.count > 0 -> "${idx.count} ROMs · actualizado " +
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(idx.builtAt))
                Credentials.has("VPForums") -> "sin cargar"
                else -> "necesita tu cuenta de VPForums"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (idx.message.isNotEmpty()) Text(idx.message, style = MaterialTheme.typography.bodySmall, color = Warn)
        OutlinedButton(onClick = { vm.refreshRomIndex(force = true) }, enabled = !idx.building && Credentials.has("VPForums")) {
            if (idx.building) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Actualizar ROMs de VPForums")
        }
        Text(
            "Las mesas se guardan en Download/Pinball/<Mesa>/ con la ROM en pinmame/roms/ y el backglass junto a la " +
                "mesa. Proyecto no oficial; respeta las condiciones de cada web y los derechos de las ROMs.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun AccountCard(site: String, vm: MainViewModel, onSaved: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf(Credentials.user(site)) }
    var pass by remember { mutableStateOf(Credentials.get(site)?.password ?: "") }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val saved = Credentials.has(site)

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(site, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    if (saved) "Guardada" else "Sin cuenta",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (saved) Good else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = user, onValueChange = { user = it }, singleLine = true,
                label = { Text(if (site == "VPForums") "Nombre de usuario (no el email)" else "Usuario o email") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pass, onValueChange = { pass = it }, singleLine = true,
                label = { Text("Contraseña") },
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Ocultar" else "Ver") } },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !busy, onClick = {
                    busy = true
                    result = null
                    scope.launch {
                        result = vm.saveAndTest(site, user, pass)
                        busy = false
                        onSaved()
                    }
                }) { Text("Guardar y probar") }
                Spacer(Modifier.width(10.dp))
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            result?.let { (ok, msg) ->
                Text((if (ok) "✓ " else "✗ ") + msg, style = MaterialTheme.typography.bodySmall, color = if (ok) Good else Bad)
            }
        }
    }
}
