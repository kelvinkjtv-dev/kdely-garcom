package com.kdely.garcom

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Kdely Garçom nativo (Kotlin + Compose), visual do conceito aprovado:
// grafite escuro, acento vermelho, verde livre, âmbar chamando, azul conta.
// Estatísticas e filtros aparecem uma vez só (correção pedida no conceito).

private val Red = Color(0xFFE11D2E)
private val Green = Color(0xFF22C55E)
private val Amber = Color(0xFFF59E0B)
private val Blue = Color(0xFF3B82F6)

private data class Palette(
    val bg: Color, val card: Color, val cardAlt: Color, val border: Color,
    val text: Color, val muted: Color, val dark: Boolean,
)

private fun palette(dark: Boolean) = if (dark) Palette(
    bg = Color(0xFF0B0B0D), card = Color(0xFF17171C), cardAlt = Color(0xFF1F1F26),
    border = Color(0xFF2A2A33), text = Color.White, muted = Color(0xFF9CA3AF), dark = true,
) else Palette(
    bg = Color(0xFFF6F6F8), card = Color.White, cardAlt = Color(0xFFF0F0F3),
    border = Color(0xFFE2E2E8), text = Color(0xFF141419), muted = Color(0xFF6B7280), dark = false,
)

private fun money(v: Double): String =
    NumberFormat.getCurrencyInstance(Locale("pt", "BR")).format(v)

private fun elapsedLabel(iso: String): String {
    val mins = try {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val t = fmt.parse(iso.take(19))?.time ?: return ""
        maxOf(0, ((System.currentTimeMillis() - t) / 60000).toInt())
    } catch (e: Exception) {
        return ""
    }
    return when {
        mins < 1 -> "agora"
        mins < 60 -> "há ${mins}min"
        else -> "há ${mins / 60}h${if (mins % 60 > 0) " ${mins % 60}m" else ""}"
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { GarcomApp() }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    MESAS("Mesas", Icons.Filled.GridView),
    PEDIDOS("Pedidos", Icons.Filled.ReceiptLong),
    CARDAPIO("Cardápio", Icons.AutoMirrored.Filled.MenuBook),
    CONTA("Conta", Icons.Filled.Person),
}

private enum class TableFilter(val label: String) {
    TODAS("Todas"), LIVRES("Livres"), OCUPADAS("Ocupadas"), CHAMANDO("Chamando"), CONTA("Conta")
}

@Composable
private fun GarcomApp() {
    val ctx = LocalContext.current
    val api = remember { Api(ctx) }
    val prefs = remember { ctx.getSharedPreferences("kdely_garcom_prefs", Context.MODE_PRIVATE) }
    var themeMode by remember { mutableStateOf(prefs.getString("theme", "sistema") ?: "sistema") }
    var soundOn by remember { mutableStateOf(prefs.getBoolean("sound", true)) }
    val dark = when (themeMode) {
        "claro" -> false
        "escuro" -> true
        else -> isSystemInDarkTheme()
    }
    val pal = palette(dark)
    var profile by remember { mutableStateOf<Profile?>(null) }
    var booting by remember { mutableStateOf(api.session != null) }
    var pendingUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    val scope = rememberCoroutineScope()

    // Atualização automática igual ao gestor/entregador: ao abrir, consulta
    // application_releases (app_id kdely-garcom) e oferece baixar/instalar.
    LaunchedEffect(Unit) {
        try {
            pendingUpdate = AppUpdateRepository().checkForUpdate(ctx)
        } catch (e: Exception) { }
    }

    LaunchedEffect(Unit) {
        if (api.session != null) {
            try {
                profile = withContext(Dispatchers.IO) {
                    if (!api.refresh()) throw ApiException("Sessão expirada.")
                    api.profile()
                }
            } catch (e: Exception) {
                api.logout()
            }
            booting = false
        }
    }

    MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Red) else lightColorScheme(primary = Red)) {
        pendingUpdate?.let { update ->
            AlertDialog(
                onDismissRequest = { if (!update.mandatory) pendingUpdate = null },
                title = { Text("Atualização disponível") },
                text = {
                    Text(
                        "Versão ${update.versionName} do Kdely Garçom." +
                            (update.notes?.let { "\n\n$it" } ?: "")
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl)))
                            if (!update.mandatory) pendingUpdate = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White),
                    ) { Text("Atualizar agora") }
                },
                dismissButton = {
                    if (!update.mandatory) {
                        TextButton(onClick = { pendingUpdate = null }) { Text("Depois") }
                    }
                },
            )
        }
        Surface(modifier = Modifier.fillMaxSize(), color = pal.bg) {
            when {
                booting -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Red)
                }
                profile == null -> LoginScreen(pal) { user, pass, onError, onDone ->
                    scope.launch {
                        try {
                            profile = withContext(Dispatchers.IO) { api.login(user, pass) }
                        } catch (e: Exception) {
                            onError(e.message ?: "Não foi possível entrar.")
                        } finally {
                            onDone()
                        }
                    }
                }
                else -> HomeScreen(
                    pal = pal, api = api, profile = profile!!, soundOn = soundOn,
                    themeMode = themeMode,
                    onTheme = { themeMode = it; prefs.edit().putString("theme", it).apply() },
                    onSound = { soundOn = it; prefs.edit().putBoolean("sound", it).apply() },
                    onLogout = { scope.launch(Dispatchers.IO) { api.logout() }; profile = null },
                )
            }
        }
    }
}

@Composable
private fun LoginScreen(pal: Palette, onLogin: (String, String, (String) -> Unit, () -> Unit) -> Unit) {
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp).imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(72.dp))
        Box(
            Modifier.size(92.dp).clip(RoundedCornerShape(26.dp))
                .background(Brush.linearGradient(listOf(Red, Color(0xFF9F1239)))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.RoomService, null, tint = Color.White, modifier = Modifier.size(48.dp))
        }
        Spacer(Modifier.height(20.dp))
        Text("Kdely Garçom", color = pal.text, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("Suas mesas, organizadas no salão", color = pal.muted, fontSize = 15.sp)
        Spacer(Modifier.height(32.dp))
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = pal.card),
            modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(24.dp)),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("Entrar", color = pal.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = user, onValueChange = { user = it }, singleLine = true,
                    label = { Text("Usuário") },
                    leadingIcon = { Icon(Icons.Filled.Person, null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pass, onValueChange = { pass = it }, singleLine = true,
                    label = { Text("Senha") },
                    leadingIcon = { Icon(Icons.Filled.Lock, null) },
                    trailingIcon = {
                        IconButton(onClick = { showPass = !showPass }) {
                            Icon(if (showPass) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, null)
                        }
                    },
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                )
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(error!!, color = Red, fontSize = 14.sp)
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = {
                        busy = true; error = null
                        onLogin(user, pass, { error = it }, { busy = false })
                    },
                    enabled = !busy && user.isNotBlank() && pass.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                ) {
                    if (busy) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp))
                    else Text("Entrar", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Use o usuário de garçom cadastrado no restaurante.",
                    color = pal.muted, fontSize = 13.sp,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("Kdely • Delivery sem comissão", color = pal.muted, fontSize = 13.sp)
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun HomeScreen(
    pal: Palette,
    api: Api,
    profile: Profile,
    soundOn: Boolean,
    themeMode: String,
    onTheme: (String) -> Unit,
    onSound: (Boolean) -> Unit,
    onLogout: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(Tab.MESAS) }
    var tables by remember { mutableStateOf<List<TableInfo>>(emptyList()) }
    var orders by remember { mutableStateOf<List<OpenOrder>>(emptyList()) }
    var calls by remember { mutableStateOf<List<TableCall>>(emptyList()) }
    var callsSupported by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<MenuData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedTable by remember { mutableStateOf<TableInfo?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var tableFilter by remember { mutableStateOf(TableFilter.TODAS) }
    var knownCallIds by remember { mutableStateOf<Set<String>?>(null) }
    var knownOrderIds by remember { mutableStateOf<Set<String>?>(null) }

    fun alert(title: String, text: String) {
        if (!soundOn) return
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel("garcom_alertas", "Alertas do salão", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val notif = NotificationCompat.Builder(ctx, "garcom_alertas")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true).build()
            nm.notify((System.currentTimeMillis() % 100000).toInt(), notif)
            RingtoneManager.getRingtone(
                ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            )?.play()
            val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= 26) {
                vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 250, 120, 250), -1))
            } else {
                @Suppress("DEPRECATION") vib.vibrate(400)
            }
        } catch (e: Exception) { }
    }

    suspend fun refresh(showError: Boolean = false) {
        try {
            // Mesas primeiro e isoladas: se pedidos/chamadas falharem, as
            // mesas do painel continuam aparecendo (antes um erro nos
            // pedidos zerava a tela inteira).
            val t = withContext(Dispatchers.IO) { api.tables(profile.restaurantId) }
            tables = t
            val o = try {
                withContext(Dispatchers.IO) { api.openOrders(profile.restaurantId) }
            } catch (e: Exception) {
                orders
            }
            val c = withContext(Dispatchers.IO) { api.tableCalls(profile.restaurantId) }
            // Alerta sonoro: chamada nova do QR ou pedido novo de outra origem.
            val callIds = (c ?: emptyList()).map { it.id }.toSet()
            if (knownCallIds != null) {
                (c ?: emptyList()).filter { it.id !in knownCallIds!! }.forEach { call ->
                    val mesa = t.firstOrNull { it.id == call.tableId }?.number
                    alert(
                        if (call.type == "conta") "Mesa $mesa pediu a conta" else "Mesa $mesa chamando",
                        "Toque para atender no Kdely Garçom",
                    )
                }
            }
            knownCallIds = callIds
            val orderIds = o.map { it.id }.toSet()
            if (knownOrderIds != null) {
                o.filter { it.id !in knownOrderIds!! && it.openedBy != profile.id }.forEach { ord ->
                    val mesa = t.firstOrNull { it.id == ord.tableId }?.number
                    alert("Pedido novo${if (mesa != null) " na Mesa $mesa" else ""}", "${ord.items} itens • ${money(ord.total)}")
                }
            }
            knownOrderIds = orderIds
            orders = o
            callsSupported = c != null
            calls = c ?: emptyList()
            error = null
        } catch (e: Exception) {
            if (showError) error = e.message
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        menu = withContext(Dispatchers.IO) { api.cachedMenu(profile.restaurantId) }
        refresh(showError = true)
        launch(Dispatchers.IO) {
            try { menu = api.fetchMenu(profile.restaurantId) } catch (e: Exception) { }
        }
        while (true) {
            delay(5000)
            refresh()
        }
    }

    // Fotos dos produtos em segundo plano: quando o garçom abrir a mesa,
    // a lista já vem com foto (cache em disco), sem esperar download.
    LaunchedEffect(menu) {
        val urls = menu?.products?.mapNotNull { it.imageUrl } ?: return@LaunchedEffect
        if (urls.isNotEmpty()) {
            withContext(Dispatchers.IO) { ProductImageCache.prefetch(ctx, urls) }
        }
    }

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(4000)
            notice = null
        }
    }

    val orderByTable = orders.filter { it.tableId != null }.associateBy { it.tableId!! }
    val callByTable = calls.groupBy { it.tableId }

    if (selectedTable != null) {
        BackHandler { selectedTable = null }
        TableDetailScreen(
            pal = pal, api = api, profile = profile, table = selectedTable!!,
            tables = tables, order = orderByTable[selectedTable!!.id],
            calls = callByTable[selectedTable!!.id] ?: emptyList(),
            menu = menu,
            onMenuLoaded = { menu = it },
            onBack = { selectedTable = null; scope.launch { refresh() } },
            onChanged = { scope.launch { refresh() } },
            onSentToKitchen = {
                // Enviou para a cozinha: volta direto para as Mesas.
                notice = "Enviado para a Mesa ${selectedTable!!.number} ✓"
                selectedTable = null
                tab = Tab.MESAS
                scope.launch { refresh() }
            },
            onCallsAcked = { ids ->
                calls = calls.filter { it.id !in ids }
                scope.launch { refresh() }
            },
        )
        return
    }

    Scaffold(
        containerColor = pal.bg,
        bottomBar = {
            NavigationBar(containerColor = pal.card) {
                Tab.values().forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = {
                            BadgedBox(badge = {
                                if (t == Tab.PEDIDOS && orders.isNotEmpty()) {
                                    Badge(containerColor = Red) { Text("${orders.size}") }
                                }
                            }) { Icon(t.icon, t.label) }
                        },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Red, selectedTextColor = Red,
                            unselectedIconColor = pal.muted, unselectedTextColor = pal.muted,
                            indicatorColor = Red.copy(alpha = 0.15f),
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Header(pal, profile, calls.size) {
                tab = Tab.MESAS
                tableFilter = when {
                    calls.any { it.type != "conta" } -> TableFilter.CHAMANDO
                    calls.isNotEmpty() -> TableFilter.CONTA
                    else -> TableFilter.TODAS
                }
            }
            if (notice != null) {
                Text(
                    notice!!, color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (error != null) {
                Text(
                    error!!, color = Red, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            when (tab) {
                Tab.MESAS -> TablesTab(
                    pal, profile, tables, orderByTable, callByTable, callsSupported, loading,
                    filter = tableFilter, onFilter = { tableFilter = it },
                ) { selectedTable = it }
                Tab.PEDIDOS -> OrdersTab(pal, tables, orders) { ord ->
                    tables.firstOrNull { it.id == ord.tableId }?.let { selectedTable = it }
                }
                Tab.CARDAPIO -> MenuTab(pal, menu) {
                    scope.launch(Dispatchers.IO) {
                        try { menu = api.fetchMenu(profile.restaurantId) } catch (e: Exception) { }
                    }
                }
                Tab.CONTA -> AccountTab(pal, profile, themeMode, onTheme, soundOn, onSound, onLogout)
            }
        }
    }
}

@Composable
private fun Header(pal: Palette, profile: Profile, callCount: Int, onBell: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp))
                .background(Brush.linearGradient(listOf(Red, Color(0xFF9F1239)))),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.RoomService, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "Kdely Garçom", color = pal.text, fontWeight = FontWeight.Bold,
                fontSize = 15.sp, maxLines = 1,
            )
            Text(
                profile.restaurantName.ifBlank { "Restaurante" },
                color = pal.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).border(1.dp, Green.copy(alpha = 0.5f), RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Green))
            Spacer(Modifier.width(5.dp))
            Text("Online", color = Green, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(6.dp))
        IconButton(onClick = onBell, modifier = Modifier.size(40.dp)) {
            BadgedBox(badge = {
                if (callCount > 0) Badge(containerColor = Amber) { Text("$callCount", color = Color.Black) }
            }) {
                Icon(Icons.Filled.Notifications, "Chamadas", tint = pal.text)
            }
        }
    }
}

@Composable
private fun TablesTab(
    pal: Palette,
    profile: Profile,
    tables: List<TableInfo>,
    orderByTable: Map<String, OpenOrder>,
    callByTable: Map<String, List<TableCall>>,
    callsSupported: Boolean,
    loading: Boolean,
    filter: TableFilter,
    onFilter: (TableFilter) -> Unit,
    onTable: (TableInfo) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val livres = tables.count { it.status != "ocupada" && orderByTable[it.id] == null }
    val ocupadas = tables.size - livres
    val chamando = callByTable.values.flatten().count { it.type != "conta" }
    val conta = callByTable.values.flatten().count { it.type == "conta" }

    fun statusOf(t: TableInfo): TableFilter {
        val cs = callByTable[t.id] ?: emptyList()
        return when {
            cs.any { it.type == "conta" } -> TableFilter.CONTA
            cs.isNotEmpty() -> TableFilter.CHAMANDO
            t.status == "ocupada" || orderByTable[t.id] != null -> TableFilter.OCUPADAS
            else -> TableFilter.LIVRES
        }
    }

    val filtered = tables.filter { t ->
        (filter == TableFilter.TODAS || statusOf(t) == filter) &&
            (query.isBlank() || t.number.toString().contains(query.trim()))
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Olá, ${profile.fullName.substringBefore(" ")} 👋",
                    color = pal.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    SimpleDateFormat("EEE, d MMM", Locale("pt", "BR")).format(Date())
                        .replaceFirstChar { it.uppercase() },
                    color = pal.muted, fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(8.dp))
            // Estatísticas uma vez só (sem repetir livres/ocupadas nos filtros).
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard(pal, Modifier.weight(1f), Green, "$livres", "Livres") { onFilter(TableFilter.LIVRES) }
                StatCard(pal, Modifier.weight(1f), Red, "$ocupadas", "Ocupadas") { onFilter(TableFilter.OCUPADAS) }
                if (callsSupported) {
                    StatCard(pal, Modifier.weight(1f), Amber, "$chamando", "Chamando") { onFilter(TableFilter.CHAMANDO) }
                    StatCard(pal, Modifier.weight(1f), Blue, "$conta", "Conta") { onFilter(TableFilter.CONTA) }
                } else {
                    StatCard(
                        pal, Modifier.weight(1f), Amber,
                        money(orderByTable.values.sumOf { it.total }), "Em aberto",
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val filters = if (callsSupported) TableFilter.values().toList()
                else listOf(TableFilter.TODAS, TableFilter.LIVRES, TableFilter.OCUPADAS)
                items(filters) { f ->
                    val selected = filter == f
                    val dot = when (f) {
                        TableFilter.LIVRES -> Green
                        TableFilter.OCUPADAS -> Red
                        TableFilter.CHAMANDO -> Amber
                        TableFilter.CONTA -> Blue
                        TableFilter.TODAS -> Color.White
                    }
                    Row(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(if (selected) Red else pal.card)
                            .border(1.dp, if (selected) Red else pal.border, RoundedCornerShape(50))
                            .clickable { onFilter(f) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (f != TableFilter.TODAS) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            f.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.White else pal.text,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Buscar mesa…") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(8.dp))
        }
        if (loading && tables.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Red)
            }
        } else if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (tables.isEmpty()) "Nenhuma mesa cadastrada. Vá ao Painel → Mesas."
                    else "Nenhuma mesa encontrada.",
                    color = pal.muted, fontSize = 15.sp,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(filtered, key = { it.id }) { t ->
                    TableCard(pal, t, statusOf(t), orderByTable[t.id], callByTable[t.id]?.firstOrNull()) {
                        onTable(t)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(
    pal: Palette, modifier: Modifier, color: Color, value: String, label: String,
    onClick: (() -> Unit)? = null,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = pal.card),
        modifier = modifier.border(1.dp, pal.border, RoundedCornerShape(16.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(6.dp))
                Text(value, color = pal.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Text(label, color = pal.muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun TableCard(
    pal: Palette,
    table: TableInfo,
    status: TableFilter,
    order: OpenOrder?,
    call: TableCall?,
    onClick: () -> Unit,
) {
    val color = when (status) {
        TableFilter.LIVRES -> Green
        TableFilter.OCUPADAS -> Red
        TableFilter.CHAMANDO -> Amber
        TableFilter.CONTA -> Blue
        TableFilter.TODAS -> pal.muted
    }
    val label = when (status) {
        TableFilter.LIVRES -> "Livre"
        TableFilter.OCUPADAS -> "Ocupada"
        TableFilter.CHAMANDO -> "Chamando"
        TableFilter.CONTA -> "Conta"
        TableFilter.TODAS -> ""
    }
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = pal.card),
        modifier = Modifier.fillMaxWidth().height(168.dp)
            .border(1.5.dp, color.copy(alpha = 0.65f), RoundedCornerShape(18.dp))
            .clickable { onClick() },
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Text("Mesa ${table.number}", color = pal.text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Icon(Icons.Filled.TableRestaurant, null, tint = pal.muted, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (status == TableFilter.CHAMANDO) {
                    Icon(Icons.Filled.Notifications, null, tint = color, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                } else {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(5.dp))
                }
                Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            when {
                call != null -> Text(
                    elapsedLabel(call.createdAt), color = pal.muted, fontSize = 12.sp,
                )
                order != null -> {
                    Text(
                        money(order.total), color = pal.text,
                        fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    )
                    Text(
                        "${elapsedLabel(order.createdAt)} • ${order.items} itens",
                        color = pal.muted, fontSize = 12.sp,
                    )
                }
                else -> Text("Disponível", color = pal.muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun OrdersTab(pal: Palette, tables: List<TableInfo>, orders: List<OpenOrder>, onOrder: (OpenOrder) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("Pedidos em aberto", color = pal.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Contas abertas nas mesas agora.", color = pal.muted, fontSize = 14.sp)
        Spacer(Modifier.height(14.dp))
        if (orders.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nenhum pedido em aberto.", color = pal.muted)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(orders.sortedBy { it.createdAt }, key = { it.id }) { ord ->
                    val mesa = tables.firstOrNull { it.id == ord.tableId }?.number
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = pal.card),
                        modifier = Modifier.fillMaxWidth()
                            .border(1.dp, pal.border, RoundedCornerShape(18.dp))
                            .clickable { onOrder(ord) },
                    ) {
                        Row(
                            Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(46.dp).clip(RoundedCornerShape(14.dp))
                                    .background(Red.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Filled.ReceiptLong, null, tint = Red) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (mesa != null) "Mesa $mesa" else "Pedido",
                                    color = pal.text, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                                )
                                Text(
                                    "${elapsedLabel(ord.createdAt)} • ${ord.items} itens" +
                                        (ord.waiter?.let { " • $it" } ?: ""),
                                    color = pal.muted, fontSize = 13.sp,
                                )
                            }
                            Text(money(ord.total), color = pal.text, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuTab(pal: Palette, menu: MenuData?, onRefresh: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var catId by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Cardápio", color = pal.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Produtos ativos do restaurante.", color = pal.muted, fontSize = 14.sp)
            }
            IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Atualizar", tint = pal.text) }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Buscar produto…") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(10.dp))
        if (menu == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Red)
            }
            return@Column
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = catId == null, onClick = { catId = null },
                    label = { Text("Todas") },
                )
            }
            items(menu.categories) { c ->
                FilterChip(
                    selected = catId == c.id, onClick = { catId = c.id },
                    label = { Text(c.name) },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val products = menu.products.filter { p ->
            (catId == null || p.categoryId == catId) &&
                (query.isBlank() || p.name.contains(query.trim(), ignoreCase = true))
        }
        if (products.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nenhum produto disponível.", color = pal.muted)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(products, key = { it.id }) { p -> ProductRow(pal, p, null, null, null) }
            }
        }
    }
}

@Composable
private fun ProductThumb(product: Product) {
    val ctx = LocalContext.current
    val url = product.imageUrl
    // Letra enquanto carrega / se não tiver foto / se a foto falhar.
    var bitmap by remember(url) {
        mutableStateOf(url?.let { ProductImageCache.cached(ctx, it) })
    }
    LaunchedEffect(url) {
        if (url != null && bitmap == null) {
            bitmap = withContext(Dispatchers.IO) { ProductImageCache.load(ctx, url) }
        }
    }
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(Red.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = product.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                product.name.take(1).uppercase(), color = Red,
                fontWeight = FontWeight.Bold, fontSize = 19.sp,
            )
        }
    }
}

@Composable
private fun ProductRow(
    pal: Palette,
    product: Product,
    qtyInCart: Int?,
    onAdd: (() -> Unit)?,
    onRemoveOne: (() -> Unit)?,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = pal.card),
        modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(16.dp)),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProductThumb(product)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(product.name, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 2)
                if (product.description.isNotBlank()) {
                    Text(product.description, color = pal.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row {
                    Text(money(product.minPrice), color = Green, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (product.trackStock) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (product.stock > 0) "estoque ${product.stock}" else "sem estoque",
                            color = if (product.stock > 0) pal.muted else Red, fontSize = 12.sp,
                        )
                    }
                }
            }
            if (onAdd != null) {
                if ((qtyInCart ?: 0) > 0 && onRemoveOne != null) {
                    IconButton(onClick = onRemoveOne) {
                        Icon(Icons.Filled.RemoveCircleOutline, "Tirar um", tint = pal.muted)
                    }
                    Text("$qtyInCart", color = pal.text, fontWeight = FontWeight.Bold)
                }
                IconButton(onClick = onAdd, enabled = !product.trackStock || product.stock > (qtyInCart ?: 0)) {
                    Icon(Icons.Filled.AddCircle, "Adicionar", tint = Red, modifier = Modifier.size(30.dp))
                }
            }
        }
    }
}

@Composable
private fun AccountTab(
    pal: Palette,
    profile: Profile,
    themeMode: String,
    onTheme: (String) -> Unit,
    soundOn: Boolean,
    onSound: (Boolean) -> Unit,
    onLogout: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        Text("Conta", color = pal.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = pal.card),
            modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(20.dp)),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(Red.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        profile.fullName.take(1).uppercase(), color = Red,
                        fontWeight = FontWeight.Bold, fontSize = 24.sp,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(profile.fullName, color = pal.text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(
                        "Garçom • ${profile.restaurantName}",
                        color = pal.muted, fontSize = 14.sp,
                    )
                    Text(profile.email.substringBefore("@"), color = pal.muted, fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Tema", color = pal.text, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("sistema" to "Sistema", "claro" to "Claro", "escuro" to "Escuro").forEach { (v, label) ->
                FilterChip(selected = themeMode == v, onClick = { onTheme(v) }, label = { Text(label) })
            }
        }
        Spacer(Modifier.height(16.dp))
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = pal.card),
            modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(20.dp)),
        ) {
            Row(
                Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Notifications, null, tint = pal.text)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Alerta sonoro", color = pal.text, fontWeight = FontWeight.SemiBold)
                    Text("Chamada da mesa e pedido novo", color = pal.muted, fontSize = 13.sp)
                }
                Switch(checked = soundOn, onCheckedChange = onSound)
            }
        }
        Spacer(Modifier.height(16.dp))
        UpdateCard(pal)
        Spacer(Modifier.height(20.dp))
        OutlinedButton(
            onClick = onLogout,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Red),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Icon(Icons.Filled.Logout, null)
            Spacer(Modifier.width(8.dp))
            Text("Sair da conta", fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(16.dp))
        Text("Kdely Garçom • versão ${BuildConfig.VERSION_NAME}", color = pal.muted, fontSize = 12.sp)
        Spacer(Modifier.height(24.dp))
    }
}


@Composable
private fun UpdateCard(pal: Palette) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = pal.card),
        modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(20.dp)),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.SystemUpdate, null, tint = pal.text)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Atualizações", color = pal.text, fontWeight = FontWeight.SemiBold)
                Text(
                    status ?: "Versão ${BuildConfig.VERSION_NAME} instalada",
                    color = pal.muted, fontSize = 13.sp,
                )
            }
            TextButton(
                enabled = !checking,
                onClick = {
                    checking = true
                    scope.launch {
                        try {
                            val update = AppUpdateRepository().checkForUpdate(ctx)
                            if (update == null) {
                                status = "Você já está na versão mais recente."
                            } else {
                                status = "Baixando a versão ${update.versionName}…"
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl))
                                )
                            }
                        } catch (e: Exception) {
                            status = e.message ?: "Não foi possível verificar atualizações."
                        } finally {
                            checking = false
                        }
                    }
                },
            ) { Text(if (checking) "Verificando…" else "Verificar") }
        }
    }
}

// ---- Mesa: Adicionar / Conta / Dividir / Transferir (igual à web) ----

@Composable
private fun TableDetailScreen(
    pal: Palette,
    api: Api,
    profile: Profile,
    table: TableInfo,
    tables: List<TableInfo>,
    order: OpenOrder?,
    calls: List<TableCall>,
    menu: MenuData?,
    onMenuLoaded: (MenuData) -> Unit,
    onBack: () -> Unit,
    onChanged: () -> Unit,
    onSentToKitchen: () -> Unit,
    onCallsAcked: (Set<String>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var cart by remember { mutableStateOf<List<CartLine>>(emptyList()) }
    var bill by remember { mutableStateOf<List<BillItem>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var configuring by remember { mutableStateOf<Product?>(null) }
    var splitN by remember { mutableStateOf("2") }
    var transferTo by remember { mutableStateOf<TableInfo?>(null) }
    var menuQuery by remember { mutableStateOf("") }
    var catId by remember { mutableStateOf<String?>(null) }

    suspend fun loadBill() {
        bill = if (order == null) emptyList()
        else try {
            withContext(Dispatchers.IO) { api.billItems(order.id) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    LaunchedEffect(table.id) {
        loadBill()
        if (menu == null) {
            try {
                onMenuLoaded(withContext(Dispatchers.IO) { api.fetchMenu(profile.restaurantId) })
            } catch (e: Exception) {
                message = e.message; isError = true
            }
        }
    }

    fun addLine(line: CartLine) {
        cart = cart + line
    }

    fun onProductTap(p: Product) {
        val groups = menu?.groupsFor(p.id) ?: emptyList()
        if (p.allowsHalf || groups.isNotEmpty() || p.sizes.isNotEmpty()) {
            configuring = p
        } else {
            addLine(CartLine(p.id, p.name, 1, unitPrice = p.price))
        }
    }

    Scaffold(
        containerColor = pal.bg,
        topBar = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar", tint = pal.text)
                }
                Text(
                    "Mesa ${table.number}", color = pal.text,
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        calls.any { it.type == "conta" } -> "• Pediu a conta"
                        calls.isNotEmpty() -> "• Chamando o garçom"
                        order != null -> "• Ocupada • ${elapsedLabel(order.createdAt)}"
                        else -> "• Livre"
                    },
                    color = when {
                        calls.any { it.type == "conta" } -> Blue
                        calls.isNotEmpty() -> Amber
                        else -> pal.muted
                    },
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (order != null) {
                    Text(money(order.total), color = pal.text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Spacer(Modifier.width(12.dp))
                }
            }
        },
        bottomBar = {
            if (tab == 0) {
                Card(
                    shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                    colors = CardDefaults.cardColors(containerColor = pal.card),
                    modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)),
                ) {
                    Column(Modifier.padding(16.dp).navigationBarsPadding()) {
                        if (cart.isNotEmpty()) {
                            LazyColumn(Modifier.heightIn(max = 190.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(cart.indices.toList()) { i ->
                                    val line = cart[i]
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                            .background(pal.cardAlt).padding(10.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                if (line.halfProductName != null) "½ ${line.productName} / ½ ${line.halfProductName}"
                                                else line.productName,
                                                color = pal.text, fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f), maxLines = 2,
                                            )
                                            Text(money(line.lineTotal), color = pal.text, fontWeight = FontWeight.Bold)
                                        }
                                        if (line.sizeLabel != null) {
                                            Text("Tamanho ${line.sizeLabel}", color = Red, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                        line.addons.forEach { a ->
                                            Text("+ ${a.groupName}: ${a.name} • ${money(a.price)}", color = pal.muted, fontSize = 12.sp)
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = {
                                                cart = cart.flatMapIndexed { idx, l ->
                                                    if (idx != i) listOf(l)
                                                    else if (l.quantity > 1) listOf(l.copy(quantity = l.quantity - 1))
                                                    else emptyList()
                                                }
                                            }) { Icon(Icons.Filled.RemoveCircleOutline, "Menos", tint = pal.muted) }
                                            Text("${line.quantity}", color = pal.text, fontWeight = FontWeight.Bold)
                                            IconButton(onClick = {
                                                cart = cart.mapIndexed { idx, l ->
                                                    if (idx == i) l.copy(quantity = l.quantity + 1) else l
                                                }
                                            }) { Icon(Icons.Filled.AddCircleOutline, "Mais", tint = Red) }
                                            OutlinedTextField(
                                                value = line.note,
                                                onValueChange = { v ->
                                                    cart = cart.mapIndexed { idx, l ->
                                                        if (idx == i) l.copy(note = v) else l
                                                    }
                                                },
                                                placeholder = { Text("obs.", fontSize = 13.sp) },
                                                singleLine = true,
                                                modifier = Modifier.weight(1f).height(48.dp),
                                                shape = RoundedCornerShape(12.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("A enviar", color = pal.muted, fontSize = 13.sp)
                                Text(
                                    money(cart.sumOf { it.lineTotal }), color = pal.text,
                                    fontWeight = FontWeight.Bold, fontSize = 19.sp,
                                )
                            }
                            Button(
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { api.sendToKitchen(profile, table, cart) }
                                            cart = emptyList()
                                            // Sucesso: volta para a tela de Mesas
                                            // (o aviso aparece lá). Erro fica aqui.
                                            onSentToKitchen()
                                        } catch (e: Exception) {
                                            message = e.message; isError = true
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                                enabled = cart.isNotEmpty() && !busy,
                                colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.height(54.dp),
                            ) {
                                if (busy) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(20.dp))
                                else {
                                    Icon(Icons.Filled.Send, null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Enviar para cozinha", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (calls.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = (if (calls.any { it.type == "conta" }) Blue else Amber).copy(alpha = 0.15f)
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Notifications, null, tint = Amber)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (calls.any { it.type == "conta" }) "Cliente pediu a conta pelo QR da mesa."
                            else "Cliente chamou o garçom pelo QR da mesa.",
                            color = pal.text, modifier = Modifier.weight(1f), fontSize = 14.sp,
                        )
                        TextButton(onClick = {
                            val ids = calls.map { it.id }.toSet()
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { calls.forEach { api.ackTableCall(it.id) } }
                                    // Some da tela na hora, sem esperar o refresh.
                                    onCallsAcked(ids)
                                } catch (e: Exception) {
                                    message = e.message; isError = true
                                }
                            }
                        }) { Text("Atendido", fontWeight = FontWeight.Bold) }
                    }
                }
            }
            TabRow(
                selectedTabIndex = tab, containerColor = pal.bg, contentColor = Red,
            ) {
                listOf("Adicionar", "Conta${if (bill.isNotEmpty()) " (${bill.size})" else ""}", "Dividir", "Transferir")
                    .forEachIndexed { i, label ->
                        Tab(
                            selected = tab == i,
                            onClick = { tab = i },
                            enabled = i < 2 || order != null,
                            text = { Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) },
                            selectedContentColor = Red,
                            unselectedContentColor = pal.muted,
                        )
                    }
            }
            if (message != null) {
                Text(
                    message!!, color = if (isError) Red else Green, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            when (tab) {
                0 -> {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        OutlinedTextField(
                            value = menuQuery, onValueChange = { menuQuery = it }, singleLine = true,
                            placeholder = { Text("Buscar produto…") },
                            leadingIcon = { Icon(Icons.Filled.Search, null) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            shape = RoundedCornerShape(16.dp),
                        )
                        if (menu == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = Red)
                            }
                        } else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    FilterChip(selected = catId == null, onClick = { catId = null }, label = { Text("Todas") })
                                }
                                items(menu.categories) { c ->
                                    FilterChip(selected = catId == c.id, onClick = { catId = c.id }, label = { Text(c.name) })
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            val products = menu.products.filter { p ->
                                (catId == null || p.categoryId == catId) &&
                                    (menuQuery.isBlank() || p.name.contains(menuQuery.trim(), ignoreCase = true))
                            }
                            if (products.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("Nenhum produto disponível.", color = pal.muted)
                                }
                            } else {
                                LazyColumn(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(bottom = 16.dp),
                                ) {
                                    items(products, key = { it.id }) { p ->
                                        ProductRow(
                                            pal, p,
                                            qtyInCart = cart.filter { it.productId == p.id }.sumOf { it.quantity },
                                            onAdd = { onProductTap(p) },
                                            onRemoveOne = {
                                                val idx = cart.indexOfLast { it.productId == p.id }
                                                if (idx >= 0) {
                                                    cart = cart.flatMapIndexed { i, l ->
                                                        if (i != idx) listOf(l)
                                                        else if (l.quantity > 1) listOf(l.copy(quantity = l.quantity - 1))
                                                        else emptyList()
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    val subtotal = bill.sumOf { it.unitPrice * it.quantity }
                    val service = subtotal * 0.10
                    LazyColumn(
                        Modifier.fillMaxSize().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (order == null) {
                            item { Text("Mesa sem pedido aberto.", color = pal.muted) }
                        } else if (bill.isEmpty()) {
                            item { Text("Sem itens nesta mesa.", color = pal.muted) }
                        } else {
                            items(bill, key = { it.id }) { item ->
                                Card(
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = pal.card),
                                    modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(16.dp)),
                                ) {
                                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "${item.quantity}× ${item.name}",
                                                color = pal.text, fontWeight = FontWeight.SemiBold,
                                            )
                                            item.addons.forEach { (name, price) ->
                                                Text("+ $name • ${money(price)}", color = pal.muted, fontSize = 12.sp)
                                            }
                                            if (item.note != null) {
                                                Text("📝 ${item.note}", color = pal.muted, fontSize = 12.sp)
                                            }
                                        }
                                        Text(money(item.unitPrice * item.quantity), color = pal.text, fontWeight = FontWeight.Bold)
                                        IconButton(onClick = {
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) { api.removeItem(item.id, order.id) }
                                                    loadBill(); onChanged()
                                                } catch (e: Exception) {
                                                    message = e.message; isError = true
                                                }
                                            }
                                        }) { Icon(Icons.Filled.Delete, "Remover item", tint = Red) }
                                    }
                                }
                            }
                            item {
                                Card(
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = pal.card),
                                    modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(16.dp)),
                                ) {
                                    Column(Modifier.padding(16.dp)) {
                                        Row {
                                            Text("Subtotal", color = pal.muted, modifier = Modifier.weight(1f))
                                            Text(money(subtotal), color = pal.text)
                                        }
                                        Row {
                                            Text("Taxa de serviço (10%)", color = pal.muted, modifier = Modifier.weight(1f))
                                            Text(money(service), color = pal.text)
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Row {
                                            Text("Total", color = pal.text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                            Text(
                                                money(subtotal + service), color = pal.text,
                                                fontWeight = FontWeight.Bold, fontSize = 19.sp,
                                            )
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            "Para receber o pagamento, vá ao Caixa.",
                                            color = pal.muted, fontSize = 12.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    val subtotal = bill.sumOf { it.unitPrice * it.quantity }
                    val total = subtotal * 1.10
                    val n = splitN.toIntOrNull()
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        Text("Dividir entre quantas pessoas?", color = pal.text, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = splitN,
                            onValueChange = { if (it.isEmpty() || it.all { c -> c.isDigit() }) splitN = it },
                            singleLine = true, label = { Text("Pessoas") },
                            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                        )
                        Spacer(Modifier.height(16.dp))
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = pal.card),
                            modifier = Modifier.fillMaxWidth().border(1.dp, pal.border, RoundedCornerShape(20.dp)),
                        ) {
                            Column(
                                Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("Total da conta (com 10%)", color = pal.muted, fontSize = 13.sp)
                                Text(money(total), color = pal.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(12.dp))
                                Text("Cada pessoa paga", color = pal.muted, fontSize = 13.sp)
                                Text(
                                    if (n != null && n >= 1) money(total / n) else "—",
                                    color = Red, fontSize = 32.sp, fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "A divisão é apenas informativa. O recebimento é feito no Caixa.",
                            color = pal.muted, fontSize = 12.sp,
                        )
                    }
                }
                else -> {
                    val freeTables = tables.filter { it.status != "ocupada" && it.id != table.id }
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        Text("Mover esta conta para qual mesa livre?", color = pal.text, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(12.dp))
                        if (freeTables.isEmpty()) {
                            Text("Não há mesas livres.", color = pal.muted)
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(4),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(freeTables, key = { it.id }) { t ->
                                    val selected = transferTo?.id == t.id
                                    Card(
                                        shape = RoundedCornerShape(16.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (selected) Red else pal.card
                                        ),
                                        modifier = Modifier.height(64.dp)
                                            .border(1.dp, if (selected) Red else pal.border, RoundedCornerShape(16.dp))
                                            .clickable { transferTo = t },
                                    ) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(
                                                "Mesa ${t.number}",
                                                color = if (selected) Color.White else pal.text,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    val dest = transferTo ?: return@Button
                                    if (order == null) return@Button
                                    busy = true
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) {
                                                api.transferTable(order.id, table.id, dest)
                                            }
                                            message = "Conta transferida para a Mesa ${dest.number}"; isError = false
                                            onChanged(); onBack()
                                        } catch (e: Exception) {
                                            message = e.message; isError = true
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                                enabled = transferTo != null && !busy,
                                colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth().height(54.dp),
                            ) {
                                Icon(Icons.Filled.SwapHoriz, null)
                                Spacer(Modifier.width(8.dp))
                                Text("Transferir", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (configuring != null && menu != null) {
        ConfigureProductDialog(
            pal = pal, product = configuring!!, menu = menu,
            onCancel = { configuring = null },
            onConfirm = { line -> addLine(line); configuring = null },
        )
    }
}

@Composable
private fun ConfigureProductDialog(
    pal: Palette,
    product: Product,
    menu: MenuData,
    onCancel: () -> Unit,
    onConfirm: (CartLine) -> Unit,
) {
    var sizeLabel by remember {
        mutableStateOf(if (product.sizes.size == 1) product.sizes[0].label else null)
    }
    var half by remember { mutableStateOf<Product?>(null) }
    var wantHalf by remember { mutableStateOf(false) }
    val groups = menu.groupsFor(product.id)
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    val halfOptions = menu.products.filter {
        it.id != product.id && it.categoryId == product.categoryId && it.allowsHalf &&
            (sizeLabel == null || it.sizes.any { s -> s.label == sizeLabel })
    }
    val pickedAddons = groups.flatMap { g ->
        menu.addons.filter { it.groupId == g.id && it.id in picked }
            .map { CartAddon(it.id, it.name, it.price, g.name) }
    }
    val unitPrice = maxOf(
        product.priceAtSize(sizeLabel),
        half?.priceAtSize(sizeLabel) ?: 0.0,
    )
    val missingRequired = groups.any { g ->
        menu.addons.count { it.groupId == g.id && it.id in picked } < g.minSelect
    }
    val canConfirm = (product.sizes.isEmpty() || sizeLabel != null) &&
        (!wantHalf || half != null) && !missingRequired

    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = pal.card,
        title = { Text(product.name, color = pal.text, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (product.sizes.isNotEmpty()) {
                    Text("Escolha o tamanho", color = pal.text, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(product.sizes) { s ->
                            FilterChip(
                                selected = sizeLabel == s.label,
                                onClick = { sizeLabel = s.label; half = null },
                                label = { Text("${s.label} • ${money(s.price)}") },
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
                if (product.allowsHalf) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = wantHalf, onCheckedChange = { wantHalf = it; if (!it) half = null })
                        Text("Pizza meio a meio", color = pal.text, fontWeight = FontWeight.SemiBold)
                    }
                    if (wantHalf) {
                        if (halfOptions.isEmpty()) {
                            Text("Não há outro sabor disponível para este tamanho.", color = pal.muted, fontSize = 13.sp)
                        }
                        halfOptions.forEach { p ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .clickable { half = p }.padding(vertical = 6.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = half?.id == p.id, onClick = { half = p })
                                Text(p.name, color = pal.text, modifier = Modifier.weight(1f))
                                Text(money(p.priceAtSize(sizeLabel)), color = pal.muted, fontSize = 13.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                groups.forEach { g ->
                    Text(
                        g.name + if (g.minSelect > 0) " (mín. ${g.minSelect})" else " (opcional)",
                        color = pal.text, fontWeight = FontWeight.SemiBold,
                    )
                    menu.addons.filter { it.groupId == g.id }.forEach { a ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    picked = when {
                                        a.id in picked -> picked - a.id
                                        g.maxSelect == 1 -> picked.filter { id ->
                                            menu.addons.firstOrNull { it.id == id }?.groupId != g.id
                                        }.toSet() + a.id
                                        g.maxSelect > 0 &&
                                            menu.addons.count { it.groupId == g.id && it.id in picked } >= g.maxSelect -> picked
                                        else -> picked + a.id
                                    }
                                }.padding(vertical = 4.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = a.id in picked, onCheckedChange = null)
                            Text(a.name, color = pal.text, modifier = Modifier.weight(1f))
                            Text("+ ${money(a.price)}", color = pal.muted, fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text(
                    "Total do item: ${money(unitPrice + pickedAddons.sumOf { it.price })}",
                    color = pal.text, fontWeight = FontWeight.Bold,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        CartLine(
                            productId = product.id, productName = product.name, quantity = 1,
                            addons = pickedAddons,
                            halfProductId = half?.id, halfProductName = half?.name,
                            unitPrice = unitPrice, sizeLabel = sizeLabel,
                        )
                    )
                },
                enabled = canConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White),
            ) { Text("Adicionar") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}
