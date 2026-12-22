# Transactions: customer overview, explorer and export

Design for issue #107 (epic #103). Source of truth: [SPEC §7](../../specs/SPEC.md#7-frontend), [§11](../../specs/SPEC.md#11-transactions), [ADR-006](../adr/006-customers-and-ownership.md), [ADR-007](../adr/007-transaction-lifecycle.md), [ADR-008](../adr/008-search-and-filtering.md), [ADR-009](../adr/009-exports.md). Visual tokens: [tokens.md](tokens.md), including the **Transactions derived tokens** section. Shared rules from [components.md](components.md) apply (focus ring, labels, live regions, no text on `border`).

The transaction detail drawer, dispute flow, dispute tracker and should-have hooks are in [transaction-details-and-disputes.md](transaction-details-and-disputes.md).

This is a design document only: it specifies behaviour, layout, states, copy and accessibility. It contains no implementation code.

## 1. Scope and routes

| Surface | Route | Spec |
|---|---|---|
| Customer overview | `/customers/:customerId` | §7, §11.5 `GET /customers/{id}` |
| Transaction explorer | `/customers/:customerId/transactions?…filters` | §7, §11.3 |
| Detail drawer | explorer route + `&tx=:transactionId` (proposed, see §10) | §7, §11.1 |
| Export menu | explorer header | §11.6, ADR-009 |
| Disputes list | `/customers/:customerId/disputes` | §7, §11.4 |
| Dispute detail | `/customers/:customerId/disputes/:disputeId` (proposed, see §10) | §11.5 |

Breakpoints follow components.md. **Mobile** is 375px (single column). **Desktop** is ≥ 1024px. From 768–1023px, the explorer keeps the mobile filter sheet but shows a condensed table (§4.5).

## 2. Money, dates and identifiers

### 2.1 Money (from integer cents)

- The client converts each API money value to **integer cents once, at the response edge**, by parsing its decimal text rather than multiplying a float. From then on, all display, sums and comparisons use integer cents. The API still sends JSON numbers (SPEC §12.9 gap), so this conversion is the only place a decimal is handled.
- Format: currency symbol, thousands grouping, exactly two decimals, `en-US` locale for USD. Example: `123456` cents becomes `$1,234.56`.
- **Signed amounts** (lists, drawer): credits `+$2,000.00`, debits `−$12.50` using U+2212 MINUS SIGN. The sign is never the only cue. The row also has a type label, and screen-reader text reads "Credit" or "Debit" (§6.3).
- **Balances**: unsigned unless negative (negative cannot occur under §6 rule 2, but render `−$x` if received).
- Typeface: JetBrains Mono, tabular numerals, right-aligned in tables.
- **Totals** (overview total position): sum the integer cents of every account. Never sum display strings or floats.
- **Amount inputs** (filters): accept `^\d+(\.\d{1,2})?$` and a value > 0, using the same rule as TransactionForm. Convert to cents for validation and comparison, then send as a two-decimal string generated from cents. Do not accept negative values: filters apply to the amount's magnitude (ADR-008).

### 2.2 Dates and times

- Display in the browser's time zone with the zone abbreviation on detail views. List: `Dec 21` (same year) or `Dec 21, 2025`. Row secondary text: `10:42 PM`. Drawer: `Dec 21, 2026, 10:42 PM EST`.
- Explorer rows use `createdAt` (§11.1: "transaction date shown to users"). The drawer also shows `authorizedAt` and `postedAt` when present.
- **Date filter conversion:** the UI shows inclusive calendar dates ("From Dec 1 to Dec 21"). The URL and API use `from = start of From date (local midnight, ISO-8601 with offset)` and `to = start of the day *after* To date` (exclusive, ADR-008). A one-day range is valid (`from < to`).

### 2.3 Identifiers

- Account: nickname plus masked ID `••••1234`, where `1234` is the last four characters of the UUID's final group (same as ADR-009). JetBrains Mono. A separate Copy button copies the full UUID; the account ID is not a secret (components.md).
- Transaction reference `BX-7K2M9QX4TD` and dispute reference `DP-…`: JetBrains Mono, always shown in full, with a Copy button in the drawer and receipt.
- Card: `Card ••••4821` from `cardLast4`. Never more digits.

## 3. Customer overview

### 3.1 Content

1. Page heading: customer name (h1). Secondary text: email in `muted`.
2. **Total position card** (vault panel, `radius-xl`):
   - "Total balance": sum of `balance` cents across accounts. Inter 800, 40px desktop / 32px mobile, tabular. One balance shimmer on first successful load (tokens.md `balance-shimmer`).
   - "Available": sum of `availableBalance` cents, 16px.
   - "On hold": total balance minus total available, in cents. Shown only when greater than zero, with the hint "Pending card payments reduce your available balance."
   - "Across 3 accounts" in `muted`.
3. **Accounts list** (`<ul>`, one AccountCard per account; reuses the components.md AccountCard):
   - Nickname (h3), masked ID with Copy, balance (JetBrains Mono 24px), "Available $x" (muted label, mono value).
   - Two links: "View transactions" (explorer with `account_id=<id>`) and "Open dashboard" (existing Dashboard). Separate links, not a whole-card link, because a card containing two actions must not be one link.
4. "Open account" button (secondary, accent outline). It opens the existing Create Account modal pattern, retitled "Open account", with Name only and an optional Initial deposit. It posts `POST /customers/{id}/accounts`.
5. **Recent activity**: the 5 newest transactions across accounts (explorer query `limit=5`), in the same row component as the explorer list, plus the link "View all transactions".
6. **Disputes shortcut**: the link "Disputes". When any dispute is open, it adds the text "(1 open)", counted from the disputes list response.
7. **Should-have slot** (hidden until TX-12): "Recurring payments" card below Recent activity. See the details doc §6.3.

### 3.2 Wireframes

```text
MOBILE — 375px                          DESKTOP — 1024px+
+--------------------------------+      +-----------------------------------------------------------+
| Bank in a Box        [Theme]   |      | Bank in a Box   Overview  Transactions  Disputes  [Theme] |
| Overview Transactions Disputes |      |                                                           |
|                                |      | Ada Lovelace                              [Open account]  |
| Ada Lovelace                   |      | ada@example.com                                           |
| ada@example.com                |      | +-------------------------------------------------------+ |
| +----------------------------+ |      | | Total balance                       Available          | |
| | Total balance              | |      | | $12,480.25                          $12,350.25         | |
| | $12,480.25                 | |      | | Across 3 accounts                   On hold $130.00    | |
| | Available $12,350.25       | |      | +-------------------------------------------------------+ |
| | On hold $130.00            | |      | Accounts                                                  |
| | Across 3 accounts          | |      | +-----------------+ +-----------------+ +-----------------+ |
| +----------------------------+ |      | | Everyday        | | Savings         | | Travel          | |
| Accounts                       |      | | ••••9f3a [Copy] | | ••••02bc [Copy] | | ••••77d1 [Copy] | |
| +----------------------------+ |      | | $2,480.25       | | $9,800.00       | | $200.00         | |
| | Everyday     ••••9f3a [Copy]| |     | | Avail $2,350.25 | | Avail $9,800.00 | | Avail $200.00   | |
| | $2,480.25                  | |      | | View transactions| | View transactions| | View transactions| |
| | Available $2,350.25        | |      | | Open dashboard  | | Open dashboard  | | Open dashboard  | |
| | View transactions          | |      | +-----------------+ +-----------------+ +-----------------+ |
| | Open dashboard             | |      | +--------------------------------+ +--------------------+ |
| +----------------------------+ |      | | Recent activity                | | Disputes (1 open)  | |
| | Savings ...                | |      | | rows ×5                        | | [Recurring — TX-12]| |
| +----------------------------+ |      | | View all transactions          | |  hidden until built| |
| [ Open account               ] |      | +--------------------------------+ +--------------------+ |
| Recent activity (5 rows)       |      +-----------------------------------------------------------+
| View all transactions          |
| Disputes (1 open)              |
+--------------------------------+
```

Desktop account cards use a 3-column grid (`auto-fill, minmax(280px, 1fr)`). Mobile uses one column. Focus order: header nav → Theme → h1 → Open account → total card (not focusable; read in order) → each account card's Copy, View transactions, Open dashboard → Recent activity rows → View all transactions → Disputes.

### 3.3 States

| State | Treatment |
|---|---|
| Default | As above. |
| Hover | Links underline; card border stays `border` and gains `control-outline` (non-text 5.28:1). No content shift. |
| Focus | 2px `accent` ring, 2px offset, on each link/button. Cards themselves are not focusable. |
| Loading | Skeleton blocks (static, `skeleton` token) at final sizes for the total card and 2 account cards. A polite status announces "Loading accounts" once. No shimmer on skeletons; the balance shimmer runs only when real data first appears. |
| Pending (refetch after a mutation or Open account) | Keep the last values. Static "Refreshing…" in `muted` next to "Total balance". `aria-busy="true"` on the total card. |
| Empty (customer has 0 accounts) | Total card shows "No accounts yet" (no `$0.00`, which would read as a fabricated balance). Primary "Open account" button. Recent activity hidden. |
| Empty activity | "No transactions yet". Link to the first account's dashboard to make a deposit. |
| Error `CUSTOMER_NOT_FOUND` | Full-page message: "We couldn't find this customer. Check the link or start from Home." Link "Go to Home". No account data. |
| Error (network / 500) | Inline alert in the total card position: "Balances couldn't be loaded." with a Retry button. No zero balances are shown (§12.7.4). Announced assertively once. |

## 4. Transaction explorer

### 4.1 Anatomy (desktop ≥ 1024px)

```text
+----------------------------------------------------------------------------------------------+
| Bank in a Box   Overview  [Transactions]  Disputes                                  [Theme] |
| [Skip to results]  (visible on focus)                                                        |
| Transactions                                                       Updated 10:42 PM          |
| [Q Search merchant, note, reference or exact amount............................] [Search]     |
+------------------------------+---------------------------------------------------------------+
| FILTERS            [Reset]   | Status: Pending [x]  Account: Everyday [x]  $10–$200 [x]     |
|                              | [Clear all filters]                                           |
| Date                         |---------------------------------------------------------------|
| (•) Any time                 | Showing 1–20 of 248     Sort [Newest first v]   [Export v]   |
| ( ) Last 7 days              |---------------------------------------------------------------|
| ( ) Last 30 days             | Date    Description             Account   Category Status  Amount     Balance after |
| ( ) This month               |---------------------------------------------------------------|
| ( ) Custom                   | Dec 21  Corner Grocer           Everyday  Groceries PENDING −$42.10   —            |
|   From [__/__/____]          | 10:42PM BX-7K2M9QX4TD · Card ••4821 ••9f3a              (dashed outline)            |
|   To   [__/__/____]          |---------------------------------------------------------------|
|                              | Dec 21  Salary · Deposit        Everyday  Income    Posted  +$2,000.00 $2,522.35    |
| Amount (USD)                 |---------------------------------------------------------------|
|   Min [______] Max [______]  | Dec 20  Skyline Air             Travel    Travel    Declined ~$310.00~ —            |
|                              |         Not charged                                    (muted row)                  |
| Account                      |---------------------------------------------------------------|
| [x] Everyday ••••9f3a        | Dec 19  Streamly                Everyday  Entertain Reversed −$15.99  $522.35        |
| [ ] Savings  ••••02bc        |         Reversed by BX-Q2… ↺                                                        |
| [ ] Travel   ••••77d1        |---------------------------------------------------------------|
|                              | ...                                                           |
| Category        (2)          |---------------------------------------------------------------|
| [x] Groceries [ ] Dining ... | [< Previous]  1  2  3 … 13  [Next >]        Rows per page [20v]|
| Show all 15 categories       |                                                               |
| Type  [ ] Deposit ...        |                                                               |
| Status [x] Pending [ ] Posted|                                                               |
|        [ ] Declined ...      |                                                               |
+------------------------------+---------------------------------------------------------------+
```

The filter panel is a 288px left column, sticky below the header and independently scrollable. The results column fills the rest. The drawer (details doc) overlays from the right.

### 4.2 Anatomy (mobile 375px)

```text
+--------------------------------+   FILTER SHEET (full screen dialog)
| Bank in a Box        [Theme]   |   +--------------------------------+
| Overview [Transactions] Disp.  |   | Filters                    [X] |
| Transactions                   |   |--------------------------------|
| Updated 10:42 PM               |   | Date      (•) Any time  ...    |
| [Q Search...............] [Go] |   | Amount    Min [___] Max [___]  |
| [Filters (3)]  [Sort v] [Exp v]|   | Account   [x] Everyday ...     |
| Pending [x] Everyday [x]       |   | Category  [x] Groceries ...    |
| $10–$200 [x]  Clear all        |   | Type      [ ] Deposit ...      |
| Showing 1–20 of 248            |   | Status    [x] Pending ...      |
|--------------------------------|   |--------------------------------|
| DEC 21                         |   | [Reset]      [Show 248 results]|
| +----------------------------+ |   +--------------------------------+
| | Corner Grocer       −$42.10| |
| | Pending · Everyday         | |   (Sticky footer. "Show N results"
| | Groceries · 10:42 PM       | |    shows the live count once it
| +- - - - - - - - - - - - - - + |    loads, otherwise "Show results".)
| | Salary · Deposit  +$2,000.00| |
| | Posted · Everyday          | |
| | Balance after $2,522.35    | |
| +----------------------------+ |
| DEC 20                         |
| | Skyline Air       ~$310.00~| |
| | Declined · Not charged     | |
| ...                            |
| [< Prev]  Page 1 of 13 [Next >]|
+--------------------------------+
```

On mobile, rows are a list grouped by date (`<h3>` day headings). Each row is a non-interactive `<li>` container. Inside it, a full-width button (merchant/description, amount, status) opens the drawer, and for Reversed/Reversal rows the reversal reference link (§4.7) is a **sibling** of that button, not nested inside it. Tab order: drawer button, then the reversal link when present. The running balance appears as a third line ("Balance after $x") only for Posted/Reversed rows. Pending rows show no running-balance line at all.

### 4.3 Search

- Labelled field "Search transactions" with the visible hint "Merchant, description, note, reference, or an exact amount like 42.10" (`muted`).
- 1–100 characters after trimming, then applied to `q`. It searches when you press Enter or the Search button, and also 400ms after you stop typing once 3 or more characters are entered. Clearing the field removes `q` immediately. The input has a clear button (×), labelled "Clear search".
- An input over 100 characters triggers the inline error "Search can be up to 100 characters." and no request is sent.
- An active `q` also appears as a chip: `Search: "grocer"`.

### 4.4 Filter panel

All filters write to the URL query string (§7) using the API parameter names, so `?status=PENDING&account_id=…` reproduces the view. Changing any filter resets `page` to 1. Unknown or invalid URL values are dropped on load, and a polite message says: "Some filters in the link weren't valid and were removed."

| Group | Control | URL / API | Validation & copy |
|---|---|---|---|
| Date | Radio group: Any time, Last 7 days, Last 30 days, This month, Last 3 months, Custom. Custom reveals labelled From and To date inputs. | `from`, `to` (§2.2) | From must be on or before To. If not: "From must be on or before To." on the To field. Future dates are allowed but pointless; no error. |
| Amount (USD) | Min and Max text inputs, `inputmode="decimal"`, JetBrains Mono, "$" prefix as a visual adornment. | `min_amount`, `max_amount` | Each: "Enter an amount greater than 0 with up to 2 decimals." Min > Max: "Min must be less than or equal to Max." (on Max). Hint: "Matches the amount regardless of credit or debit." |
| Account | Checkbox group, one per account: nickname plus `••••1234`. | `account_id` (repeatable) | None checked means all accounts. The legend says "Account (all)" when none are checked. |
| Category | Checkbox group of the 15 §11.1 categories, showing the first 6 (by frequency is not available; use the §11.1 order) plus a "Show all 15 categories" disclosure button (`aria-expanded`). | `category` (repeatable) | Labels in §4.7. Reserved TX-08 subgroup "Your categories" → `custom_category_id` (details doc §6.1). |
| Type | Checkbox group of the 8 types. | `type` | Labels in §4.7. |
| Status | Checkbox group: Pending, Posted, Declined, Canceled, Reversed. | `status` | Hint under Posted: "Booked and not reversed." |
| Sort | Select in the results header (not the panel): Newest first, Oldest first, Largest amount, Smallest amount. | `sort` | Default `date_desc` is omitted from the URL. |
| Page size | Select: 20, 50, 100. | `limit` | Default 20 is omitted from the URL. |

- **Desktop apply behaviour:** checkboxes and radios apply immediately. Amount and date inputs apply on blur or Enter once valid. While a field is invalid, the last valid query stays applied and the invalid field shows its error.
- **Mobile apply behaviour:** edits are staged in the sheet. "Show results" applies them and closes the sheet. Closing with × or Escape discards the edits after a confirmation only if something changed ("Discard filter changes?" with Discard / Keep editing). "Reset" clears staged values only.
- Each group is a `<fieldset>` with a `<legend>`. When a group has selections, its legend appends a count: "Category (2 selected)".
- "Reset" in the panel header clears every filter except `q` and `sort`. It has the accessible name "Reset all filters".

### 4.5 Active-filter chips

- There is one chip per applied value, in panel order: Search, Date, Amount, then each Account, Category, Type and Status value. Date is one chip (`Dec 1 – Dec 21`, or a preset name). Amount is one chip (`$10.00 – $200.00`, `≥ $10.00` or `≤ $200.00`).
- Chip: `surface` fill, 1px `control-outline` border, `radius-pill`, 32px min height (44px hit area on mobile via padding), `text` label, and a trailing × icon. The whole chip is one button with the accessible name "Remove filter: Status Pending".
- The chips sit in a `<ul>` region labelled "Active filters". "Clear all filters" is a text button after the last chip. It is shown only when there are 2 or more chips.
- **Focus after removal:** focus moves to the next chip, otherwise the previous chip. If no chips remain, it moves to the search input. Clear all → search input.
- Mobile: chips wrap. Above 2 rows, the list collapses to "+4 more", which opens the filter sheet.

### 4.6 Results table (desktop) and condensed table (768–1023px)

A native `<table>` with a visually hidden `<caption>`: "Transactions, sorted newest first. Showing 1 to 20 of 248." The caption updates with the sort and page.

| Column | Content | Notes |
|---|---|---|
| Date | `Dec 21` / `10:42 PM` (muted) | `<th scope="col" aria-sort>` reflects `sort` when it is a date sort. |
| Description | Line 1: merchant name (or type label when there is no merchant: "Deposit", "Interest") as a **button** opening the drawer. Line 2 (muted): reference · payment method/card · status note ("Not charged", "Reversed by BX-…", "Reverses BX-…"). | The only tab stop in the row. |
| Account | Nickname + `••••1234` | Hidden at 768–1023px; shown in line 2 instead. |
| Category | Category label | Hidden at 768–1023px. |
| Status | Status label (§4.7) | Always text. |
| Amount | Signed, right-aligned, mono. | `aria-sort` when sorted by amount. |
| Balance after | `balanceAfter` for Posted/Reversed. Otherwise `—` with the visually hidden text "No running balance for pending/declined/canceled transactions". | Header is "Balance after" with the header hint "Per account" (muted, 14px). |

- **Row click:** the whole row is clickable with a mouse as a convenience. Keyboard and assistive-tech users use the Description button. Rows are not tab stops (components.md).
- **Running balance** is always the server's `balanceAfter` for that row's account (§11.2 rule 3). It is never computed from the page, and it remains correct under any filter or sort. Because the explorer spans accounts, adjacent rows from different accounts show their own account's balance. The "Per account" hint makes that explicit.

### 4.7 Row styling by status (pending vs posted)

Colour is never the only cue: every status carries a text label, and some add a glyph and line style.

| Status | Row treatment | Status label | Amount | Balance after |
|---|---|---|---|---|
| `POSTED` | Default: `surface` row, `text` merchant | "Posted" in `muted` | Credit `success` `+$x`; debit `text` `−$x` | `text` mono |
| `PENDING` | 1px **dashed** `control-outline` inset border on the row; clock glyph (decorative) before the label | **"Pending"** in `text`, 500 weight | Same colours as posted, plus line-2 note "Authorised — not yet posted" | `—` (none) |
| `DECLINED` | All row text `muted`; amount struck through | "Declined" in `danger` with a ⊘ glyph | `muted`, strikethrough, with visually hidden text "Not charged" | `—` |
| `CANCELED` | All row text `muted`; amount struck through | "Canceled" in `muted` | `muted`, strikethrough, with visually hidden text "Hold released, not charged" | `—` |
| `REVERSED` (original) | Default row | "Reversed" in `text` with a ↺ glyph; line 2: "Reversed by BX-…" link | Normal (still booked, §11.2) | `text` mono |
| `REVERSAL` type row | Default row | "Posted"; type "Reversal"; line 2: "Reverses BX-…" link | Opposite sign of the original | `text` mono |

The reference links inside line 2 open the drawer for the linked transaction. They are a second tab stop in that row, which is acceptable because they are distinct actions.

**Labels:** Types are Deposit, Withdrawal, Transfer in, Transfer out, Card payment, Interest, Fee, Reversal. Categories are Groceries, Dining, Travel, Transport, Utilities, Housing, Shopping, Entertainment, Health, Education, Income, Transfers, Cash, Fees & interest, Other. Payment methods are Card, Online banking, Internal transfer, Bank (for `SYSTEM`).

### 4.8 Explorer states

| State | Trigger | Treatment |
|---|---|---|
| Default | Data, `total > 0` | Table/list as above. |
| Hover | Pointer over a row | Row background becomes `row-hover-bg` (`background`); the Description button underlines; cursor pointer. All row text pairs stay on the allowlist (§8). |
| Focus | Keyboard | 2px `accent` ring on the focused control. When focus is on a row's Description button, the row also gets the `row-selected-bar` (3px `accent` inset left bar) so its position is visible across the wide row. |
| Selected | The row whose drawer is open | `row-hover-bg` + `row-selected-bar`; `aria-current="true"` on the Description button. |
| Loading (first) | No data yet | 8 skeleton rows at final row height (64px desktop, 88px mobile), static `skeleton` fill, no shimmer. The results region has `aria-busy="true"`; a polite status says "Loading transactions" once. The filter panel and search are usable immediately. |
| Pending (refetch after filter/sort/page change, or the 30s poll) | Request in flight with rows already shown | Keep the previous rows visible with a static "Updating…" (muted) beside the count. `aria-busy="true"`. Do not blank the table. Disable pagination buttons while in flight to prevent double requests. Poll refetches are silent unless results change (§4.10). |
| Empty | No filters/`q`, `total = 0` | Illustration-free panel: **"No transactions yet"**, subtext "Deposits, withdrawals and card payments will appear here.", and the link "Go to an account to make a deposit" (first account's dashboard). If the customer has no accounts (§3.3), the subtext becomes "Open an account to start seeing transactions here." and the link becomes the primary "Open account" button, which opens the same account-opening flow as the overview (§3.3). Export is unavailable (§5.3). |
| No results | Any filter or `q` active, `total = 0` | **"No transactions match these filters"**, followed by the summary "Search 'grocer' · Status Pending · Everyday" and the buttons "Clear all filters" and "Edit filters" (desktop: focuses the first panel group; mobile: opens the sheet). The chips stay visible. |
| Page out of range | `page` beyond the last page (API returns `items: []` with `total > 0`) | Auto-navigate to the last page, then announce "Showing last page". |
| Error: validation 400 | Bad URL/filter values reaching the server | Show the server `error` text inline at the top of the results: "These filters couldn't be applied: {error}". Keep the chips so the user can remove the bad one. |
| Error: 404 `ACCOUNT_NOT_FOUND` | An `account_id` in the URL is not owned | Remove that account from the filter, refetch, and show a polite banner: "One account in this link isn't available and was removed from the filters." |
| Error: 404 `CUSTOMER_NOT_FOUND` | Bad customer | Full-page message as on the overview. |
| Error: network / 500 | Request failed | Alert above the results: "Transactions couldn't be loaded. Your filters are kept." with a Retry button. If earlier rows exist, they stay visible under the label "Showing results from 10:41 PM", marked stale in text. Without earlier rows, the alert replaces the table. No amounts or balances appear in the message (§12.6). |

### 4.9 Pagination

- `<nav aria-label="Transaction pages">` with Previous, page numbers (first, last, current ±1, ellipses), and Next. The current page has `aria-current="page"`. Disabled Previous/Next use `aria-disabled="true"` and stay focusable with the explanation "First page" / "Last page".
- Mobile: Previous · "Page 1 of 13" · Next.
- After a page change, focus moves to the results heading/count ("Showing 21–40 of 248"), which is announced. The page scrolls to the top of the results.

### 4.10 Near-real-time polling (§11.2 rule 5)

- The explorer refetches every 30s while the tab is visible, and immediately when the tab becomes visible again. "Updated 10:42 PM" (muted) shows the time of the last successful fetch.
- If the result set changed, update rows in place with no row-insert animation. New rows get a static "New" text tag (muted, outlined with `control-outline`) until the next user action. A polite status says "2 new transactions" at most once per poll. A Pending row that changes to Posted updates its label, and the announcement is "1 transaction updated".
- Polling pauses while the drawer's dispute modal is open, so the background does not shift.
- If a poll fails, nothing changes on screen except the stale text "Last updated 10:42 PM — retrying". There is no alert unless 3 consecutive polls fail, which shows the error banner.

## 5. Export menu

### 5.1 Behaviour

- **Trigger:** the button "Export" with a ▾ glyph, placed in the results header after Sort. It is a menu button (`aria-haspopup="menu"`, `aria-expanded`).
- **Menu header** (non-interactive text): "Exports all {total} matching transactions with your current filters and sort." It always reflects the live `total`. Page and page size are ignored (ADR-009).
- Menu items (`role="menuitem"`), each with a 14px muted description:
  1. **CSV** — "Comma-separated, opens in any spreadsheet."
  2. **Excel (.xlsx)** — "Amounts are stored as text to keep them exact."
  3. **PDF** — "Activity export — not an official statement."
- Choosing an item requests `GET …/transactions/export?format=csv|xlsx|pdf` with **exactly the current URL filters and `sort`**. The UI must use the same serialized query as the results request, minus `page`/`limit`, to guarantee parity (ADR-009).
- Keyboard: Enter/Space/↓ opens the menu with focus on the first item, ↑/↓ move, Home/End jump, Enter selects, Escape closes and returns focus to Export. Tab closes the menu and moves on.

```text
              [Export v]
              +-----------------------------------------------+
              | Exports all 248 matching transactions with    |
              | your current filters and sort.                |
              |-----------------------------------------------|
              | CSV                                           |
              |   Comma-separated, opens in any spreadsheet.  |
              | Excel (.xlsx)                                 |
              |   Amounts are stored as text to keep them     |
              |   exact.                                      |
              | PDF                                           |
              |   Activity export — not an official statement.|
              +-----------------------------------------------+
```

Mobile: the same menu, rendered as a bottom sheet dialog with the heading "Export transactions" and 48px items.

### 5.2 Export states

| State | Treatment |
|---|---|
| Default | Button: secondary style (`surface` fill, `control-outline` border, `text` label). |
| Hover | Border becomes `accent`, label underlines. |
| Focus | 2px `accent` ring. Menu items: focused item gets `row-hover-bg` + `row-selected-bar`. |
| Pending | The menu closes. The button label becomes "Preparing CSV…" (static text, no spinner), with `aria-busy="true"` and `aria-disabled="true"` to stop duplicates. A polite status says "Preparing CSV export". PDF can take longer: after 5s, the hint "PDF exports can take a little longer." appears under the header (no timeline promised). |
| Success | The browser downloads `transactions-{timestamp}.{ext}` (server filename). Polite status by format: CSV/XLSX (streamed, completion can't be confirmed) "Export started: transactions-20261221T224200Z.csv"; PDF (buffered, complete on response) "Export ready: transactions-20261221T224200Z.pdf". The button returns to "Export". |
| Error `EXPORT_TOO_LARGE` (422) | Alert under the results header, with a `danger` "Too many to export" label and the server `error` text (which states the cap and count without financial values). It includes the button "Edit filters" (focuses the panel / opens the sheet). The filters are preserved. Focus moves to the alert heading. |
| Error 400 / 404 | Same placement. The 400 shows the server message. The 404 `ACCOUNT_NOT_FOUND` follows §4.8. |
| Error network / 500 | "The export couldn't be created. Try again." with a Retry button that re-runs the same format and filters. For streamed CSV/XLSX, a mid-stream failure appears only as a truncated download, which the browser shows. The UI cannot detect it, so it shows no success claim beyond "Export started" for CSV/XLSX. **Spec note:** see §10 item 6. |
| Empty / no results (`total = 0`) | The Export button stays visible with `aria-disabled="true"` and the description "Nothing to export" via `aria-describedby`. Activating it reads the description and does not open the menu. |
| Loading (results not yet loaded) | `aria-disabled="true"`, label "Export", described as "Available when results load". |

### 5.3 Copy rules

- Never call the PDF a statement. It is always "Activity export — not an official statement" (§11.6).
- No file contents or amounts appear in toasts or errors.

## 6. Keyboard order and screen-reader labels

### 6.1 Explorer focus order (desktop)

1. Skip link "Skip to results", which targets the results heading.
2. Header nav (Overview, Transactions `aria-current="page"`, Disputes), then Theme.
3. Search input → Clear search (when present) → Search button.
4. Filter panel: Reset all filters → Date radios (one tab stop; arrows move) → From/To (when Custom) → Min → Max → Account checkboxes → Category checkboxes → Show all categories → Type → Status.
5. Active filter chips (each a tab stop) → Clear all filters.
6. Results heading/count (focusable only programmatically, `tabindex="-1"`) → Sort select → Export.
7. Table: each row's Description button, plus any line-2 reference link, in row order.
8. Pagination → Rows per page.

Mobile: Skip link → nav → Theme → Search → Filters button → Sort → Export → chips → Clear all → list rows → pagination.

### 6.2 Labels

| Element | Accessible name / role |
|---|---|
| Search input | Label "Search transactions"; hint linked via `aria-describedby` |
| Mobile filters button | "Filters, 3 active" (`aria-haspopup="dialog"`) |
| Filter sheet | `role="dialog"` `aria-modal="true"`, labelled "Filters" |
| Each filter group | `<fieldset>` + `<legend>` ("Status", "Category (2 selected)") |
| Amount inputs | "Minimum amount, US dollars" / "Maximum amount, US dollars" |
| Date inputs | "From date" / "To date (inclusive)" |
| Chips list | `<ul aria-label="Active filters">` |
| Chip | "Remove filter: Category Groceries" |
| Results count | `<h2 id="results">` "Showing 1–20 of 248 transactions"; changes announced via a polite live region, debounced so only the final count after a burst of changes is read |
| Table | Native table; caption per §4.6; `aria-sort` on sorted headers |
| Description button | "{merchant or type}, {signed amount spoken}, {status}, {date}". Example: "Corner Grocer, debit 42 dollars 10 cents, pending, December 21". Spoken amount: "debit"/"credit" + `Intl` currency text, never a raw "−". |
| Balance after `—` | Visually hidden "No running balance" |
| Strikethrough amount | Visually hidden "Not charged" (Declined) or "Hold released, not charged" (Canceled) |
| Export button | "Export transactions" (`aria-haspopup="menu"`) |
| Pagination | `<nav aria-label="Transaction pages">`; buttons "Previous page", "Page 2", "Next page" |
| Live regions | One polite region (counts, updates, export status); one assertive region for blocking failures only |

## 7. Motion and reduced motion

| Animation | Default | `prefers-reduced-motion: reduce` |
|---|---|---|
| Total balance shimmer (overview) | `balance-shimmer`, once on first successful load | No animation; static `text` |
| Filter sheet (mobile) | Slides up 240px→0 and fades, `motion-modal` 180ms | Appears instantly at its final position |
| Export menu / sheet | Opacity 0→1, 4px settle, `motion-fast` 120ms | Instant |
| Disclosure "Show all categories" | Height expands, `motion-standard` 160ms | Instant |
| Chip removal | Fades out, 120ms, then reflow | Removed instantly |
| Row hover / focus | Background/border transitions, `motion-fast` | No transition; state still shown statically |
| Poll update | No animation in either mode; static "New" tag | Same |
| Skeletons | Static (never shimmer) | Same |
| Scroll to results on page change | Smooth scroll | Instant jump |

## 8. Contrast record (explorer and overview)

Computed with the WCAG 2.x relative-luminance formula from the token hex values. Luminances: `background` 0.0056, `surface` 0.0124, `border` 0.0272, `muted` 0.2796, `accent` 0.2772, `success` 0.4962, `danger` 0.3296, `text` 0.8229.

| Element | Foreground | Background | Ratio | AA |
|---|---|---|---:|---|
| Merchant / body text in rows | `text` #E8EAF0 | `surface` #1A1D27 | 13.98:1 | Pass |
| Same on hovered/selected row | `text` #E8EAF0 | `row-hover-bg` = `background` #0F1117 | 15.69:1 | Pass |
| Row line 2, Posted label, "Updated…", hints | `muted` #8B8FA8 | `surface` | 5.28:1 | Pass |
| Same on hovered row / page canvas | `muted` | `background` | 5.92:1 | Pass |
| Declined/Canceled muted row (incl. strikethrough amount) | `muted` | `surface` / `background` | 5.28:1 / 5.92:1 | Pass |
| Credit amount `+$x` | `success` #34D399 | `surface` / `background` | 8.75:1 / 9.82:1 | Pass |
| "Declined" label, field errors, export error label | `danger` #F87171 | `surface` / `background` | 6.08:1 / 6.82:1 | Pass |
| Links (references, View transactions, Clear all) | `accent` #4F8EF7 | `surface` / `background` | 5.24:1 / 5.88:1 | Pass |
| Chip label | `text` | `surface` | 13.98:1 | Pass |
| Filters count badge "3" | `on-accent` #0F1117 | `accent` #4F8EF7 | 5.88:1 | Pass |
| Primary button "Show 248 results" | `on-accent` | `accent` | 5.88:1 | Pass |
| Disabled Export label | `muted` | `surface` | 5.28:1 | Pass (exempt) |

**Non-text (WCAG 1.4.11, 3:1)**

| Element | Colour | Against | Ratio | Result |
|---|---|---|---:|---|
| Checkbox, radio, input, chip, Export button outline (`control-outline` = `muted`) | #8B8FA8 | `surface` / `background` | 5.28:1 / 5.92:1 | Pass |
| Pending row dashed outline | `control-outline` | `surface` | 5.28:1 | Pass |
| Focus ring and `row-selected-bar` | `accent` #4F8EF7 | `surface` / `background` | 5.24:1 / 5.88:1 | Pass |
| Checked checkbox fill | `accent` | `surface` | 5.24:1 | Pass |
| Skeleton block (`border`) | #2A2D3E | `surface` | 1.24:1 | Decorative only; the loading state is conveyed by the text status, so not required |
| Divider lines (`border`) | #2A2D3E | `surface` / `background` | 1.24:1 / 1.39:1 | Decorative only; never the sole boundary of a control |

GitHub Dark theme: the same token roles apply. `muted` #9198A1 on `surface` #161B22 is 5.94:1 (outline passes), while `border` #30363D on `surface` is 1.42:1 (decorative only). All text pairs used above are on the GitHub Dark allowlist in tokens.md.

## 9. Responsive summary

| Width | Overview | Explorer | Drawer |
|---|---|---|---|
| < 768px | Single column | Search, Filters button, Sort, Export, chips, date-grouped list | Full-screen dialog |
| 768–1023px | Account cards in 2 columns | Filter sheet; condensed table (no Account/Category columns) | Right drawer 420px over a scrim |
| ≥ 1024px | Account cards in 3 columns; total card full width | Left 288px filter panel + full table | Right drawer 480px; the table remains visible but inert |

## 10. Spec notes and proposed follow-ups

These are recorded here and repeated in the PR. They do not block this design.

1. **Statuses.** The brief lists PENDING/POSTED/DECLINED/REVERSED. SPEC §11.1 and ADR-007 also define **CANCELED**. This design covers all five.
2. **Merchant logo and location** have no field in §11.1. The design uses a decorative monogram and shows location as "Not available" (details doc §2). Proposed issue: add optional `merchantLogoUrl` and `merchantLocation` to TX-09 enrichment.
3. **Dispute eligibility** cannot be computed reliably on the client: `DISPUTE_WINDOW_DAYS` is server config. Proposed issue: add `disputeEligibility { eligible: boolean, reason?: string }` to `TransactionDetail`. Until then, the client shows "Report a problem" from the client-observable rules only (no age check) and relies on the 422 message for the window (details doc §3.1). Tracked in #150.
4. **Disputes list** returns `transactionId` only. Showing merchant/amount would need one detail fetch per row. Proposed: embed a transaction summary `{reference, merchantName, signedAmount, createdAt}` in `DisputeList` items.
5. **Routes not in §7:** a `tx` query parameter for the drawer and the `/disputes/:disputeId` page. Both are proposed additions to §7.
6. **Streamed export failures** cannot be distinguished from success in the browser (ADR-009 accepts this). The UI therefore says "Export started" for CSV/XLSX. No spec change needed; noted for QA.
7. **Existing token issue:** tokens.md uses `border` (#2A2D3E) for field outlines, which is 1.24:1 on `surface` and fails WCAG 1.4.11. New components here use `control-outline` (= `muted`). Proposed issue: migrate TransactionForm and CreateAccountModal field borders to `control-outline`.
8. **Time zone.** §12.5 names a bank time zone for statements. The explorer uses the browser's time zone for display and date-filter boundaries. To be confirmed before #106 statements reuse these components.
9. **Note editing.** `note` exists, but there is no endpoint to add or edit a note on an existing transaction. "Add note" stays a reserved hook (TX-08).
