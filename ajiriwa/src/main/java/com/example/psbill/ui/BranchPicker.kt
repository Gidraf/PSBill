package com.example.psbill.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.psbill.core.ActivityLog
import com.example.psbill.core.Branches
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.theme.AjiriwaColors
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private data class BranchItem(val id: String, val name: String)
private data class BranchInfo(val items: List<BranchItem>, val canPickAll: Boolean, val locked: List<String>,
                              val isOwner: Boolean, val canMark: Boolean,
                              /** business lines (gas, water, shop ...): same X-Branch-Id rule as the web switcher */
                              val businesses: List<BranchItem> = emptyList())

private const val MARK_MAX_M = 50f

/** The last list of this login, so the top bar and the More menu show the same shops at once. */
private object BranchCache {
    @Volatile var key: String = ""
    @Volatile var info: BranchInfo? = null
}

/** Loads the shops (GET /api/v1/branches/<pid>) and drops a picked shop that is gone. Shared by the picker and More. */
@Composable
private fun rememberBranchInfo(ctx: ModuleContext, current: MutableState<String>): BranchInfo? {
    val context = LocalContext.current
    val key = ctx.partnerId + "|" + ctx.userJson.hashCode()     // two logins of one business may see different shops
    var info by remember(key) { mutableStateOf(BranchCache.info.takeIf { BranchCache.key == key }) }
    LaunchedEffect(key) {
        Branches.init(context)
        current.value = Branches.current
        if (ctx.partnerId.isBlank()) return@LaunchedEffect
        val fresh = withContext(Dispatchers.IO) { load(ctx) } ?: return@LaunchedEffect
        BranchCache.key = key
        BranchCache.info = fresh
        info = fresh
        if (current.value.isNotBlank() && (fresh.items + fresh.businesses).none { it.id == current.value }) {   // removed / not mine any more
            Branches.set(context, ctx.partnerId, "")
            current.value = ""
        }
    }
    return info
}

private fun allLabel(i: BranchInfo) =
    if (i.locked.isNotEmpty()) "All my shops" else if (i.items.isEmpty()) "All businesses" else "All shops"

private fun currentLabel(i: BranchInfo, current: String): String =
    (i.items + i.businesses).firstOrNull { it.id == current }?.name
        ?: if (!i.canPickAll && i.items.size == 1) i.items[0].name else allLabel(i)

private fun canPick(i: BranchInfo) = i.canPickAll || i.items.size > 1 || i.businesses.isNotEmpty()

/** One row of More -> Switch shop ([id] empty = all of them). */
class ShopOption(val id: String, val name: String)

/** The shops and business lines for More, picked exactly like in the top bar. */
class ShopsState(val options: List<ShopOption>, val current: String, val currentName: String, val pick: (String) -> Unit)

/** Null while loading and for a login with fewer than two shops / business lines: nothing to switch. */
@Composable
fun rememberShops(ctx: ModuleContext): ShopsState? {
    val context = LocalContext.current
    val current = remember { mutableStateOf(Branches.current) }
    val i = rememberBranchInfo(ctx, current) ?: return null
    val places = i.items + i.businesses
    if (places.size < 2 || !canPick(i)) return null
    val options = listOf(ShopOption("", allLabel(i))) + places.map { ShopOption(it.id, it.name) }
    return ShopsState(options, current.value, currentLabel(i, current.value)) { id -> pick(context, ctx, id) { current.value = it } }
}

/**
 * Top bar branch picker (server GET /api/v1/branches/<pid>). Hidden for one-shop businesses. Owners pick
 * "All shops" or one; branch staff see their branch. Attendants whose role has `branches.edit` get
 * "Mark this shop here" (GPS, only in a build that declares location - never in the owner app).
 */
@Composable
fun BranchPicker(ctx: ModuleContext) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var confirmMark by remember { mutableStateOf(false) }
    val currentState = remember { mutableStateOf(Branches.current) }
    var current by currentState
    val info = rememberBranchInfo(ctx, currentState)

    val markHere: () -> Unit = {
        marking = true
        scope.launch {
            val msg = mark(context, ctx, target(info, current))
            marking = false
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { it }) markHere()
        else Toast.makeText(context, "Location is needed to mark where the shop is.", Toast.LENGTH_LONG).show()
    }

    val i = info ?: return
    if (i.items.isEmpty() && i.businesses.isEmpty()) return
    val label = currentLabel(i, current)
    val canMarkHere = i.canMark && !i.isOwner && i.items.any { it.id == target(i, current) } && Branches.buildHasLocation(context)
    val pickable = canPick(i)

    Box {
        TextButton(onClick = { if (pickable || canMarkHere) open = true }) {
            Text(label, color = AjiriwaColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (pickable) {
                DropdownMenuItem(text = { Text(allLabel(i), fontWeight = if (current.isBlank()) FontWeight.Bold else null) },
                    onClick = { open = false; pick(context, ctx, "") { current = it } })
                i.items.forEach { b ->
                    DropdownMenuItem(text = { Text(b.name, fontWeight = if (b.id == current) FontWeight.Bold else null) },
                        onClick = { open = false; pick(context, ctx, b.id) { current = it } })
                }
                if (i.businesses.isNotEmpty()) {
                    if (i.items.isNotEmpty()) HorizontalDivider()
                    i.businesses.forEach { b ->
                        DropdownMenuItem(text = { Text(b.name, fontWeight = if (b.id == current) FontWeight.Bold else null) },
                            onClick = { open = false; pick(context, ctx, b.id) { current = it } })
                    }
                }
            }
            if (canMarkHere) {
                if (pickable) HorizontalDivider()
                DropdownMenuItem(text = { Text(if (marking) "Getting GPS..." else "Mark this shop here") }, enabled = !marking,
                    onClick = { open = false; confirmMark = true })
            }
        }
    }

    if (confirmMark) {
        val name = i.items.firstOrNull { it.id == target(i, current) }?.name ?: "this shop"
        AlertDialog(
            onDismissRequest = { confirmMark = false },
            title = { Text("Mark $name here?") },
            text = { Text("Stand inside the shop. The phone's GPS will be saved as the shop's location " +
                "(it must be accurate to ${MARK_MAX_M.toInt()} m or better).") },
            confirmButton = {
                TextButton(onClick = {
                    confirmMark = false
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
                    if (granted) markHere()
                    else askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text("Mark here") }
            },
            dismissButton = { TextButton(onClick = { confirmMark = false }) { Text("Cancel") } },
        )
    }
}

/** The branch "Mark this shop here" applies to: the picked one, else the only branch this login works in. */
private fun target(i: BranchInfo?, current: String): String? {
    if (i == null) return null
    if (current.isNotBlank()) return current
    return i.locked.singleOrNull() ?: if (!i.canPickAll && i.items.size == 1) i.items[0].id else null
}

private fun pick(context: Context, ctx: ModuleContext, id: String, done: (String) -> Unit) {
    if (id == Branches.current) return
    Branches.set(context, ctx.partnerId, id)
    done(id)
    (context as? Activity)?.recreate()   // every screen reloads with the new branch
}

private fun load(ctx: ModuleContext): BranchInfo? = runCatching {
    val req = Request.Builder().url("${ctx.baseUrl}/api/v1/branches/${ctx.partnerId}").headers(ctx.headers()).get().build()
    ActivityLog.client.newCall(req).execute().use { r ->
        if (!r.isSuccessful) return null
        val j = JSONObject(r.body?.string().orEmpty())
        val arr = j.optJSONArray("items")
        val items = (0 until (arr?.length() ?: 0)).map { k ->
            val o = arr!!.getJSONObject(k)
            BranchItem(o.optString("id"), o.optString("name"))
        }
        val lockedArr = j.optJSONArray("locked")
        val locked = (0 until (lockedArr?.length() ?: 0)).map { lockedArr!!.getString(it) }
        val bArr = j.optJSONArray("businesses")
        val businesses = (0 until (bArr?.length() ?: 0)).map { k ->
            val o = bArr!!.getJSONObject(k)
            BranchItem(o.optString("id"), o.optString("name"))
        }
        BranchInfo(items, j.optBoolean("can_pick_all", true), locked, j.optBoolean("is_owner"), j.optBoolean("can_mark"), businesses)
    }
}.getOrNull()

@SuppressLint("MissingPermission")
private suspend fun mark(context: Context, ctx: ModuleContext, branchId: String?): String {
    if (branchId == null) return "Pick the shop first."
    val loc = runCatching {
        val client = LocationServices.getFusedLocationProviderClient(context)
        val task = client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
        withContext(Dispatchers.IO) { com.google.android.gms.tasks.Tasks.await(task, 30, java.util.concurrent.TimeUnit.SECONDS) }
    }.getOrNull() ?: return "No GPS fix. Turn on location, stand inside the shop and try again."
    if (!loc.hasAccuracy() || loc.accuracy > MARK_MAX_M) {
        return "GPS is not precise enough (${loc.accuracy.toInt()} m). Stand inside the shop, wait a moment and try again."
    }
    return withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("lat", loc.latitude).put("lng", loc.longitude).put("accuracy", loc.accuracy.toDouble())
                .toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("${ctx.baseUrl}/api/v1/branches/${ctx.partnerId}/$branchId/location/here")
                .headers(ctx.headers()).post(body).build()
            ActivityLog.client.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.isSuccessful) "Shop location saved (GPS within ${loc.accuracy.toInt()} m)."
                else runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "Could not save the shop location. Try again."
            }
        }.getOrElse { "No connection. Try again." }
    }
}
