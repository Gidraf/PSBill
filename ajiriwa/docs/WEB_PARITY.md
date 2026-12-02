# Ajiriwa app ↔ web dashboard parity (2026-12-02)

What a water / shop business has on the web (`material-kit-react`, `waterNavItems` + partner menu) and where it
lives in the app. "Owner" = `staff_role != attendant` (or admin); the server's `staff_fence` is the real guard,
the app only hides what a login cannot use.

## Navigation

Bottom bar = the 4 most used screens of this login + **More** (`AppModules.bottomKeys`):

| Login | Bottom bar |
|---|---|
| Owner, water shop | Today · Orders · Customers · Tanks · More |
| Owner, other shop | Dashboard · Orders · Customers · Tanks · More |
| Attendant | Tanks · Orders · Day board · Customers · More |

More = every other screen this login has, theme (phone / light / dark), App settings, Sign out. Screens opened
from More get a back arrow; Android back goes screen → More → home. The side drawer is gone (`AppScaffold.kt` is
no longer used; `AppShell.kt` replaces it).

## Web page → app

| Web page | API | App | Who | State |
|---|---|---|---|---|
| Today (glance: sales vs forecast, tanks, filters, meter, buyers, deliveries, alerts, customers, prediction) | `GET /water-board/<pid>/home` | **Today** (`ui/screens/TodayScreen.kt`) | owner, water | NEW |
| Today → trends (money, litres, buyers) | `GET /water-board/<pid>/trends` | Today → "Last N days" chart | owner | NEW (fixed 14 days; no range picker yet) |
| Today → Tanks & filters tab | `/stock/<pid>/items`, `/water-board/<pid>/filters` | **Tanks** (stock module) | all | existed |
| Today → Daily check | `/stock/<pid>/daily-check` | Daily check gate + Tanks | all | existed |
| Today → My deliveries | `/water-board/<pid>/my-deliveries` | Day board → My deliveries (also Orders) | all | NEW tab |
| Today → Customers (plan / late / quiet, Bought / Not home / Skip) | `GET /water-board/<pid>`, `POST|DELETE …/marks` | Day board → Customers (tap a person: call, mark) | all | NEW (no un-mark yet) |
| Today → Routes (map) | board `route` + `map` | Day board → Routes: route drawn to scale (no map tiles), trips, stops, tips | all | NEW (no Google map) |
| Today → Sales | board `sales` | Day board → Sales | all | NEW |
| Today → Week | `GET /water-board/<pid>/week` | Day board → Week | all | NEW |
| Today → Predictions | board `learning`, `/progress`, `/misses` | Day board → Predictions | owner | NEW (no learning re-run, auto-updates card, status stats) |
| Today → SMS & calls | board `calls` | Day board → Calls; SMS stays in SMS Engine | all | NEW |
| Today → Meter readings | `GET /stock/<pid>/meter-readings[/<id>]` | Day board → Meter readings (+ detail sheet) | owner | NEW |
| Orders (list, create, status, cash sale, feedback, on my way) | `/shop/orders…` | Orders module | all | existed (kept as is) |
| Deliveries | `/delivery/…` | Orders → My deliveries | all | partial: no delivery agents/analytics page |
| Customers (list, profile edit) | `/customers/<pid>/profiles` | Customers module | all | existed; customer insight / trends (`…/customers/<cid>/insight`) NOT yet |
| Tanks & stock (items, movements, report) | `/stock/<pid>/…` | Tanks module | all (report owner) | existed |
| Prices & products | `/products…` | Catalogue module | owner edits | existed |
| WhatsApp Inbox | `/whatsapp/<pid>/inbox…` | **WhatsApp** (list, filters, search, thread, reply, pause / resume bot) | all | NEW (no file sending, no replay) |
| Phones & sync | `/mobile/<pid>/…` | Sync & tracking | owner | existed |
| Phones → Tokens, airtime & usage | `GET /mobile/<pid>/usage` | **Usage & airtime** | owner | NEW |
| SMS | phone gateway | SMS Engine | all | existed |
| Settings (hub) | `GET|PUT /business-config/<pid>` | **Business settings** (schema-driven: switches, numbers, text, templates, times, choices; lists/services read-only) | owner | NEW |
| Settings → logo & photos | `/settings/images` | — | owner | NOT yet |
| Billing | `/billing/wallet`, `/billing/invoices`, `/billing/topup` | **Billing & tokens** (balance, invoices, token use, M-Pesa top-up) | owner | NEW (no pay-invoice-with-tokens) |
| Staff logins | `/partner-setup/<pid>/water/staff` | **Staff logins** (list, invite + WhatsApp link) | owner | NEW (water staff API; roles editor stays on the web) |
| Water setup wizard / onboarding | `/partner-setup/<pid>/water…` | — | owner | NOT yet (web only) |
| Notification centre / toasts | `/water-board/<pid>/events` | Things-to-do bar + staff alert notifications | all | existed (no live toasts) |
| Repeat customers, marketing, cards, CV, properties… | various | Marketing / Properties modules where compiled | — | unchanged |

## Design system (`ui/theme/AjiriwaTheme.kt`, `ui/components/Kit.kt`)

- "Tide" palette in light and dark (deep ocean blue = brand/actions, teal = water, emerald/amber/red only for
  good/attention/wrong). `AjiriwaColors` is backed by snapshot state, so every existing screen follows the theme.
  Theme choice (phone / light / dark) in More, stored in prefs `AjiriwaUi`.
- Typography scale with tabular figures (`Num`), spacing `Space` (4-pt), corners `Radius`.
- Components: `AppCard`, `KpiCard`/`KpiRow`, `ListRow`, `Avatar`, `Tag`, `KeyValue`, `Banner`, `ChipTabs`,
  `SectionHeader`, `ProgressLine`, `TankGauge`, `Ring`, `BarChart`, `LineChart`, `SkeletonScreen`, `ErrorState`,
  `OfflineNote`, `RefreshBox` (pull to refresh), `ResourceList`, `PrimaryButton`; formatting in `Fmt`.
- Data: `core/Api.kt` (`Api`, `rememberResource`): cached last answer per screen on the phone (offline-friendly),
  the server's own error words, cache cleared on sign-out.
- Sign-in screen redrawn on the theme. Old hard-coded colours remain inside the arcade (Playgate) screens and
  coloured buttons of Orders / SMS Engine; they paint their own backgrounds, so they stay readable in light mode.

## Still to do

1. Customer insight on the customer page (trend, learned house, profile, next visit).
2. Google map for Routes (needs a Maps key in the app) — the scale drawing is the stand-in.
3. Trends date range for owners, un-mark a customer, learning re-run, auto-updates + Status stats cards.
4. WhatsApp: send a photo/file, replay the last burst.
5. Logo & photos, water setup wizard, roles editor.
6. Walk through on a real phone / emulator (sign in, Today, order → delivered, meter check, cash sale): this
   Mac has no emulator image, so only build + unit tests ran.
