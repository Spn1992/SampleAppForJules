# UI Specification

## Implemented Screens (Phase 1–3 MMS Foundation)
- **`MainActivity` (`MmsArchitectureDashboardScreen`):** Displays active build flavor (`offline` vs `standard`), `RoleManager.ROLE_SMS` default handler status and request trigger, active dual-SIM slot/subscription list, live per-SIM carrier MMS limits (`maxMessageSizeBytes`, image bounds, group MMS support), and manual staged PDU cache sweep action.
- **`ComposeSmsActivity`:** Handles system `ACTION_SEND` / `ACTION_SENDTO` for `sms:`, `smsto:`, `mms:`, and `mmsto:` URIs required for default SMS handler eligibility.

## Planned Navigation Graph (Phases 3–6)
- Bottom Navigation: **Messages** (Personal | Transactions | Promotions | Starred + filter chips) | **Reminders** | **Finance** | **Search**, with **Offers** and **Settings** reachable from top bar actions.
