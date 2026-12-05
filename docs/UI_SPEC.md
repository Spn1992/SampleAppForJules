# UI Specification & Navigation (`docs/UI_SPEC.md`)

## 1. Design System (`:core:designsystem`)

- **Surface Palette**: Warm ivory neutral surface (`#FAF9F5`) with subtle card containers (`#F4F3EF` / `#FFFFFF`) and hairline borders (`#BEC9C6`).
- **Primary Brand Accent**: Deep privacy teal (`#005C55` / `#0F766E`) with soft mint fixed containers (`#9CF2E8`).
- **Offboarding Caution Palette**: Warm amber (`#9B4500` on `#FFF3EC` / `#FFDBCA`) used exclusively for default-SMS role loss and pre-switch restoration guidance.
- **Accessibility**: Minimum `48dp` interactive touch targets, clear TalkBack semantics, non-color-only badges, and multi-line responsive text wrapping.

## 2. Navigation Graph (`:app` & `:feature:settings`)

```mermaid
graph TD
    HUB["Vault & Recycle Bin Hub (settings/vault_recycle_bin)"]
    VAULT["Private Vault Screen (settings/private_vault) — Biometric/PIN + FLAG_SECURE"]
    TRASH["Recycle Bin Screen (settings/recycle_bin) — 30-day retention"]
    OFFBOARD["Guided Offboarding Screen (settings/offboarding_restore)"]
    PICKER["Android System Default SMS Picker (RoleManager.ROLE_SMS)"]

    HUB -->|Manage vault| VAULT
    HUB -->|Review| TRASH
    HUB -->|Restore or backup before switching| OFFBOARD
    OFFBOARD -->|Restore selected & switch SMS app| PICKER
```
