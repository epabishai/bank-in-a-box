# Design tokens

The visual baseline is the “vault modernism” system in [SPEC §7](../../specs/SPEC.md#7-frontend). The palette and typeface names below are the complete source palette/type choices; the named `on-*` text colors and state treatments are derived from those choices, not new brand colors.

## Color

| Token | Value | Use |
|---|---|---|
| `background` | `#0F1117` | App canvas; dark text on colored action fills |
| `surface` | `#1A1D27` | Cards, fields, modal, table rows |
| `border` | `#2A2D3E` | Dividers, outlines, field borders |
| `accent` | `#4F8EF7` | Primary actions, links, focus indicator, deposit |
| `success` | `#34D399` | Positive balance/mutation status |
| `danger` | `#F87171` | Validation and mutation errors, withdrawal |
| `text` | `#E8EAF0` | Primary text |
| `muted` | `#8B8FA8` | Secondary labels, hints, timestamps |
| `on-accent` | `#0F1117` | Derived foreground on accent fill |
| `on-success` | `#0F1117` | Derived foreground on success fill |
| `on-danger` | `#0F1117` | Derived foreground on danger fill |

Use the dark `on-*` tokens on filled buttons/badges. Pale `text` is intentionally **not** used on `accent` fills: its contrast is only 2.67:1. State treatment stays within the palette: hover uses the same semantic color with an underline, brighter border, or subtle elevation; it does not introduce another color. Disabled controls use `surface`/`background`, `muted` labels, and no colored fill. The disabled control remains distinguishable by shape and disabled semantics, not color alone.

### Contrast audit

Ratios use the WCAG relative-luminance formula, rounded to two decimals. Normal text target: **4.5:1**; large text (at least 24 CSS px regular or 18.66 CSS px bold): **3:1**. The design targets 4.5:1 for all text, including large balance text. The following is the **complete approved text/background pairing allowlist**; use only these combinations for rendered text.

| Foreground text token | Approved `background` `#0F1117` | Approved `surface` `#1A1D27` |
|---|---:|---:|
| `text` `#E8EAF0` | 15.69:1 Pass | 13.98:1 Pass |
| `muted` `#8B8FA8` | 5.92:1 Pass | 5.28:1 Pass |
| `accent` `#4F8EF7` (text/link) | 5.88:1 Pass | 5.24:1 Pass |
| `success` `#34D399` (status text) | 9.82:1 Pass | 8.75:1 Pass |
| `danger` `#F87171` (error text) | 6.82:1 Pass | 6.08:1 Pass |

| Approved foreground on filled background | Ratio |
|---|---:|
| `on-accent` / `background` `#0F1117` on `accent` `#4F8EF7` | 5.88:1 Pass |
| `on-success` / `background` `#0F1117` on `success` `#34D399` | 9.82:1 Pass |
| `on-danger` / `background` `#0F1117` on `danger` `#F87171` | 6.82:1 Pass |

**Prohibited text pairings:** any foreground/background combination not listed above, including any text on `border` `#2A2D3E`; pale `text` on any colored fill (`accent`, `success`, or `danger`); and `muted` or `accent` text on `border`. In particular, pale `text`/“white” on `accent` is 2.67:1 and fails even the large-text threshold. `border` is for non-text outlines/dividers only; colored fills may be decorative or use only their explicitly listed dark `on-*` foreground. Do not infer approval from a dash or an unlisted pairing.

Disabled text is exempt from WCAG text contrast requirements, but use the approved `muted` on `surface` pairing (5.28:1) wherever possible. Do not lower text opacity, which would invalidate these ratios. Decorative color/state treatments are not text: do not place labels in them.

### Transactions derived tokens (#107)

These tokens are derived for the transaction explorer, drawer and disputes ([transactions.md](transactions.md), [transaction-details-and-disputes.md](transaction-details-and-disputes.md)). Each one **aliases an existing palette value**, so no new colour is introduced and every text pair on it stays on the allowlist above.

| Token | Value (alias) | Use | Text allowed on it |
|---|---|---|---|
| `control-outline` | `muted` `#8B8FA8` | 1px outline of checkboxes, radios, filter inputs, chips, secondary buttons, the pending-row dashed outline, and tracker future steps | n/a (non-text) |
| `row-hover-bg` | `background` `#0F1117` | Hovered / selected table rows and focused menu items (rows rest on `surface`) | `text`, `muted`, `accent`, `success`, `danger` per the `background` column |
| `row-selected-bar` | `accent` `#4F8EF7`, 3px inset left | Selected/focused row and menu item indicator | n/a (non-text) |
| `scrim` | `background` `#0F1117` at 72% opacity | Behind drawer and sheets | **None.** Decorative; text never sits on the scrim |
| `skeleton` | `border` `#2A2D3E` block on `surface` | Static loading placeholders | **None** |
| `disabled-fg` / `disabled-bg` | `muted` / `surface` | `aria-disabled` controls (e.g. Export with no results) | `muted` on `surface` 5.28:1 |
| `divider` | `border` `#2A2D3E` | Row and section separators | **None** |

**Non-text contrast (WCAG 1.4.11, 3:1 minimum)**, computed from the hex values above:

| Component colour | on `surface` `#1A1D27` | on `background` `#0F1117` |
|---|---:|---:|
| `control-outline` / `muted` `#8B8FA8` | 5.28:1 Pass | 5.92:1 Pass |
| `accent` `#4F8EF7` (focus ring, selected bar, checked fill) | 5.24:1 Pass | 5.88:1 Pass |
| `success` `#34D399` (tracker completed glyph) | 8.75:1 Pass | 9.82:1 Pass |
| `border` `#2A2D3E` | **1.24:1 Fail** | **1.39:1 Fail** |

Because `border` fails 1.4.11, it is decorative only (dividers, skeletons) and must never be the sole visible boundary of an interactive control. New transaction components use `control-outline` for that boundary. The earlier field-border guidance for TransactionForm and CreateAccountModal should migrate the same way (follow-up noted in transactions.md §10). In GitHub Dark, `muted` `#9198A1` on `surface` `#161B22` is 5.94:1 (Pass) and `border` `#30363D` on `surface` is 1.42:1 (decorative only).

## Themes

The default theme is the vault palette above. The header theme picker also offers GitHub Dark; the selection is stored locally and applied before the app renders. Focus indicators use the active theme's `accent`; links may use `link` (which equals `accent` in the default theme).

| Token | GitHub Dark | Use |
|---|---|---|
| `background` | `#0D1117` | App canvas and dark foreground on fills |
| `surface` | `#161B22` | Cards, fields, modal |
| `border` | `#30363D` | Non-text outlines and dividers |
| `accent` | `#3FB950` | Actions and focus |
| `success` | `#3FB950` | Positive status |
| `danger` | `#F85149` | Errors and withdrawal |
| `text` | `#E6EDF3` | Primary text |
| `muted` | `#9198A1` | Secondary labels |
| `link` | `#4493F8` | Links |
| `on-accent`, `on-success`, `on-danger` | `#0D1117` | Foreground on the corresponding fill |

### GitHub Dark approved text pairings

This is the complete GitHub Dark allowlist, using WCAG relative luminance and the same 4.5:1 minimum:

| Foreground | `background` `#0D1117` | `surface` `#161B22` |
|---|---:|---:|
| `text` `#E6EDF3` | 16.02:1 | 14.64:1 |
| `muted` `#9198A1` | 6.50:1 | 5.94:1 |
| `accent` / `success` `#3FB950` | 7.45:1 | 6.81:1 |
| `link` `#4493F8` | 6.11:1 | 5.58:1 |
| `danger` `#F85149` | 5.65:1 | 5.16:1 |

| Foreground on fill | Ratio |
|---|---:|
| `on-accent` on `accent` | 7.45:1 |
| `on-success` on `success` | 7.45:1 |
| `on-danger` on `danger` | 5.65:1 |

All other text pairings are prohibited, including text on `border` and pale `text` on green `accent`/`success` fills (2.15:1). Use the dark `on-*` foreground on colored fills.

## Typography

| Token | Specification |
|---|---|
| UI family | Inter |
| UI weights | 400 body/labels, 500 controls/emphasis, 700 headings, 800 balance |
| Money and IDs | JetBrains Mono; account IDs and monetary values |
| Balance numerals | Tabular numerals, 700/800, responsive large size |
| Body | 16px / 1.5 line height |
| Small supporting text | 14px minimum / 1.4 line height |
| Page heading | 28px desktop, 24px mobile; 700 |
| Balance | 40px desktop, 32px mobile; 700/800 |

Use the specified type families and weights only. Do not use color alone to convey transaction type or error status; pair color with a text label/icon.

## Spacing and shape

Spacing uses a 4px base: `space-1` 4px, `space-2` 8px, `space-3` 12px, `space-4` 16px, `space-6` 24px, `space-8` 32px, `space-12` 48px, `space-16` 64px. Use 16px card padding on narrow screens and 24px from tablet upward; section gaps are 24px mobile / 32px desktop.

| Token | Value | Use |
|---|---:|---|
| `radius-sm` | 4px | Fields, compact status badges |
| `radius-md` | 8px | Buttons, small cards |
| `radius-lg` | 12px | Main cards and modal |
| `radius-xl` | 16px | Large vault/balance panel |
| `radius-pill` | 999px | Circular icon controls and pills |

## Motion

| Token | Value | Use |
|---|---|---|
| `motion-fast` | 120ms ease-out | Hover/focus decoration |
| `motion-standard` | 160ms ease-out | Button and field state transitions |
| `motion-modal` | 180ms ease-out | Modal opacity and 4px vertical settle |
| `balance-shimmer` | 1800ms, one linear sweep | First successful balance appearance |

Balance shimmer: apply a text-clipped horizontal gradient with `background-size: 200% 100%`, moving once from left to right. Exact stops: `0% transparent`, `32% #4F8EF7`, `50% #E8EAF0`, `68% #4F8EF7`, `100% transparent`; duration **1800ms**, linear, no repeat. The underlying text color is `text`, so transparent portions retain readable text. After the sweep, render as static `text`.

With `prefers-reduced-motion: reduce`, do not animate or transition the balance, modal, button, or field. Show the balance immediately in static `text`; show the modal immediately at its final position/opacity. Hover/focus feedback remains visible as a static underline, border, or outline. Pending state uses a static label (“Saving…”), not a spinner.
