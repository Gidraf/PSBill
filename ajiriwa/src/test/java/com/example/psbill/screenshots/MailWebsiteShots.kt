package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.core.MailApi
import com.example.psbill.ui.screens.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Work email and the shop's website in the app, with made-up data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class MailWebsiteShots {
    @get:Rule val rule = createComposeRule()

    private val open = """{"address": "grace@majisafi.example", "open": true, "name": "Grace", "senders": ["care@majisafi.example"], "can_type_address": false, "domains": [], "reason": null}"""

    @Before fun setUp() {
        FRAME = "phone"; fakeServer()
        Fixtures.get("/api/v1/mail/folders", """{"address": "grace@majisafi.example", "folders": [{"id": "INBOX", "name": "Inbox", "role": "inbox", "unread": 2}, {"id": "Sent", "name": "Sent", "role": "sent", "unread": 0}, {"id": "Trash", "name": "Bin", "role": "trash", "unread": 0}]}""")
        Fixtures.get("/api/v1/mail/list", """{"total": 2, "next": 4, "mails": [{"uid": 9, "from": {"name": "Hotel Jamii", "email": "orders@jamii.example"}, "to": [], "subject": "40 bottles for Friday", "date": "2027-01-02T08:10:00+03:00", "seen": false, "answered": false, "files": true}, {"uid": 8, "from": {"name": "", "email": "peter@example.com"}, "to": [], "subject": "Asante", "date": "2027-01-01T08:10:00+03:00", "seen": true, "answered": true, "files": false}]}""")
        Fixtures.get("/api/v1/mail/read", """{"uid": 9, "folder": "INBOX", "subject": "40 bottles for Friday", "date": "2027-01-02T08:10:00+03:00", "from": {"name": "Hotel Jamii", "email": "orders@jamii.example"}, "to": [{"name": "Care", "email": "care@majisafi.example"}], "cc": [], "reply_to": [{"name": "Hotel Jamii", "email": "orders@jamii.example"}], "reply_all_cc": [{"name": "", "email": "chef@jamii.example"}], "html": null, "text": "Hello, can you bring 40 bottles on Friday morning?", "pictures_hidden": 2, "files": [{"n": 0, "name": "order.pdf", "type": "application/pdf", "size": 48000}]}""")
        Fixtures.get("/api/v1/website/p1", """{"enabled": false, "design": "photo", "headline": "Clean water, delivered", "about": "", "faqs": [{"q": "Do you sell dispensers?", "a": "Yes, ask us."}], "documents": [{"id": "d1", "title": "Water permit 2027"}], "designs": {"clean": "Clean"}, "url": "https://www.majisafi.example", "preview": "https://api.example.test/site/x/"}""")
        Fixtures.get("/api/v1/sale-flags/p1", """{"items": [{"id": "1", "name": "20L refill", "price": 100, "bundle": false, "website": true, "out_of_stock": false, "out_because": null, "note": null}, {"id": "2", "name": "20L empty bottle", "price": 300, "bundle": false, "website": true, "out_of_stock": true, "out_because": null, "note": null}, {"id": "3", "name": "20L bottled water", "price": 390, "bundle": true, "website": true, "out_of_stock": false, "out_because": "20L empty bottle is out of stock", "note": null}]}""")
        Fixtures.get("/api/v1/staff-accounts/p1", """{"domain": "majisafi.example", "stage": "READY", "people": [{"id": "u1", "name": "Grace Wanjiku", "login": "grace@majisafi.example", "mailbox": "grace@majisafi.example", "role": "owner", "status": "ACTIVE"}, {"id": "u2", "name": "Mike Otieno", "login": "mike@example.com", "mailbox": null, "role": "delivery", "status": "ACTIVE"}], "roles": [], "addresses": []}""")
        Fixtures.get("/api/v1/staff-accounts/p1/photos", """{"photos": [{"user_id": "u1", "has_photo": true, "visible": true, "agreed": true, "hidden_by_self": false}]}""")
        Fixtures.get("/api/v1/mail-reports/p1", """{"weekly_enabled": true, "weekday": 0, "hour": 7, "emails": ["boss@example.com"], "user_ids": ["u1"], "from_address": "reports@majisafi.example", "attach_sales": true, "senders": ["reports@majisafi.example"], "recipients": ["boss@example.com", "grace@majisafi.example"], "people": [{"id": "u1", "name": "Grace Wanjiku", "email": "grace@majisafi.example", "role": "owner"}]}""")
    }

    @Test fun mail() {
        Fixtures.first("/api/v1/mail/me", open)
        rule.shots({ MailScreen(ctx()) }) {
            snap("60-mail-inbox")
            tap("Hotel Jamii"); snap("61-mail-read")
            tap("Reply all"); snap("62-mail-reply")
        }
    }

    @Test fun signIn() {
        Fixtures.first("/api/v1/mail/me", """{"address": "grace@majisafi.example", "open": false, "name": "Grace", "senders": [], "can_type_address": false, "domains": [], "reason": null}""")
        rule.shoot("63-mail-open") { MailScreen(ctx()) }
    }

    @Test fun website() = rule.shots({ WebsiteScreen(ctx()) }) {
        snap("64-website-products")
        tap("Look and words"); snap("65-website-looks")
        tap("Delivery"); snap("66-website-delivery")
        tap("Team"); snap("67-website-team")
    }

    @Test fun report() = rule.shots({ ReportsScreen(ctx()) }) { tap("By email"); snap("68-report-email") }

    @Test fun nameOfAFileStaysInItsFolder() {
        assertEquals("passwd", MailApi.safeName("../../passwd").trimStart('.', '-'))
        assertFalse(MailApi.safeName("../../x/y").contains("/"))
        assertEquals("file", MailApi.safeName("..."))
    }
}
