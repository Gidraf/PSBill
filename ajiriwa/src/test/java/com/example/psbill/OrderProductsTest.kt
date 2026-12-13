package com.example.psbill

import com.example.psbill.ui.screens.currentQty
import com.example.psbill.ui.screens.isNeedsProducts
import com.example.psbill.ui.screens.orderBalance
import com.example.psbill.ui.screens.paidLine
import com.example.psbill.ui.screens.pickerProducts
import com.example.psbill.ui.screens.predictedQty
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Products before Delivered / Mark as paid (server 409 NEEDS_PRODUCTS), pure parts. */
@RunWith(RobolectricTestRunner::class)   // org.json is Android's
@Config(sdk = [34])
class OrderProductsTest {
    @Test fun catalogueListsProductsAndBundlesNotDeletedOrHouses() {
        val list = pickerProducts("""{"data": [
            {"id": "b1", "name": "Family pack", "price": 250, "is_bundle": true},
            {"id": "p2", "name": "20L refill", "price": "100"},
            {"id": "p3", "name": "Old", "price": 50, "is_deleted": true},
            {"id": "h1", "name": "Bedsitter", "price": 6000, "vertical_type": "HOUSING"},
            {"id": "p4", "name": "5L bottle", "selling_price": 80}]}""")
        assertEquals(listOf("20L refill", "5L bottle", "Family pack"), list.map { it.name })
        assertEquals(80.0, list[1].price, 0.0)
        assertTrue(list[2].bundle)
        assertTrue(pickerProducts("not json").isEmpty())
    }

    @Test fun bestGuessFillsThePicker() {
        val body = JSONObject("""{"code": "NEEDS_PRODUCTS", "candidates": [
            {"lines": [{"product_id": "p2", "quantity": 3}], "label": "Their usual"},
            {"lines": [{"product_id": "p4", "quantity": 1}]}]}""")
        assertEquals(mapOf("p2" to 3), predictedQty(body))
        assertTrue(predictedQty(JSONObject("{}")).isEmpty())
        assertTrue(predictedQty(null).isEmpty())
    }

    @Test fun only409NeedsProductsOpensThePicker() {
        assertTrue(isNeedsProducts(409, """{"code": "NEEDS_PRODUCTS"}"""))
        assertFalse(isNeedsProducts(409, """{"code": "STOCK_TOO_LOW"}"""))
        assertFalse(isNeedsProducts(400, """{"code": "NEEDS_PRODUCTS"}"""))
        assertFalse(isNeedsProducts(409, "<html>"))
    }

    @Test fun totalAgainstWhatTheyPaid() {
        assertEquals("KSh 300 - matches what they paid", paidLine(300.0, 300.0, true))
        assertEquals("KSh 320 - KSh 20 more than paid", paidLine(320.0, 300.0, true))
        assertEquals("Paid KSh 300", paidLine(0.0, 300.0, false))
    }

    @Test fun balanceUsesWhatIsAlreadyPaid() {
        assertEquals(200.0, orderBalance(JSONObject("""{"amount": "300", "order_metadata": {"paid_total": 100}}""")), 0.0)
        assertEquals(0.0, orderBalance(JSONObject("""{"amount": "300", "transactionResponse": {"total_paid": 300}}""")), 0.0)
        assertEquals(300.0, orderBalance(JSONObject("""{"amount": "300"}""")), 0.0)
    }

    @Test fun newCatalogueEntriesFromTheOrder() {
        val fams = com.example.psbill.ui.screens.familiesOf("""{"data": [{"id": "f2", "name": "water"},
            {"id": "b1", "name": "Pack", "is_combination": true}, {"id": "f1", "name": "Gas"}]}""")
        assertEquals(listOf("f1" to "Gas", "f2" to "water"), fams)
        assertEquals(listOf("save" to "Save", "paid" to "Save and mark paid", "delivered" to "Save and mark delivered"),
            com.example.psbill.ui.screens.SAVE_CHOICES)
        assertTrue(com.example.psbill.ui.screens.catalogueError("{}", 403).startsWith("Only the owner"))
        assertEquals("A product with the same name already exists", com.example.psbill.ui.screens.catalogueError(
            """{"errors": {"name": ["A product with the same name already exists"]}}""", 400))
    }

    @Test fun bundleLinesFoldBack() {
        val items = JSONArray("""[{"product_id": "a", "quantity": 2},
            {"product_id": "x", "bundle_id": "b1", "bundle_line": "1", "bundle_qty": 1},
            {"product_id": "y", "bundle_id": "b1", "bundle_line": "1", "bundle_qty": 1}]""")
        assertEquals(mapOf("a" to 2, "b1" to 1), currentQty(items))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TanksSwitchTest {
    @Test fun onlyWaterTanksGetTheSwitch() {
        assertTrue(com.example.psbill.modules.stock.isWaterTank(JSONObject("""{"kind": "BULK", "category": "water", "unit": "L"}""")))
        assertTrue(com.example.psbill.modules.stock.isWaterTank(JSONObject("""{"kind": "BULK", "unit": "L"}""")))
        assertFalse(com.example.psbill.modules.stock.isWaterTank(JSONObject("""{"kind": "BULK", "category": "gas", "unit": "kg"}""")))
        assertFalse(com.example.psbill.modules.stock.isWaterTank(JSONObject("""{"kind": "UNIT", "unit": "pcs"}""")))
    }

    @Test fun autoMpesaOrdersStayMpesa() {
        val f = { o: JSONObject -> com.example.psbill.ui.screens.autoMpesaCode(o) }
        assertEquals("UKJM82I95Q", f(JSONObject().put("auto_mpesa_code", "UKJM82I95Q")))
        assertEquals("UKJM82I95Q", f(JSONObject().put("transactionId", "UKJM82I95Q")
            .put("order_metadata", JSONObject().put("source", "mpesa"))))
        assertEquals("SLK9Z8Y7X6", f(JSONObject().put("order_metadata", JSONObject().put("payments",
            JSONArray().put(JSONObject().put("txid", "SLK9Z8Y7X6").put("channel", "mpesa").put("matched_by", "auto"))))))
        // cash, or a code staff typed by hand: not locked
        assertEquals(null, f(JSONObject().put("transactionId", "CASH-AB12CD34").put("order_metadata", JSONObject())))
        assertEquals(null, f(JSONObject().put("order_metadata", JSONObject().put("payments",
            JSONArray().put(JSONObject().put("txid", "QWE1234567").put("matched_by", "staff payment"))))))
    }
}
