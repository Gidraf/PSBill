package com.example.psbill.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.psbill.core.NavModule
import com.example.psbill.ui.components.AppCard
import com.example.psbill.ui.components.Avatar
import com.example.psbill.ui.components.ListRow
import com.example.psbill.ui.components.RowDivider
import com.example.psbill.ui.components.SectionHeader
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import com.example.psbill.ui.theme.ThemePrefs

/** The "More" hub key: every screen that is not on the bottom bar, plus theme, app settings and sign out. */
const val MORE_KEY = "more"

/**
 * App shell (2026-12-01): top bar + Material 3 bottom navigation with the 4 most used screens of this
 * login and "More". Screens opened from More get a back arrow; Android back goes More -> home.
 * Replaces the side drawer; [content] draws the selected screen (the same `when (selectedKey)` as before).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppShell(
    brandName: String,
    subtitle: String,
    items: List<NavModule>,
    bottomKeys: List<String>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    onLogout: () -> Unit,
    topBarActions: @Composable () -> Unit = {},
    /** The shops / business lines this login can switch between (More); null = only one, or not loaded yet. */
    shops: ShopsState? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val bottom = bottomKeys.mapNotNull { k -> items.firstOrNull { it.key == k } }
    val home = bottom.firstOrNull()?.key ?: items.firstOrNull()?.key ?: MORE_KEY
    val inBottom = selectedKey in bottomKeys
    val title = when (selectedKey) {
        MORE_KEY -> "More"
        "settings" -> "App settings"
        else -> items.firstOrNull { it.key == selectedKey }?.title ?: brandName
    }
    // back: a screen opened from More goes back to More, More and the other tabs go to home
    BackHandler(enabled = selectedKey != home) {
        onSelect(if (!inBottom && selectedKey != MORE_KEY) MORE_KEY else home)
    }

    Scaffold(
        containerColor = AjiriwaColors.Canvas,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (inBottom || selectedKey == MORE_KEY) Text(brandName, style = MaterialTheme.typography.bodySmall,
                            color = AjiriwaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    if (!inBottom && selectedKey != MORE_KEY) IconButton(onClick = { onSelect(MORE_KEY) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AjiriwaColors.TextPrimary)
                    } else IconButton(onClick = { onSelect(MORE_KEY) }, modifier = Modifier.padding(start = Space.sm)) {
                        // the brand letters open More (= the side menu: every screen not on the bottom bar)
                        BrandMark(brandName, size = 36.dp)
                    }
                },
                actions = { topBarActions() },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AjiriwaColors.Canvas, scrolledContainerColor = AjiriwaColors.Surface),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = AjiriwaColors.Surface, tonalElevation = 0.dp) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AjiriwaColors.OnPrimaryContainer, selectedTextColor = AjiriwaColors.TextPrimary,
                    indicatorColor = AjiriwaColors.PrimaryContainer, unselectedIconColor = AjiriwaColors.TextSecondary,
                    unselectedTextColor = AjiriwaColors.TextSecondary,
                )
                bottom.forEach { item ->
                    NavigationBarItem(
                        selected = selectedKey == item.key, onClick = { onSelect(item.key) },
                        icon = { Icon(item.icon, null) },
                        label = { Text(shortTitle(item.title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = colors,
                    )
                }
                NavigationBarItem(
                    selected = selectedKey == MORE_KEY || (!inBottom && selectedKey != MORE_KEY),
                    onClick = { onSelect(MORE_KEY) }, icon = { Icon(Icons.Filled.GridView, null) }, label = { Text("More") }, colors = colors,
                )
            }
        },
    ) { padding ->
        // a thin line while the screen loads something (shown after 400 ms, so quick calls never flash); never blocks
        val busy by com.example.psbill.core.NetActivity.busy.collectAsState()
        var showBusy by remember { mutableStateOf(false) }
        LaunchedEffect(busy > 0) {
            if (busy > 0) { kotlinx.coroutines.delay(400); showBusy = true } else showBusy = false
        }
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (showBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp).zIndex(1f), color = AjiriwaColors.Primary,
                trackColor = Color.Transparent)
            AnimatedContent(
                targetState = selectedKey,
                transitionSpec = { (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 40 }) togetherWith fadeOut(tween(90)) },
                label = "screen",
            ) { key ->
                if (key != selectedKey) Box(Modifier.fillMaxSize())
                else if (key == MORE_KEY) MoreHub(brandName, subtitle, items.filter { it.key !in bottomKeys }, onSelect, onLogout, shops)
                else content(Modifier.fillMaxSize())
            }
        }
    }
}

private fun shortTitle(t: String) = when (t) {
    "Tanks & filters" -> "Tanks"
    "Properties & Houses" -> "Houses"
    "Playgate Control" -> "Arcade"
    else -> t.substringBefore(" &").substringBefore(" (")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreHub(brandName: String, subtitle: String, items: List<NavModule>, onSelect: (String) -> Unit, onLogout: () -> Unit,
                    shops: ShopsState? = null) {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        item {
            AppCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(brandName, size = 48.dp)
                    Spacer(Modifier.width(Space.md))
                    Column(Modifier.weight(1f)) {
                        Text(brandName, style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (shops != null) Text(shops.currentName, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.Primary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                }
            }
        }
        if (shops != null) {
            item { SectionHeader("Switch shop") }
            item {
                AppCard(padding = 0.dp) {
                    shops.options.forEachIndexed { i, shop ->
                        ListRow(shop.name, leading = { Icon(Icons.Filled.Place, null, tint = AjiriwaColors.Primary) },
                            trailing = { if (shop.id == shops.current) Icon(Icons.Filled.Check, "Showing now", tint = AjiriwaColors.Primary) },
                            onClick = { shops.pick(shop.id) })
                        if (i < shops.options.size - 1) RowDivider(56.dp)
                    }
                }
            }
        }
        if (items.isNotEmpty()) {
            item { SectionHeader("Your business") }
            item {
                AppCard(padding = 0.dp) {
                    items.forEachIndexed { i, it ->
                        ListRow(it.title, leading = { Icon(it.icon, null, tint = AjiriwaColors.Primary) }, chevron = true, onClick = { onSelect(it.key) })
                        if (i < items.size - 1) RowDivider(56.dp)
                    }
                }
            }
        }
        item { SectionHeader("Look") }
        item {
            AppCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.DarkMode, null, tint = AjiriwaColors.Primary)
                    Spacer(Modifier.width(Space.md))
                    Text("Theme", style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                }
                Spacer(Modifier.height(Space.md))
                val opts = listOf("system" to "Phone", "light" to "Light", "dark" to "Dark")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    opts.forEachIndexed { i, (k, label) ->
                        SegmentedButton(selected = ThemePrefs.mode == k, onClick = { ThemePrefs.set(context, k) },
                            shape = SegmentedButtonDefaults.itemShape(i, opts.size)) { Text(label) }
                    }
                }
            }
        }
        item { SectionHeader("App") }
        item {
            AppCard(padding = 0.dp) {
                ListRow("App settings", subtitle = "Server, printer, this phone", leading = { Icon(Icons.Filled.Settings, null, tint = AjiriwaColors.Primary) },
                    chevron = true, onClick = { onSelect("settings") })
                RowDivider(56.dp)
                ListRow("Sign out", leading = { Icon(Icons.AutoMirrored.Filled.ExitToApp, null, tint = AjiriwaColors.Danger) }, onClick = onLogout)
            }
        }
    }
}


/** The business's logo (white label, BrandPrefs), else its initials in the brand colour. */
@Composable
fun BrandMark(name: String, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val logo = com.example.psbill.ui.theme.BrandPrefs.logoUrl
    if (logo.isBlank()) {
        Avatar(name, modifier, size = size)
        return
    }
    androidx.compose.foundation.layout.Box(
        modifier.size(size).clip(androidx.compose.foundation.shape.RoundedCornerShape(size / 4))
            .background(androidx.compose.ui.graphics.Color.White),
        contentAlignment = Alignment.Center,
    ) {
        coil.compose.SubcomposeAsyncImage(
            model = logo, contentDescription = name, modifier = Modifier.fillMaxSize().padding(size / 10),
            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            error = { Avatar(name, size = size) },
        )
    }
}
