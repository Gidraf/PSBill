package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.modules.stock.StockFeature
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A one-tank (DISPENSE) shop with a litre meter and no filters, like a shop that buys purified water. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class OneTankShopShots {
    @get:Rule val rule = createComposeRule()
    @Before fun setUp() {
        FRAME = "phone"; fakeServer()
        Fixtures.first("/api/v1/stock/p1/items", """{"items":[{"awaiting_meter_qty":0,"business_unit_id":null,"can_split":false,"category":"water","flags":[],"has_ready_tank":false,"id":"w1","is_active":true,"kind":"BULK","last_meter_at":"2026-12-07T09:06:01.758271+00:00","last_meter_reading":27,"meter_decimals":null,"meter_design":null,"meter_enabled":true,"meter_factor":1,"meter_mode":"DISPENSE","meter_number":null,"meter_rollover":null,"meter_unit":"L","name":"Water","ready_label":"Pumped to customers","ready_pct":null,"ready_qty":0,"status":"OK","storage_capacity":10000,"storage_label":"Purified water tank","storage_min":2000,"storage_pct":100,"storage_qty":10000,"transfer_label":"Pump to customers","unit":"L","unit_cost":1,"value":10000},{"business_unit_id":null,"can_split":true,"category":"packed","flags":[],"id":"b1","kind":"COUNTED","name":"500ml bottled Water (packed)","storage_qty":0,"ready_qty":60,"storage_label":"Store","ready_label":"Shelf (selling stock)","transfer_label":"Move to shelf","unit":"pcs","status":"OK","value":0},{"business_unit_id":null,"can_split":false,"flags":[],"id":"b2","kind":"COUNTED","name":"Bottles","storage_qty":2,"ready_qty":0,"storage_label":"Store","ready_label":"Shelf (selling stock)","transfer_label":"Move to shelf","unit":"pcs","status":"OK","value":0}],"summary":{"items":3,"attention":0,"stock_value":10000}}""")
        Fixtures.first("/api/v1/stock/p1/daily-check", """{"blocking":false,"can_skip":false,"close_time":"19:00","day":"2026-12-07","meter_every_hours":24,"meters":[{"decimals":null,"design":null,"done":true,"due":false,"every_hours":24,"factor":1,"item_id":"w1","last_at":"2026-12-07T09:06:01+00:00","last_reading":27,"litres":0,"meter_number":null,"meter_unit":"L","mode":"DISPENSE","name":"Water","next_due":"2026-12-08T09:06:01+00:00","photo":null,"reading":27,"rollover":null,"unit":"L"}],"photo_mode":"ask","required":true}""")
        Fixtures.first("/api/v1/stock/p1/bundles", """{"bundles":[]}""")
        Fixtures.first("/api/v1/business-units/p1", """{"can_edit":true,"items":[{"id":"u1","name":"Maji Demo Water","kind":"water","is_active":true,"is_branch":false}]}""")
        Fixtures.first("/api/v1/water-board/p1/filters", """{"no_filters":true,"started":false,"message":"No filters"}""")
    }
    @Test fun tanks() = rule.shots({ StockFeature.Content(ctx()) }) {
        snap("90-onetank-tanks"); tap("Activity"); snap("91-onetank-activity")
    }
}
