package com.example.psbill.modules.orders

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.example.psbill.core.FeatureModule
import com.example.psbill.core.ModuleContext
import com.example.psbill.core.NavModule
import com.example.psbill.ui.screens.OrdersScreen

object OrdersFeature : FeatureModule() {
    override val slug = "orders"
    override val nav = NavModule("orders", "Orders", Icons.Filled.ShoppingCart, listOf("orders"), order = 10)

    @Composable
    override fun Content(ctx: ModuleContext) {
        var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
            androidx.compose.material3.TabRow(selectedTabIndex = tab, containerColor = com.example.psbill.ui.theme.AjiriwaColors.Canvas,
                contentColor = com.example.psbill.ui.theme.AjiriwaColors.Primary) {
                listOf("Orders", "My deliveries", "Feedback").forEachIndexed { i, t ->
                    androidx.compose.material3.Tab(selected = tab == i, onClick = { tab = i }, text = { androidx.compose.material3.Text(t) })
                }
            }
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> OrdersScreen(ctx.server, ctx.headers, partnerId = ctx.partnerId)
                    1 -> MyDeliveries(ctx)
                    else -> com.example.psbill.ui.FeedbackScreen(ctx.baseUrl, ctx.headers, ctx.partnerId)
                }
            }
        }
    }

    /** Delivery tracking needs location; ask once after sign-in. */
    @Composable
    override fun SessionEffects(ctx: ModuleContext) {
        val context = LocalContext.current
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
        LaunchedEffect(ctx.partnerId) {
            // owner build: location is not in the manifest, so this asks for nothing
            val missing = com.example.psbill.core.AppVariant.onlyDeclared(context,
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                .filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) launcher.launch(missing.toTypedArray())
        }
    }
}
