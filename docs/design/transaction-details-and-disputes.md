# Transaction details, disputes and should-have hooks

Companion to [transactions.md](transactions.md). It uses the same sources (SPEC §7, §11.1, §11.4; ADR-007), tokens ([tokens.md](tokens.md)), money/date/identifier rules (transactions.md §2) and contrast record (transactions.md §8, plus §7 below). It contains no implementation code.

## 1. Transaction detail drawer

### 1.1 Behaviour

- Opens from a row's Description button, a line-2 reference link, a Recent-activity row on the overview, or a dispute's transaction link. The URL gains `tx=<transactionId>`, so refresh and shared links reopen it (proposed, transactions.md §10).
- **Desktop/tablet:** a right-side panel, 480px (420px at 768–1023px), full height, `surface`, `radius-lg` on the leading corners, with a scrim (`background` at 72% opacity) over the page. **Mobile:** a full-screen dialog with a sticky header.
- `role="dialog"`, `aria-modal="true"`, labelled by the drawer heading (merchant or type label) and described by the amount + status line.
- On open, focus moves to the heading (`tabindex="-1"`). Tab is contained in the drawer. Escape, the Close button or a scrim click closes it. Focus returns to the invoking control; if that row is gone after a refetch, focus goes to the results heading.
- The drawer first renders the list row's fields immediately, then fetches `GET …/transactions/{id}` for the full record (including `dispute`). Fields not in the list response show a static "Loading…" until the fetch resolves.

### 1.2 Content order

1. **Header:** merchant monogram (decorative, see §2), heading = `merchantName`, or the type label when absent ("Deposit"), then Close (×, "Close transaction details").
2. **Amount block:** signed amount (JetBrains Mono 32px, 700; credit `success`, debit `text`, struck-through `muted` for Declined/Canceled) and the status label (same treatment as the explorer, transactions.md §4.7) with "Credit"/"Debit" text.
3. **Status explanation** (one sentence, `muted`, only when relevant):
   - Pending: "Authorised — not yet posted. It reduces your available balance until it posts or is released."
   - Declined: "Declined: {declineReason as plain text, e.g. 'Insufficient funds'}. You weren't charged."
   - Canceled: "The hold was released. You weren't charged."
   - Reversed: "Reversed by {BX-… link} on {date}." It stays in booked history (§11.2).
   - Reversal row: "Reverses {BX-… link}."
4. **Details** (`<dl>`, label/value rows; values that are not available say **"Not available"** in `muted`, never blank or invented):

| Label | Source | Notes |
|---|---|---|
| Date and time | `createdAt` | `Dec 21, 2026, 10:42 PM EST` |
| Authorised | `authorizedAt` | Card payments only; row omitted for other types |
| Posted | `postedAt` | "Not posted yet" for Pending; "Not available" for Declined/Canceled |
| Reference | `reference` | Mono + Copy button ("Copy reference BX-7K2M9QX4TD") |
| Account | `accountId` → nickname | Nickname + `••••9f3a` |
| Payment method | `paymentMethod`, `cardLast4` | "Card ••••4821", "Online banking", "Internal transfer", "Bank" |
| Type | `type` | Label |
| Category | effective category (`customCategory.name` or `category`) | Followed by `muted` "Automatic" or "Set by you" from `categorySource`. Hook: Edit (§6.1) |
| Merchant location | — (no field) | "Not available" (spec note 2) |
| Original description | `merchantDescription` | Mono 14px, wraps |
| Merchant category code | `merchantCategoryCode` | e.g. "5411" |
| Note | `note` | Hook: Add / Edit note (§6.2) |
| Balance after | `balanceAfter` | Posted/Reversed only. Otherwise "Not available — {pending/declined/canceled} transactions have no running balance." Hint: "Running balance for this account." |

5. **Dispute section** (heading "Problem with this transaction?"), one of:
   - Has an open dispute (`dispute.status` SUBMITTED/UNDER_REVIEW): "Dispute {DP-… link} · {status label}". Link to the dispute detail. No new-dispute action.
   - Has a resolved dispute: same line with the resolved status. "Report a problem" also shows if the transaction is still eligible (a new dispute is allowed after RESOLVED_DECLINED, §11.4).
   - Eligible, no open dispute: secondary button **"Report a problem"**, which opens the dispute modal (§3).
   - Not eligible: no button; a `muted` sentence explains why (§3.1 table).
6. **Should-have actions** row (hidden until built; §6): Edit category · Add note · Add label.

```text
DESKTOP — drawer 480px over scrim                 MOBILE — full screen
+-----------------------------------------+       +--------------------------------+
| (CG)  Corner Grocer                 [X] |       | [<-] Transaction details       |
|-----------------------------------------|       |--------------------------------|
| −$42.10                                 |       | (CG) Corner Grocer             |
| [Pending]  Debit                        |       | −$42.10                        |
| Authorised — not yet posted. It reduces |       | [Pending] Debit                |
| your available balance until it posts…  |       | Authorised — not yet posted…   |
|-----------------------------------------|       |--------------------------------|
| Date and time   Dec 21, 2026 10:42 PM   |       | Date and time                  |
| Authorised      Dec 21, 2026 10:42 PM   |       |   Dec 21, 2026, 10:42 PM EST   |
| Posted          Not posted yet          |       | Posted                         |
| Reference       BX-7K2M9QX4TD  [Copy]   |       |   Not posted yet               |
| Account         Everyday ••••9f3a       |       | Reference                      |
| Payment method  Card ••••4821           |       |   BX-7K2M9QX4TD [Copy]         |
| Type            Card payment            |       | ... (label above value)        |
| Category        Groceries · Automatic   |       |--------------------------------|
| Location        Not available           |       | Problem with this transaction? |
| Original desc.  CORNER GROCER #12 NYC   |       | Pending transactions can't be  |
| MCC             5411                    |       | disputed yet. Check back once  |
| Note            Not available           |       | it has posted.                 |
| Balance after   Not available — pending |       +--------------------------------+
|                 transactions have no    |
|                 running balance.        |
|-----------------------------------------|
| Problem with this transaction?          |
| Pending transactions can't be disputed  |
| yet. Check back once it has posted.     |
+-----------------------------------------+
```

At mobile widths, `<dl>` rows stack (label above value). The back arrow is the Close button ("Close transaction details").

### 1.3 Drawer states

| State | Treatment |
|---|---|
| Default | As above. |
| Hover | Links underline; Copy and Close buttons get a `control-outline` border; "Report a problem" border becomes `accent`. |
| Focus | 2px `accent` ring. Initial focus is on the heading. |
| Loading | Header and amount from the row render instantly. Detail-only rows show static skeleton lines plus the polite status "Loading transaction details". `aria-busy="true"` on the `<dl>`. Opened from a deep link with no row data: full static skeleton, with the heading "Transaction details" until loaded. |
| Pending (Copy) | The Copy button label changes to "Copied" for 2s, announced politely ("Reference copied"). Reduced motion: same, with no fade. |
| Pending (refetch after a poll changes this transaction) | Values update in place. Polite announcement only when the status changes ("Status changed to Posted"). |
| Empty | Not applicable. Missing individual fields use "Not available". |
| Error 404 `TRANSACTION_NOT_FOUND` | The drawer body shows "This transaction isn't available. It may belong to a different customer link." and a Close button. No row data from another customer is ever shown. Remove `tx` from the URL. |
| Error network / 500 | Row-level data stays. An inline alert "Some details couldn't be loaded." with Retry replaces the detail-only rows, which do **not** fall back to "Not available" (that would read as fact). |

## 2. Merchant monogram (logo slot)

- §11.1 has no logo field. The slot is a 40px circle: `surface` fill, 1px `control-outline` ring, and the first 1–2 letters of `merchantName` in `text` (Inter 600, 16px). For transactions without a merchant, it shows a type glyph (↓ deposit, ↑ withdrawal, ⇄ transfer, % interest, • fee, ↺ reversal).
- Decorative: `aria-hidden="true"`, because the heading already names the merchant.
- **Reserved for TX-09:** when a logo URL exists, the image replaces the letters inside the same circle with `alt=""`, and the letters remain as the fallback if the image fails. It does not change the layout.

## 3. Dispute flow (TX-11)

### 3.1 Eligibility messaging

The client shows "Report a problem" only when every client-observable §11.4 rule holds: stored POSTED and not reversed; `direction = DEBIT`; type CARD_PAYMENT, WITHDRAWAL or FEE; and no open dispute. The client does **not** apply the age limit, because `DISPUTE_WINDOW_DAYS` is server configuration and a fixed client value would hide valid disputes when the server window is longer. The server remains authoritative: a 422 `DISPUTE_NOT_ALLOWED` at submit (for example, outside the window) shows the server message (§3.4). Once a server-provided `disputeEligibility` exists (#150), the client uses it instead of these rules.

| Condition | Copy |
|---|---|
| Pending | "Pending transactions can't be disputed yet. Check back once it has posted." |
| Declined / Canceled | "You weren't charged for this transaction, so there's nothing to dispute." |
| Reversed | "This transaction has already been reversed." |
| Credit (deposit, interest, transfer in) or REVERSAL | "Only payments out of your account can be disputed here." |
| Transfer out | "Transfers between accounts can't be disputed here. Contact the bank for help." |
| Outside the window | "This transaction is too old to dispute online. Contact the bank for help." |
| Open dispute exists | "A dispute is already open: {DP-… link}." |

The copy promises no refunds or timelines anywhere (§11.4). "Contact the bank" is the support path (§12.4 J4). This demo has no support contact data, so the text is plain, not a link.

### 3.2 Flow

```mermaid
flowchart LR
  A[Drawer: Report a problem] --> B[Step 1: Reason and details]
  B -->|Continue, valid| C[Step 2: Review]
  B -->|Cancel / Esc| A
  C -->|Back| B
  C -->|Submit dispute| D{POST /disputes}
  D -->|201| E[Step 3: Receipt DP-…, Submitted]
  D -->|409 DISPUTE_ALREADY_OPEN| F[Already open: link to existing]
  D -->|422 DISPUTE_NOT_ALLOWED| G[Server reason, no retry]
  D -->|400| B
  D -->|Network / 500| H[Not confirmed: Try again, safe to retry]
  H -->|Try again| D
  E --> I[View dispute / Done]
```

The modal is a dialog layered over the drawer: centered, max 520px on desktop, full screen on mobile. It follows the CreateAccountModal pattern (components.md). The heading carries the step progress ("Report a problem — step 1 of 2"). Focus starts on the step heading. Close (×) and Escape are allowed except while submitting. Closing with entered text asks "Discard this dispute?" (Discard / Keep editing).

**Step 1: Reason and details**

```text
+---------------------------------------------+
| Report a problem — step 1 of 2          [X] |
| Corner Grocer · −$42.10 · Dec 21 · BX-7K2M… |
|---------------------------------------------|
| What's wrong? (required)                    |
| ( ) I don't recognise this transaction      |
| ( ) I was charged more than once            |
| ( ) The amount is wrong                     |
| ( ) I didn't receive what I paid for        |
| ( ) Something else                          |
|                                             |
| Tell us more (optional)                     |
| [                                         ] |
| [                                         ] |
| 0 of 1,000 characters                       |
|---------------------------------------------|
| [Cancel]                        [Continue]  |
+---------------------------------------------+
```

- Reasons are a radio group (`<fieldset>`, legend "What's wrong?"), mapped to `UNRECOGNIZED`, `DUPLICATE_CHARGE`, `INCORRECT_AMOUNT`, `GOODS_NOT_RECEIVED`, `OTHER`.
- Narrative: textarea labelled "Tell us more", "(optional)" by default. When "Something else" is chosen, the label changes to "Tell us more (required)" and the field gets `aria-required`.
- Counter "N of 1,000 characters" (muted, `aria-live="polite"`, announced only at 900, 990 and 1,000). Input beyond 1,000 characters is not blocked; it is flagged instead: "Use 1,000 characters or fewer (currently 1,042)." in `danger`.
- Continue validates: missing reason gives "Choose what's wrong."; OTHER without a narrative gives "Describe the problem."; length per the rule above. Focus moves to the first invalid field.

**Step 2: Review**

```text
+---------------------------------------------+
| Report a problem — step 2 of 2          [X] |
|---------------------------------------------|
| Transaction   Corner Grocer                 |
| Amount        −$42.10                       |
| Date          Dec 21, 2026                  |
| Reference     BX-7K2M9QX4TD                 |
| Reason        I don't recognise this…       |
| Details       "Never shopped here…"         |
|                                [Edit]       |
|---------------------------------------------|
| Submitting opens a dispute for review.      |
| We'll show its status in Disputes.          |
|---------------------------------------------|
| [Back]                   [Submit dispute]   |
+---------------------------------------------+
```

- Explicit submit (§7). "Submit dispute" is the primary button (`on-accent` on `accent`).
- Required disclosure copy, with no refund or timeline promise: "Submitting opens a dispute for review. We'll show its status in Disputes."

**Step 3: Receipt**

```text
+---------------------------------------------+
| Dispute submitted                       [X] |
|---------------------------------------------|
| Reference   DP-3M8Q1Z7KXB  [Copy]           |
| Status      Submitted                       |
| Opened      Dec 21, 2026, 10:51 PM EST      |
| Transaction Corner Grocer · BX-7K2M9QX4TD   |
|---------------------------------------------|
| Keep this reference if you contact the bank.|
| [View dispute]                     [Done]   |
+---------------------------------------------+
```

- Shown only after the 201 (the row is committed, §11.4). Focus moves to the heading "Dispute submitted", which is announced politely. "Done" closes the modal and returns focus to the drawer. The drawer's dispute section now shows the new dispute (refetch detail). "View dispute" navigates to the dispute detail.

### 3.3 Dispute modal states

| State | Treatment |
|---|---|
| Default | Step 1 untouched; no errors shown. |
| Hover | Radio rows: label underline, radio ring `accent`. Buttons per components.md. |
| Focus | 2px `accent` ring. The radio group is one tab stop; arrow keys select. |
| Loading | Not applicable: the modal opens with data from the drawer. |
| Pending (submitting) | "Submit dispute" becomes static "Submitting…" with `aria-disabled`. Back, Edit, Close and Escape are disabled. Polite status: "Submitting dispute". |
| Empty | The untouched step 1 is the empty state. |
| Error 400 | Return to step 1 with the server `error` inline at the related field (or at the top if no field maps). Focus on the first error. |
| Error 409 `DISPUTE_ALREADY_OPEN` | Replace the review body with: "There's already an open dispute for this transaction." and a link "View dispute" (refetch the detail to get `dispute.reference`). Treat a 409 after a "Try again" the same way: the first attempt likely succeeded. |
| Error 422 `DISPUTE_NOT_ALLOWED` | The server message in a `danger`-labelled alert ("Can't dispute this transaction"). Only "Close" is offered. |
| Error network / 500 / timeout | Stay on step 2 with the inputs kept. Alert: "We couldn't confirm your dispute was submitted. Try again — this won't create a duplicate." Buttons: Try again / Close. Never show a receipt without a 201 (§12.7.6). |
| Error 404 `TRANSACTION_NOT_FOUND` | "This transaction isn't available." with Close. |

## 4. Disputes list (tracker)

Route `/customers/:customerId/disputes`, newest first (§11.5).

```text
DESKTOP                                                           MOBILE
+-------------------------------------------------------------+   +-----------------------------+
| Disputes                                                    |   | Disputes                    |
| Disputes you've opened on your transactions.                |   | +-------------------------+ |
|-------------------------------------------------------------|   | | DP-3M8Q1Z7KXB           | |
| Reference      Transaction                 Status    Opened  Updated | | Corner Grocer · −$42.10 | |
| DP-3M8Q1Z7KXB  Corner Grocer · −$42.10     Submitted Dec 21  Dec 21  | | Submitted               | |
|                BX-7K2M9QX4TD                                 |   | | Opened Dec 21           | |
| DP-9T0B2W4RHC  Streamly · −$15.99          Resolved — Dec 2  Dec 19  | +-------------------------+ |
|                BX-Q2…                      refunded          |   | ...                         |
+-------------------------------------------------------------+   +-----------------------------+
```

- Tab order per row: the Reference link (dispute detail), then the Transaction link (opens the drawer). Both are separate tab stops; the row itself is not focusable.
- Columns: Reference (mono; link to the dispute detail), Transaction (merchant · signed amount, reference line 2; link opens the drawer on the explorer), Reason, Status (text label), Opened (`createdAt`), Updated (`updatedAt`, or Resolved `resolvedAt`). Reason is hidden on mobile.
- The table caption is "Your disputes, newest first".
- If the list items carry only `transactionId` (spec note 4), the Transaction column renders a "View transaction" link (opens the drawer) until a summary exists. No per-row detail fetches in the first iteration.

| State | Treatment |
|---|---|
| Default / hover / focus | Same as the explorer table (row-hover-bg, selected bar, accent ring). |
| Loading | 4 static skeleton rows. Polite status: "Loading disputes". |
| Pending (refetch) | Rows kept; "Updating…" muted next to the heading. |
| Empty | "You haven't opened any disputes." Subtext: "To report a problem, open a transaction and choose Report a problem." Link: "Go to transactions". |
| Error | "Disputes couldn't be loaded." with Retry. No data shown or invented. 404 customer: full-page message. |

## 5. Dispute detail (status tracker)

Route `/customers/:customerId/disputes/:disputeId` (proposed). It shows the heading "Dispute DP-…" with Copy, a summary `<dl>` (Status, Reason, Details/narrative, Opened, Last updated, Resolved), the transaction card (merchant, amount, reference → drawer), and a status tracker.

```mermaid
stateDiagram-v2
  [*] --> SUBMITTED
  SUBMITTED --> UNDER_REVIEW
  UNDER_REVIEW --> RESOLVED_REFUNDED
  UNDER_REVIEW --> RESOLVED_DECLINED
```

```text
Status
 (✓) Submitted         Dec 21, 2026        ← completed: success glyph + "Completed" (sr)
 (●) Under review      Current             ← current: accent ring + "Current step" (sr)
 ( ) Resolved          Not yet             ← future: control-outline ring + "Not reached" (sr)
```

- The tracker is an `<ol aria-label="Dispute progress">`. Each item has a text state; the glyph/colour only supplements it. The current item has `aria-current="step"`.
- Status labels: Submitted, Under review, **Resolved — refunded**, **Resolved — not refunded** (`RESOLVED_DECLINED`).
- Resolved — refunded adds: "A reversal was posted to your account: {BX-… link to the REVERSAL row}" (found via the transaction's `reversedByTransactionId`). Resolved — not refunded adds: "You can open a new dispute while the transaction is still eligible." with a link to the transaction drawer.
- No estimated dates, durations or outcomes are shown for future steps ("Not yet" only).
- States: loading (static skeleton + "Loading dispute"); error 404 `DISPUTE_NOT_FOUND` ("This dispute isn't available."); network error with Retry; no empty state (a dispute always has a status). Visiting the page refetches it; no polling is required, though the explorer's 30s visibility poll pattern may be reused.

## 6. Should-have layout hooks (no redesign needed later)

These slots are **reserved and hidden** in the first build. Nothing renders disabled or "coming soon".

### 6.1 Category editing and custom categories (TX-08)

- **Drawer:** the Category row value gets a trailing "Edit" link button. It switches the value to an inline select (fixed taxonomy plus a "Your categories" `<optgroup>`) with Save / Cancel. Pending shows "Saving…"; errors appear inline. Afterwards the value shows "Set by you". The amount and status never change (§11.2 rule 4).
- **Explorer filter:** the Category group gets a second subgroup, "Your categories", whose checkboxes map to `custom_category_id`. Chip label: "Category: {name}".
- **Explorer row:** the Category column shows the effective category name, unchanged.

### 6.2 Notes and custom labels (TX-08)

- **Drawer:** the Note row gets "Add note" / "Edit note" (textarea, same counter pattern as disputes). This needs an endpoint (spec note 9).
- Labels: a "Labels" `<dl>` row below Note with removable label chips (same chip component as the filters) and "Add label". A future filter group "Labels" sits below Status. The URL parameter is to be defined by TX-08.

### 6.3 Recurring payments (TX-12)

- **Overview:** a "Recurring payments" card below Recent activity. It lists up to 3 detected series (merchant, typical amount, cadence "Monthly") and links to "View all".
- **Route** `/customers/:customerId/recurring`: a table of Merchant, Typical amount, Cadence, Last charged, and "Next expected (estimate)". Every future date is explicitly labelled an estimate (§12.3 R4 rule). Rows link to the explorer prefiltered by `q={merchantName}`.
- **Explorer row:** an optional muted "Recurring" text tag in line 2. The drawer gets a "Part of a recurring series" line with a link.
- States follow the disputes list pattern; empty state: "No recurring payments detected yet."

## 7. Contrast record (drawer, disputes)

Uses the luminances in transactions.md §8. Every text pair is on the tokens.md allowlist; this table records each one used here.

| Element | Foreground | Background | Ratio | AA |
|---|---|---|---:|---|
| Drawer heading, values, receipt | `text` | `surface` | 13.98:1 | Pass |
| Drawer labels, "Not available", explanations, counter | `muted` | `surface` | 5.28:1 | Pass |
| Credit amount in drawer | `success` | `surface` | 8.75:1 | Pass |
| Declined label, validation errors, 422 alert label | `danger` | `surface` | 6.08:1 | Pass |
| Reference/dispute links | `accent` | `surface` | 5.24:1 | Pass |
| Monogram letters | `text` | `surface` | 13.98:1 | Pass |
| "Submit dispute", "Show results" primary buttons | `on-accent` | `accent` | 5.88:1 | Pass |
| Disputes list on page canvas | `text` / `muted` / `accent` | `background` | 15.69 / 5.92 / 5.88:1 | Pass |
| Tracker completed glyph (non-text) | `success` | `surface` | 8.75:1 | Pass (≥ 3:1) |
| Tracker current ring / focus ring (non-text) | `accent` | `surface` | 5.24:1 | Pass (≥ 3:1) |
| Tracker future ring, radio outlines (non-text) | `control-outline` | `surface` | 5.28:1 | Pass (≥ 3:1) |
| Scrim (`background` 72%) | — | — | — | Decorative; no text sits on the scrim |

## 8. Keyboard and screen readers (drawer and disputes)

- **Drawer focus order:** heading (programmatic) → Close → reversal/reversed link (if any) → Copy reference → [hook: Edit category] → [hook: Add note] → dispute link or "Report a problem". The scrim is not focusable.
- **Dispute modal focus order:** heading → Close → reason radios (one stop) → narrative → Cancel → Continue. Review: heading → Close → Edit → Back → Submit dispute. Receipt: heading → Close → Copy → View dispute → Done.
- **Labels:** Close "Close transaction details"; Copy "Copy reference BX-…"; "Report a problem with this transaction"; modal labelled by its step heading and described by the transaction summary line; tracker `<ol aria-label="Dispute progress">` with each item's state as text.
- **Announcements (polite):** "Loading transaction details", "Reference copied", "Submitting dispute", "Dispute submitted, reference DP-…". **Assertive:** only the network failure at submit.

## 9. Motion and reduced motion

| Animation | Default | `prefers-reduced-motion: reduce` |
|---|---|---|
| Drawer open/close | Slides in from the right 24px + opacity, `motion-modal` 180ms; scrim fades | Instant; no slide or fade |
| Mobile full-screen detail | Slides up 24px + opacity, 180ms | Instant |
| Dispute modal and step changes | `motion-modal` open; steps cross-fade 120ms | Instant open; steps swap instantly |
| Copy → "Copied" | 120ms fade | Instant swap; still reverts after 2s |
| Tracker | None (static) | None |
| Skeletons | Static | Static |
