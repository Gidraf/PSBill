package com.example.psbill.core

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MarkunreadMailbox
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Ajiriwa Client — Navigation Registry
 *
 * The drawer is built from the modules compiled into this APK (see
 * modules.properties / [CompiledModules]) and then filtered by the partner's
 * enabled modules from the API, exactly like the web sidebar.
 */
data class NavModule(
    val key: String,
    val title: String,
    val icon: ImageVector,
    /** server module slugs that gate this item; empty = always visible. */
    val modules: List<String> = emptyList(),
    /** true for the arcade/playgate sub-feature */
    val isArcade: Boolean = false,
    /** drawer position (lower first) */
    val order: Int = 100,
)

object AppModules {

    /** Modules whose UI still lives inside MainActivity: nav entry + compile flag. */
    private val builtInNav: List<Pair<String, NavModule>> = listOf(
        "wifi" to NavModule("wifi", "WiFi Billing", Icons.Filled.Refresh, listOf("wifi", "wifi_kiosk"), order = 40),
        "arcade" to NavModule("kiosk", "Playgate Control", Icons.Filled.Star, listOf("kiosk", "gaming_kiosk"), isArcade = true, order = 60),
    )

    /** Always compiled: phone sync control + movement (core, not a module). */
    val deviceSyncNav = NavModule("device_sync", "Sync & tracking", Icons.Filled.LocationOn, order = 95)

    /** Always compiled: the phone's apps, opened (and logged) through Ajiriwa — launcher mode. */
    val appsNav = NavModule("apps", "Phone apps", Icons.Filled.Phone, order = 97)

    /** Web-parity screens (2026-12-01), always compiled, gated below by water shop / owner. */
    val todayNav = NavModule("today", "Today", Icons.Filled.Insights, order = -2)
    val boardNav = NavModule("board", "Day board", Icons.Filled.Route, order = 12)
    /** Machines, pumps, bikes + their service plans (web: Equipment); the EQUIPMENT_SERVICE alert opens it. */
    val equipmentNav = NavModule("equipment", "Equipment", Icons.Filled.Build, listOf("inventory", "orders", "delivery"), order = 16)
    /** Water -> ice -> 1 kg bags -> cooler boxes at customers (CVPAP ice.py). */
    val iceNav = NavModule("ice", "Ice & cooler boxes", Icons.Filled.AcUnit, order = 17)
    val inboxNav = NavModule("inbox", "WhatsApp", Icons.AutoMirrored.Filled.Chat, order = 32)
    /** Work email of the signed-in person, only their own (CVPAP mailbox.py). */
    val mailNav = NavModule("mail", "Mail", Icons.Filled.MarkunreadMailbox, order = 33)
    /** The shop's own website: products shown / out of stock, words, delivery fee, team (CVPAP partner_site.py). */
    val websiteNav = NavModule("website", "Website", Icons.Filled.Language, listOf("orders"), order = 21)
    val usageNav = NavModule("usage", "Usage & airtime", Icons.Filled.Bolt, order = 96)
    /** Sales report downloads: Excel / PDF / CSV (owner 2026-12-12). */
    val reportsNav = NavModule("reports", "Reports & downloads", Icons.Filled.Download, order = 13)
    val staffNav = NavModule("staff", "Staff logins", Icons.Filled.Group, order = 98)
    val billingNav = NavModule("billing", "Billing & tokens", Icons.Filled.AccountBalanceWallet, order = 99)
    val businessNav = NavModule("business", "Business settings", Icons.Filled.Tune, order = 100)
    /** Each shop / business line: its phones, attendants, SMS + calls per phone (web: Phones & Sync -> By business). */
    val businessesNav = NavModule("businesses", "Businesses", Icons.Filled.Store, order = 94)
    /** Every shop side by side (web: All shops). */
    val shopsNav = NavModule("shops", "All shops", Icons.Filled.Store, order = -1)
    val photosNav = NavModule("photos", "Logo & photos", Icons.Filled.PhotoLibrary, order = 101)
    val rolesNav = NavModule("roles", "Roles", Icons.Filled.AdminPanelSettings, order = 102)
    val setupNav = NavModule("setup", "Shop setup", Icons.Filled.Checklist, order = 103)

    /** Water-shop screens (the web's water menu): Today replaces the generic Dashboard there. */
    val waterOnlyKeys = setOf("today", "board", "setup", "ice")
    /** A water shop gets the water menu (owner 2026-12-06: Fortress opened on Arcade): only these screens, whatever
     *  other modules the account carries, and Orders / Tanks / Customers always (their modules are added). */
    val waterKeys = setOf("today", "board", "equipment", "ice", "orders", "stock", "customers", "catalogue", "sms", "inbox", "device_sync",
        "apps", "usage", "reports", "staff", "billing", "business", "businesses", "shops", "photos", "roles", "setup", "mail", "website")
    val waterModules = setOf("orders", "inventory", "customers")

    /** Screens only the owner opens (money, staff, settings); attendants never see them. */
    val ownerOnlyKeys = setOf("today", "usage", "reports", "staff", "billing", "business", "businesses", "shops", "photos", "roles", "setup", "website")

    /** Every nav item compiled into this build, in drawer order. */
    val partnerNav: List<NavModule>
        get() = (CompiledModules.features.map { it.nav } +
            builtInNav.filter { CompiledModules.has(it.first) }.map { it.second } + deviceSyncNav +
            // Phone apps = launcher mode + PhoneLock of the BUSINESS phone; never on an owner's personal phone
            (if (AppVariant.isOwner) emptyList() else listOf(appsNav)) +
            listOf(todayNav, boardNav, equipmentNav, iceNav, inboxNav, mailNav, websiteNav, usageNav, reportsNav, staffNav, billingNav, businessNav, businessesNav, shopsNav, photosNav, rolesNav, setupNav))
            .sortedBy { it.order }

    /**
     * Bottom bar: the 4 most used screens this login has, in this order; everything else goes under More.
     * Owners start on Today (water) or the Dashboard, attendants on their tanks.
     */
    fun bottomKeys(visible: List<NavModule>, attendant: Boolean, water: Boolean = false): List<String> {
        val order = if (water) {
            if (attendant) listOf("stock", "orders", "board", "customers") else listOf("today", "orders", "stock", "customers")
        } else if (attendant) listOf("stock", "orders", "board", "customers", "sms", "kiosk", "properties")
            else listOf("today", "overview", "orders", "customers", "stock", "board", "kiosk", "properties", "sms")
        val keys = visible.map { it.key }.toSet()
        return order.filter { it in keys }.take(4)
    }

    /** Super-admin drawer: everything compiled, no partner gating. */
    val adminNav: List<NavModule>
        get() = partnerNav.map { it.copy(modules = emptyList()) }

    /**
     * Filter to modules visible for this partner/role combo.
     */
    /** Drawer keys an attendant sees (owner 2026-11-26: proper privileges): the day's work, no owner screens
     *  (Dashboard, Catalogue, Marketing, Sync & tracking). "apps" shows them only the apps the owner allowed
     *  (PhoneLock), without the lock controls. The server's staff_fence is the real guard. */
    val attendantKeys = setOf("stock", "orders", "customers", "sms", "printing", "properties", "kiosk", "wifi", "apps", "board", "inbox", "equipment", "ice", "mail")

    /** [arcade] = [ArcadeGate.allowed]: without it no arcade screen is listed, whatever [allowed] holds. */
    fun partnerVisible(allowed: Set<String>, canSendSms: Boolean, arcade: Boolean, use: AppFeatures.Use = AppFeatures.now): List<NavModule> {
        val navs = partnerNav.filter { nav ->
            nav.modules.isEmpty() || nav.modules.any { m -> allowed.contains(m) }
        }
        // SMS switched off by the business: no Messages screen (AppFeatures)
        return ArcadeGate.filterNav(navs.filter { arcade || !it.isArcade }, arcade) { it.key }.filter { use.sms || it.key != "sms" }
    }

    fun iconForTitle(title: String): ImageVector = when {
        title.contains("Screen", true) || title.contains("Arcade", true) || title.contains("Playgate", true) -> Icons.Filled.Star
        title.contains("Activity", true) -> Icons.Filled.Info
        title.contains("SMS", true) -> Icons.Filled.Email
        title.contains("Catalogue", true) || title.contains("Inventory", true) -> Icons.AutoMirrored.Filled.List
        title.contains("Order", true) -> Icons.Filled.ShoppingCart
        title.contains("Customer", true) || title.contains("User", true) -> Icons.Filled.Person
        title.contains("WiFi", true) -> Icons.Filled.Refresh
        title.contains("Print", true) -> Icons.Filled.Build
        title.contains("Dashboard", true) -> Icons.Filled.Home
        title.contains("Voucher", true) -> Icons.Filled.DateRange
        title.contains("Marketing", true) -> Icons.AutoMirrored.Filled.Send
        title.contains("WhatsApp", true) -> Icons.Filled.Phone
        title.contains("Integration", true) -> Icons.Filled.Build
        else -> Icons.Filled.Home
    }
}
