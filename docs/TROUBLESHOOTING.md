# Troubleshooting Guide

## Common MMS Issues & Resolutions

1. **`MMS_ERROR_NO_DATA_NETWORK` (Mobile Data Off):**
   - MMS requires a cellular data / IMS bearer on the active SIM even when Wi-Fi is connected (unless your carrier supports MMS over Wi-Fi Calling). Enable mobile data on the target SIM and tap **Retry**.
2. **`MMS_ERROR_INVALID_APN` or `MMS_ERROR_CONFIGURATION_ERROR`:**
   - Open Android **Settings -> Network & Internet -> SIMs -> Access Point Names (APNs)**, tap the three-dot menu, select **Reset to default**, and retry.
3. **Dual-SIM Secondary SIM Download Fails (Jio + Airtel / Vi):**
   - On Xiaomi (MIUI/HyperOS), Samsung (One UI), and ColorOS devices, enable **"Receive MMS when mobile data is on the other SIM"** / **"Auto data switching"** in SIM settings so the radio can bring up `TYPE_MMS` on the non-data SIM.
4. **Contacts' Messages Not Arriving After Switching from Google Messages:**
   - Disable **RCS Chats** in Google Messages (or via `https://messages.google.com/disable-chat`) so senders fall back from RCS to standard SMS/MMS.
