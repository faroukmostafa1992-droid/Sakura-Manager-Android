# Sakura Manager Android

Native Android APK for the Sakura Cosmetics manager.

- Arabic RTL mobile interface.
- Supabase Auth and private cloud sync.
- Local offline data plus cloud persistence.
- Import and merge Sakura JSON transfer files without duplicating orders.
- Export full JSON backups and order reports directly to Android Downloads.
- Android file picker for importing JSON.

## Build
GitHub Actions builds a debug APK on pushes to the Android project and stores it as a workflow artifact. It does not publish a GitHub Release or alter the production store link.

## Supabase
Project ref: `eeqjwtkyoyfwxxjsmbyr` (EU Central). The app uses the publishable key only. The `sakura_app_state` table is protected by RLS and is accessible to authenticated account owners.

On first launch, create the manager account from the login screen. If email confirmation is enabled, confirm the address before signing in.
