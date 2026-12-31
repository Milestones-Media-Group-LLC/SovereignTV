#!/usr/bin/env bash
# SovereignTV — Safe ADB setup for retail Google TV / Android TV boxes.
# Adapted from patterns learned in tv-hero and family-home-tv.
#
# Usage:
#   TV_HOST=192.168.1.50 ./scripts/setup.sh path/to/sovereigntv.apk [--disable-stock-home]
set -euo pipefail

PKG="org.sovereigntv.launcher"
GUARD_SERVICE="$PKG/$PKG.GuardAccessibilityService"
STOCK_LAUNCHERS=(
  "com.google.android.apps.tv.launcherx"
  "com.google.android.tvlauncher"
)

if [[ -z "${TV_HOST:-}" ]]; then
  echo "ERROR: Set TV_HOST=<tv-ip[:port]> before running." >&2
  exit 1
fi

APK_PATH="${1:-}"
DISABLE_STOCK="${2:-}"

if [[ -z "$APK_PATH" || ! -f "$APK_PATH" ]]; then
  echo "Usage: TV_HOST=<ip> $0 <path-to-sovereigntv.apk> [--disable-stock-home]" >&2
  exit 1
fi

adb connect "$TV_HOST"
ADB=(adb -s "$TV_HOST")

echo "[1/4] Installing SovereignTV APK..."
"${ADB[@]}" install -r -g "$APK_PATH"

echo "[2/4] Granting self-healing and usage-stats permissions..."
"${ADB[@]}" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS || true
"${ADB[@]}" shell appops set "$PKG" GET_USAGE_STATS allow || true

echo "[3/4] Enabling GuardAccessibilityService..."
CURRENT="$("${ADB[@]}" shell settings get secure enabled_accessibility_services | tr -d '\r')"
if [[ "$CURRENT" == "null" || -z "$CURRENT" ]]; then
  NEXT="$GUARD_SERVICE"
elif [[ "$CURRENT" != *"$GUARD_SERVICE"* ]]; then
  NEXT="$CURRENT:$GUARD_SERVICE"
else
  NEXT="$CURRENT"
fi
"${ADB[@]}" shell settings put secure enabled_accessibility_services "$NEXT"
"${ADB[@]}" shell settings put secure accessibility_enabled 1

if [[ "$DISABLE_STOCK" == "--disable-stock-home" ]]; then
  echo "[4/4] Disabling stock Google TV launcher(s) for user 0 (reversible via restore-stock.sh)..."
  for launcher in "${STOCK_LAUNCHERS[@]}"; do
    "${ADB[@]}" shell pm disable-user --user 0 "$launcher" 2>/dev/null || true
  done
  "${ADB[@]}" shell cmd package set-home-activity "$PKG/.MainActivity" || true
else
  echo "[4/4] Keeping stock Google TV launcher enabled (overlay-only safe mode)."
fi

echo "Done! Verify anytime with: TV_HOST=$TV_HOST ./scripts/check.sh"
