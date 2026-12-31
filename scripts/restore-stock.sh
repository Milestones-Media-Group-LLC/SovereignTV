#!/usr/bin/env bash
# SovereignTV — Safely restore stock Google TV launcher and remove guard permissions.
# Usage:
#   TV_HOST=192.168.1.50 ./scripts/restore-stock.sh [--uninstall]
set -euo pipefail

PKG="org.sovereigntv.launcher"
UNINSTALL="${1:-}"
STOCK_LAUNCHERS=(
  "com.google.android.apps.tv.launcherx"
  "com.google.android.tvlauncher"
  "com.google.android.tungsten.setupwraith"
)

if [[ -z "${TV_HOST:-}" ]]; then
  echo "ERROR: Set TV_HOST=<tv-ip[:port]> before running." >&2
  exit 1
fi

adb connect "$TV_HOST"
ADB=(adb -s "$TV_HOST")

echo "[1/3] Re-enabling stock Google TV launchers..."
for launcher in "${STOCK_LAUNCHERS[@]}"; do
  "${ADB[@]}" shell pm enable "$launcher" 2>/dev/null || true
done

echo "[2/3] Revoking WRITE_SECURE_SETTINGS and disabling guard service..."
"${ADB[@]}" shell pm revoke "$PKG" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true
"${ADB[@]}" shell settings delete secure enabled_accessibility_services || true
"${ADB[@]}" shell settings put secure accessibility_enabled 0 || true

if [[ "$UNINSTALL" == "--uninstall" ]]; then
  echo "[3/3] Uninstalling $PKG..."
  "${ADB[@]}" uninstall "$PKG" || true
else
  echo "[3/3] Keeping $PKG installed (pass --uninstall to remove it)."
fi

echo "Done! Stock Google TV home restored."
