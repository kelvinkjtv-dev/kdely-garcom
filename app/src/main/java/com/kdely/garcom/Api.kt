package com.kdely.garcom

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Cliente REST do Supabase, mesmo padrão do Kdely Entregador: login da equipe
// cadastrada no restaurante (usuário vira usuario@kdely.local, igual à web),
// sessão com refresh token cifrado no Keystore e leitura/escrita nas tabelas
// do tenant sob RLS. O envio para a cozinha replica o placeWaiterOrder da
// web (reusa pedido aberto da mesa, grava itens/adicionais e o total).

data class Session(val accessToken: String, val refreshToken: String, val userId: String, val email: String)

data class Profile(
    val id: String,
    val fullName: String,
    val email: String,
    val restaurantId: String,
    val restaurantName: String,
    val roles: List<String>,
)

data class TableInfo(val id: String, val number: Int, val status: String)

data class OpenOrder(
    val id: String,
    val tableId: String?,
    val createdAt: String,
    val items: Int,
    val total: Double,
    val waiter: String?,
    val openedBy: String?,
    val status: String = "aberto",
)

data class TableCall(val id: String, val tableId: String, val type: String, val createdAt: String)

data class Category(val id: String, val name: String)

data class Addon(val id: String, val groupId: String, val name: String, val price: Double)
data class AddonGroup(val id: String, val name: String, val minSelect: Int, val maxSelect: Int)

data class PizzaSize(val label: String, val price: Double)

data class Product(
    val id: String,
    val name: String,
    val description: String,
    val price: Double,
    val categoryId: String?,
    val trackStock: Boolean,
    val stock: Int,
    val allowsHalf: Boolean,
    val sizes: List<PizzaSize>,
    val imageUrl: String? = null,
) {
    val minPrice: Double get() = if (sizes.isEmpty()) price else sizes.minOf { it.price }
    fun priceAtSize(label: String?): Double =
        if (label == null) price else sizes.firstOrNull { it.label == label }?.price ?: price
}

data class MenuData(
    val products: List<Product>,
    val categories: List<Category>,
    val addonGroups: List<AddonGroup>,
    val addons: List<Addon>,
    val productAddonGroups: Map<String, List<String>>,
) {
    fun groupsFor(productId: String): List<AddonGroup> {
        val ids = productAddonGroups[productId] ?: return emptyList()
        return addonGroups.filter { it.id in ids }
    }
}

data class CartAddon(val addonId: String, val name: String, val price: Double, val groupName: String)

data class CartLine(
    val productId: String,
    val productName: String,
    var quantity: Int,
    var note: String = "",
    val addons: List<CartAddon> = emptyList(),
    val halfProductId: String? = null,
    val halfProductName: String? = null,
    val unitPrice: Double,
    val sizeLabel: String? = null,
) {
    val lineTotal: Double get() = (unitPrice + addons.sumOf { it.price }) * quantity
}

data class BillItem(
    val id: String,
    val quantity: Int,
    val name: String,
    val unitPrice: Double,
    val note: String?,
    val addons: List<Pair<String, Double>>,
)

class ApiException(message: String) : Exception(message)

object SessionStore {
    private const val PREFS = "kdely_garcom_session"
    private const val KEY = "session_enc"
    private const val ALIAS = "kdely_garcom_session_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun save(ctx: Context, s: Session) {
        val json = JSONObject()
            .put("a", s.accessToken).put("r", s.refreshToken)
            .put("u", s.userId).put("e", s.email).toString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val enc = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(enc, Base64.NO_WRAP)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, blob).apply()
    }

    fun load(ctx: Context): Session? = try {
        val blob = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return null
        val (ivB64, encB64) = blob.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, key(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
        )
        val json = JSONObject(String(cipher.doFinal(Base64.decode(encB64, Base64.NO_WRAP)), Charsets.UTF_8))
        Session(json.getString("a"), json.getString("r"), json.getString("u"), json.getString("e"))
    } catch (e: Exception) {
        null
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}

class Api(private val ctx: Context) {
    private val base = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
    var session: Session? = SessionStore.load(ctx)
        private set

    val configured: Boolean get() = base.isNotBlank() && apiKey.isNotBlank()

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        auth: Boolean = true,
        prefer: String? = null,
    ): Pair<Int, String> {
        if (!configured) throw ApiException("App sem configuração do servidor. Avise o suporte Kdely.")
        val conn = URL("$base$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("apikey", apiKey)
        conn.setRequestProperty("Content-Type", "application/json")
        if (auth) session?.let { conn.setRequestProperty("Authorization", "Bearer ${it.accessToken}") }
        if (prefer != null) conn.setRequestProperty("Prefer", prefer)
        if (body != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val text = try {
            (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
        } catch (e: Exception) {
            ""
        }
        conn.disconnect()
        return code to text
    }

    private fun errorMessage(code: Int, text: String): String {
        val msg = try {
            val j = JSONObject(text)
            j.optString("message").ifBlank { j.optString("error_description") }
                .ifBlank { j.optString("error") }.ifBlank { j.optString("hint") }
        } catch (e: Exception) {
            ""
        }
        return when {
            msg.contains("Invalid login credentials", true) -> "Usuário ou senha incorretos."
            msg.isNotBlank() -> msg
            code == 401 -> "Sessão expirada. Entre de novo."
            else -> "Erro do servidor ($code). Tente de novo."
        }
    }

    private fun get(path: String): JSONArray {
        val (code, text) = request("GET", path)
        if (code == 401 && refresh()) {
            val (c2, t2) = request("GET", path)
            if (c2 in 200..299) return JSONArray(t2.ifBlank { "[]" })
            throw ApiException(errorMessage(c2, t2))
        }
        if (code !in 200..299) throw ApiException(errorMessage(code, text))
        return JSONArray(text.ifBlank { "[]" })
    }

    private fun write(method: String, path: String, body: JSONObject, prefer: String? = "return=representation"): JSONArray {
        var (code, text) = request(method, path, body.toString(), prefer = prefer)
        if (code == 401 && refresh()) {
            val retry = request(method, path, body.toString(), prefer = prefer)
            code = retry.first; text = retry.second
        }
        if (code !in 200..299) throw ApiException(errorMessage(code, text))
        return if (text.isBlank()) JSONArray() else JSONArray(text)
    }

    // ---- Auth (mesmo login cadastrado no restaurante) ----

    fun login(username: String, password: String): Profile {
        val raw = username.trim().lowercase()
        val email = if (raw.contains("@")) raw
        else raw.replace(Regex("[^a-z0-9_.-]"), "") + "@kdely.local"
        val (code, text) = request(
            "POST", "/auth/v1/token?grant_type=password",
            JSONObject().put("email", email).put("password", password).toString(),
            auth = false,
        )
        if (code !in 200..299) throw ApiException(errorMessage(code, text))
        val j = JSONObject(text)
        val user = j.getJSONObject("user")
        session = Session(
            j.getString("access_token"), j.getString("refresh_token"),
            user.getString("id"), user.optString("email", email),
        )
        SessionStore.save(ctx, session!!)
        return profile()
    }

    @Synchronized
    fun refresh(): Boolean {
        val s = session ?: return false
        return try {
            val (code, text) = request(
                "POST", "/auth/v1/token?grant_type=refresh_token",
                JSONObject().put("refresh_token", s.refreshToken).toString(),
                auth = false,
            )
            if (code !in 200..299) return false
            val j = JSONObject(text)
            session = s.copy(
                accessToken = j.getString("access_token"),
                refreshToken = j.optString("refresh_token", s.refreshToken),
            )
            SessionStore.save(ctx, session!!)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun logout() {
        try { request("POST", "/auth/v1/logout", "{}") } catch (e: Exception) { }
        session = null
        SessionStore.clear(ctx)
    }

    fun profile(): Profile {
        val s = session ?: throw ApiException("Sem sessão.")
        val profs = get("/rest/v1/profiles?select=id,email,full_name,restaurant_id&id=eq.${enc(s.userId)}")
        val prof = if (profs.length() > 0) profs.getJSONObject(0) else JSONObject()
        val rolesArr = get("/rest/v1/user_roles?select=role,restaurant_id&user_id=eq.${enc(s.userId)}")
        val roles = (0 until rolesArr.length()).map { rolesArr.getJSONObject(it).optString("role") }
        var restaurantId = prof.optString("restaurant_id")
        if (restaurantId.isBlank() && rolesArr.length() > 0) {
            restaurantId = rolesArr.getJSONObject(0).optString("restaurant_id")
        }
        if (restaurantId.isBlank() || restaurantId == "null") {
            throw ApiException("Usuário sem restaurante vinculado.")
        }
        if (roles.none { it in listOf("garcom", "restaurante", "super_admin") }) {
            throw ApiException("Este usuário não é garçom deste restaurante.")
        }
        var restaurantName = ""
        try {
            val rests = get("/rest/v1/restaurants?select=name&id=eq.${enc(restaurantId)}")
            if (rests.length() > 0) restaurantName = rests.getJSONObject(0).optString("name")
        } catch (e: Exception) { }
        return Profile(
            id = s.userId,
            fullName = prof.optString("full_name").ifBlank { s.email.substringBefore("@") },
            email = prof.optString("email").ifBlank { s.email },
            restaurantId = restaurantId,
            restaurantName = restaurantName,
            roles = roles,
        )
    }

    // ---- Mesas e pedidos abertos ----

    fun tables(restaurantId: String): List<TableInfo> {
        val arr = get("/rest/v1/tables?select=id,number,status&restaurant_id=eq.${enc(restaurantId)}&order=number.asc")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            TableInfo(o.getString("id"), o.optInt("number"), o.optString("status", "livre"))
        }
    }

    fun openOrders(restaurantId: String): List<OpenOrder> {
        // opened_by é uuid SEM foreign key (schema real), então o PostgREST
        // não aceita embed profiles:opened_by — era o erro "Could not find a
        // relationship between 'orders' and 'opened_by'" que zerava as mesas.
        // Busca os pedidos sem embed e resolve o nome do garçom à parte.
        val select = "id,table_id,created_at,opened_by,status,order_items(quantity,unit_price)"
        val arr = get(
            "/rest/v1/orders?select=${enc(select)}&restaurant_id=eq.${enc(restaurantId)}" +
                "&status=eq.aberto&archived_at=is.null"
        )
        val waiterNames = waiterNames(arr)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val items = o.optJSONArray("order_items") ?: JSONArray()
            var count = 0
            var total = 0.0
            for (i in 0 until items.length()) {
                val it2 = items.getJSONObject(i)
                count += it2.optInt("quantity")
                total += it2.optDouble("unit_price") * it2.optInt("quantity")
            }
            val waiter = waiterNames[o.optString("opened_by")]
            OpenOrder(
                id = o.getString("id"),
                tableId = o.optString("table_id").takeIf { v -> v.isNotBlank() && v != "null" },
                createdAt = o.optString("created_at"),
                items = count,
                total = total,
                waiter = waiter,
                openedBy = o.optString("opened_by").takeIf { v -> v.isNotBlank() && v != "null" },
                status = o.optString("status").ifBlank { "aberto" },
            )
        }
    }


    private fun waiterNames(orders: JSONArray): Map<String, String> {
        val ids = (0 until orders.length())
            .map { orders.getJSONObject(it).optString("opened_by") }
            .filter { it.isNotBlank() && it != "null" }
            .distinct()
        if (ids.isEmpty()) return emptyMap()
        return try {
            val arr = get(
                "/rest/v1/profiles?select=id,full_name,email&id=in.(${ids.joinToString(",")})"
            )
            (0 until arr.length()).associate {
                val p = arr.getJSONObject(it)
                p.getString("id") to p.optString("full_name").ifBlank { p.optString("email") }
            }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    // Chamando/Conta do QR da mesa: se a tabela table_calls existir no
    // backend (plano em docs/chamando-conta.md), o app usa; se o servidor
    // responder erro (tabela ausente/RLS), o recurso fica desligado sem
    // quebrar nada. Aceita variações de status/tipo para não depender de
    // um único texto ('aberto'/'aberta'/'pendente', 'conta' no tipo).
    fun tableCalls(restaurantId: String): List<TableCall>? {
        fun parse(arr: JSONArray): List<TableCall> = (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val status = o.optString("status").lowercase()
            if (status in listOf("atendido", "atendida", "fechado", "fechada", "resolvido", "cancelado")) {
                return@mapNotNull null
            }
            val type = if (o.optString("type").contains("conta", ignoreCase = true)) "conta" else "chamando"
            TableCall(o.getString("id"), o.getString("table_id"), type, o.optString("created_at"))
        }
        val basePath = "/rest/v1/table_calls?restaurant_id=eq.${enc(restaurantId)}&order=created_at.asc"
        return try {
            parse(get("$basePath&select=id,table_id,type,status,created_at"))
        } catch (e: Exception) {
            try {
                // Backend sem coluna status: busca sem ela (tudo que existe
                // é chamada aberta; o Atendido apaga via PATCH de status
                // pode não existir, então o ack tem fallback próprio).
                parse(get("$basePath&select=id,table_id,type,created_at"))
            } catch (e2: Exception) {
                null
            }
        }
    }

    fun ackTableCall(callId: String) {
        try {
            write(
                "PATCH", "/rest/v1/table_calls?id=eq.${enc(callId)}",
                JSONObject().put("status", "atendido")
                    .put("attended_at", java.time.Instant.now().toString())
                    .put("attended_by", session?.userId),
                prefer = "return=minimal",
            )
        } catch (e: Exception) {
            // Colunas attended_* podem não existir: tenta só o status.
            write(
                "PATCH", "/rest/v1/table_calls?id=eq.${enc(callId)}",
                JSONObject().put("status", "atendido"), prefer = "return=minimal",
            )
        }
    }

    // ---- Cardápio com cache em disco (abre rápido, atualiza atrás) ----

    // filesDir (persistente), não cacheDir: o Android pode limpar o cache
    // e aí o cardápio voltava a demorar na primeira abertura da mesa.
    private fun menuCacheFile(restaurantId: String) = File(ctx.filesDir, "menu-$restaurantId.json")
    private fun legacyMenuCacheFile(restaurantId: String) = File(ctx.cacheDir, "menu-$restaurantId.json")

    fun cachedMenu(restaurantId: String): MenuData? = try {
        val f = menuCacheFile(restaurantId).takeIf { it.exists() }
            ?: legacyMenuCacheFile(restaurantId).takeIf { it.exists() }
        if (f == null) null else parseMenu(JSONObject(f.readText()))
    } catch (e: Exception) {
        null
    }

    fun fetchMenu(restaurantId: String): MenuData {
        // As 5 consultas em paralelo (antes eram em sequência e somavam a
        // latência de todas). O cache em disco já foi mostrado na tela;
        // isto é o "revalidate" do stale-while-revalidate.
        val pool = Executors.newFixedThreadPool(5)
        try {
            fun async(path: String) = pool.submit(Callable { get(path) })
            val productsF = async(
                "/rest/v1/products?select=*&restaurant_id=eq.${enc(restaurantId)}&active=eq.true" +
                    "&or=(track_stock.eq.false,stock.gt.0)&order=sort_order.asc,created_at.asc"
            )
            val categoriesF = async(
                "/rest/v1/categories?select=id,name&restaurant_id=eq.${enc(restaurantId)}&order=sort_order.asc,created_at.asc"
            )
            val groupsF = async(
                "/rest/v1/addon_groups?select=id,name,min_select,max_select&restaurant_id=eq.${enc(restaurantId)}&order=sort_order.asc,created_at.asc"
            )
            val addonsF = async("/rest/v1/addons?select=id,group_id,name,price&active=eq.true&order=sort_order.asc,created_at.asc")
            val linksF = async("/rest/v1/product_addon_groups?select=product_id,group_id")
            val raw = JSONObject()
                .put("products", productsF.get()).put("categories", categoriesF.get())
                .put("groups", groupsF.get()).put("addons", addonsF.get()).put("links", linksF.get())
            try {
                // O cache em disco é só a primeira pintura instantânea;
                // quem manda é esta busca. Só regrava se mudou algo
                // (produto/preço/estoque/categoria), para o poll de 15s
                // não ficar escrevendo o mesmo arquivo o dia todo.
                val rawText = raw.toString()
                val target = menuCacheFile(restaurantId)
                if (!target.exists() || target.readText() != rawText) {
                    val tmp = File(ctx.filesDir, target.name + ".tmp")
                    tmp.writeText(rawText)
                    if (!tmp.renameTo(target)) {
                        target.writeText(rawText); tmp.delete()
                    }
                }
            } catch (e: Exception) { }
            return parseMenu(raw)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? Exception) ?: e
        } finally {
            pool.shutdown()
        }
    }

    // Foto do produto: mesmo tratamento da web (transformStoredImageUrl).
    // A image_url gravada pode ser URL assinada expirada ou de
    // transformação; extrai bucket+path e reconstrói a URL pública do
    // arquivo original, que é a que carrega no plano Free do Supabase.
    private fun normalizeImageUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isBlank() || value == "null") return null
        val storage = Regex(
            """/storage/v1/(?:object/(?:public|sign|authenticated)|render/image/(?:public|sign|authenticated))/([^/?#]+)/([^?#]+)""",
            RegexOption.IGNORE_CASE,
        ).find(value)
        val relative = Regex(
            """^(product-images|restaurant-logos|restaurant-assets)/(.+)$""",
            RegexOption.IGNORE_CASE,
        ).find(value.trimStart('/'))
        val bucket: String
        val path: String
        when {
            storage != null -> {
                bucket = storage.groupValues[1]
                path = storage.groupValues[2]
            }
            relative != null -> {
                bucket = relative.groupValues[1]
                path = relative.groupValues[2].split("?", "#")[0]
            }
            value.startsWith("http://") || value.startsWith("https://") -> return value
            else -> return null
        }
        val encodedPath = path.split('/').joinToString("/") { segment ->
            Uri.encode(Uri.decode(segment))
        }
        return "$base/storage/v1/object/public/$bucket/$encodedPath"
    }

    private fun parseMenu(raw: JSONObject): MenuData {
        val productsArr = raw.optJSONArray("products") ?: JSONArray()
        val products = (0 until productsArr.length()).map {
            val o = productsArr.getJSONObject(it)
            val sizesArr = o.optJSONArray("pizza_sizes") ?: JSONArray()
            val sizes = (0 until sizesArr.length()).mapNotNull { i ->
                val s = sizesArr.optJSONObject(i) ?: return@mapNotNull null
                val label = s.optString("label").trim().uppercase()
                if (label.isBlank()) null else PizzaSize(label, s.optDouble("price"))
            }
            Product(
                id = o.getString("id"),
                name = o.optString("name"),
                description = o.optString("description"),
                price = o.optDouble("price"),
                categoryId = o.optString("category_id").takeIf { v -> v.isNotBlank() && v != "null" },
                trackStock = o.optBoolean("track_stock"),
                stock = o.optInt("stock"),
                allowsHalf = o.optBoolean("allows_half_half") || o.optBoolean("allow_half"),
                sizes = sizes,
                imageUrl = normalizeImageUrl(o.optString("image_url")),
            )
        }
        val catsArr = raw.optJSONArray("categories") ?: JSONArray()
        val categories = (0 until catsArr.length()).map {
            val o = catsArr.getJSONObject(it)
            Category(o.getString("id"), o.optString("name"))
        }
        val groupsArr = raw.optJSONArray("groups") ?: JSONArray()
        val groups = (0 until groupsArr.length()).map {
            val o = groupsArr.getJSONObject(it)
            AddonGroup(o.getString("id"), o.optString("name"), o.optInt("min_select"), o.optInt("max_select"))
        }
        val addonsArr = raw.optJSONArray("addons") ?: JSONArray()
        val addons = (0 until addonsArr.length()).map {
            val o = addonsArr.getJSONObject(it)
            Addon(o.getString("id"), o.optString("group_id"), o.optString("name"), o.optDouble("price"))
        }
        val linksArr = raw.optJSONArray("links") ?: JSONArray()
        val links = mutableMapOf<String, MutableList<String>>()
        for (i in 0 until linksArr.length()) {
            val o = linksArr.getJSONObject(i)
            links.getOrPut(o.optString("product_id")) { mutableListOf() }.add(o.optString("group_id"))
        }
        return MenuData(products, categories, groups, addons, links)
    }

    // ---- Conta da mesa ----

    fun billItems(orderId: String): List<BillItem> {
        val select = "id,quantity,unit_price,notes,half_product_name,products!order_items_product_id_fkey(name),order_item_addons(name,price)"
        val arr = get("/rest/v1/order_items?select=${enc(select)}&order_id=eq.${enc(orderId)}&order=created_at.asc")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val baseName = o.optJSONObject("products")?.optString("name") ?: "Item"
            val half = o.optString("half_product_name")
            val addonsArr = o.optJSONArray("order_item_addons") ?: JSONArray()
            BillItem(
                id = o.getString("id"),
                quantity = o.optInt("quantity"),
                name = if (half.isNotBlank() && half != "null") "½ $baseName / ½ $half" else baseName,
                unitPrice = o.optDouble("unit_price"),
                note = o.optString("notes").takeIf { v -> v.isNotBlank() && v != "null" },
                addons = (0 until addonsArr.length()).map { i ->
                    val a = addonsArr.getJSONObject(i)
                    a.optString("name") to a.optDouble("price")
                },
            )
        }
    }

    // Replica do placeWaiterOrder da web usando o JWT do garçom (RLS do tenant).
    fun sendToKitchen(profile: Profile, table: TableInfo, cart: List<CartLine>): String {
        val existing = get(
            "/rest/v1/orders?select=id&restaurant_id=eq.${enc(profile.restaurantId)}" +
                "&table_id=eq.${enc(table.id)}&status=eq.aberto&archived_at=is.null"
        )
        val orderId: String
        var previousTotal = 0.0
        if (existing.length() > 0) {
            orderId = existing.getJSONObject(0).getString("id")
            val prev = get("/rest/v1/order_items?select=quantity,unit_price&order_id=eq.${enc(orderId)}")
            for (i in 0 until prev.length()) {
                val o = prev.getJSONObject(i)
                previousTotal += o.optDouble("unit_price") * o.optInt("quantity")
            }
        } else {
            val created = write(
                "POST", "/rest/v1/orders",
                JSONObject()
                    .put("restaurant_id", profile.restaurantId)
                    .put("table_id", table.id)
                    .put("origin", "garcom")
                    .put("order_type", "mesa")
                    .put("opened_by", profile.id),
            )
            if (created.length() == 0) throw ApiException("Falha ao registrar pedido.")
            orderId = created.getJSONObject(0).getString("id")
        }

        val itemsPayload = JSONArray()
        var newTotal = previousTotal
        for (line in cart) {
            val unit = line.unitPrice + line.addons.sumOf { it.price }
            newTotal += unit * line.quantity
            val noteParts = listOfNotNull(
                line.sizeLabel?.let { "Tamanho: $it" },
                line.note.trim().takeIf { it.isNotBlank() },
            )
            itemsPayload.put(
                JSONObject()
                    .put("order_id", orderId)
                    .put("product_id", line.productId)
                    .put("quantity", line.quantity)
                    .put("unit_price", unit)
                    .put("notes", if (noteParts.isEmpty()) JSONObject.NULL else noteParts.joinToString("\n"))
                    .put("half_product_id", line.halfProductId ?: JSONObject.NULL)
                    .put("half_product_name", line.halfProductName ?: JSONObject.NULL)
            )
        }
        val (code, text) = request(
            "POST", "/rest/v1/order_items", itemsPayload.toString(),
            prefer = "return=representation",
        )
        if (code !in 200..299) {
            if (existing.length() == 0) {
                try { request("DELETE", "/rest/v1/orders?id=eq.${enc(orderId)}") } catch (e: Exception) { }
            }
            throw ApiException(errorMessage(code, text))
        }
        val inserted = JSONArray(text.ifBlank { "[]" })

        val addonRows = JSONArray()
        cart.forEachIndexed { index, line ->
            if (line.addons.isNotEmpty() && index < inserted.length()) {
                val itemId = inserted.getJSONObject(index).getString("id")
                for (a in line.addons) {
                    addonRows.put(
                        JSONObject()
                            .put("order_item_id", itemId)
                            .put("addon_id", a.addonId)
                            .put("name", a.name)
                            .put("price", a.price)
                    )
                }
            }
        }
        if (addonRows.length() > 0) {
            try {
                request("POST", "/rest/v1/order_item_addons", addonRows.toString(), prefer = "return=minimal")
            } catch (e: Exception) { }
        }
        // Reafirma unit_price (gatilhos podem recalcular) e o total, igual à web.
        for (i in 0 until inserted.length()) {
            val line = cart.getOrNull(i) ?: break
            val unit = line.unitPrice + line.addons.sumOf { it.price }
            try {
                request(
                    "PATCH", "/rest/v1/order_items?id=eq.${enc(inserted.getJSONObject(i).getString("id"))}",
                    JSONObject().put("unit_price", unit).toString(), prefer = "return=minimal",
                )
            } catch (e: Exception) { }
        }
        write(
            "PATCH", "/rest/v1/orders?id=eq.${enc(orderId)}",
            JSONObject().put("total", newTotal), prefer = "return=minimal",
        )
        try {
            write(
                "PATCH", "/rest/v1/tables?id=eq.${enc(table.id)}",
                JSONObject().put("status", "ocupada"), prefer = "return=minimal",
            )
        } catch (e: Exception) { }
        return orderId
    }

    fun removeItem(itemId: String, orderId: String) {
        val (code, text) = request("DELETE", "/rest/v1/order_items?id=eq.${enc(itemId)}")
        if (code !in 200..299) throw ApiException(errorMessage(code, text))
        val remaining = get("/rest/v1/order_items?select=id&order_id=eq.${enc(orderId)}")
        if (remaining.length() == 0) {
            // Sem itens, cancela o pedido aberto para liberar a mesa (igual à web).
            val ord = get("/rest/v1/orders?select=status,table_id&id=eq.${enc(orderId)}")
            if (ord.length() > 0 && ord.getJSONObject(0).optString("status") == "aberto") {
                write(
                    "PATCH", "/rest/v1/orders?id=eq.${enc(orderId)}",
                    JSONObject().put("status", "cancelado"), prefer = "return=minimal",
                )
                val tableId = ord.getJSONObject(0).optString("table_id")
                if (tableId.isNotBlank() && tableId != "null") {
                    try {
                        write(
                            "PATCH", "/rest/v1/tables?id=eq.${enc(tableId)}",
                            JSONObject().put("status", "livre"), prefer = "return=minimal",
                        )
                    } catch (e: Exception) { }
                }
            }
        }
    }

    fun transferTable(orderId: String, fromTableId: String, toTable: TableInfo) {
        val dest = get(
            "/rest/v1/orders?select=id&table_id=eq.${enc(toTable.id)}&status=eq.aberto&archived_at=is.null"
        )
        if (dest.length() > 0) throw ApiException("Mesa de destino já está ocupada.")
        write(
            "PATCH", "/rest/v1/orders?id=eq.${enc(orderId)}",
            JSONObject().put("table_id", toTable.id), prefer = "return=minimal",
        )
        try {
            write(
                "PATCH", "/rest/v1/tables?id=eq.${enc(toTable.id)}",
                JSONObject().put("status", "ocupada"), prefer = "return=minimal",
            )
            write(
                "PATCH", "/rest/v1/tables?id=eq.${enc(fromTableId)}",
                JSONObject().put("status", "livre"), prefer = "return=minimal",
            )
        } catch (e: Exception) { }
    }
}
