#!/usr/bin/env bash
# SovereignTV — Verify installation and guard status after a Google TV firmware update.
# Usage:
#   TV_HOST=192.168.1.50 ./scripts/check.sh [--fix]
set -euo pipefail

PKG="org.sovereigntv.launcher"
GUARD_SERVICE="$PKG/$PKG.GuardAccessibilityService"
FIX="${1:-}"

if [[ -z "${TV_HOST:-}" ]]; then
  echo "ERROR: Set TV_HOST=<tv-ip[:port]> before running." >&2
  exit 1
fi

adb connect "$TV_HOST" >/dev/null
ADB=(adb -s "$TV_HOST")

STATUS=0

if "${ADB[@]}" shell pm list packages | tr -d '\r' | grep -q "^package:$PKG$"; then
  echo "OK   Package installed: $PKG"
else
  echo "FAIL Package missing: $PKG"
  exit 1
fi

ACCESS="$("${ADB[@]}" shell settings get secure enabled_accessibility_services | tr -d '\r')"
if [[ "$ACCESS" == *"$GUARD_SERVICE"* ]]; then
  echo "OK   GuardAccessibilityService enabled"
else
  echo "WARN GuardAccessibilityService disabled"
  STATUS=1
  if [[ "$FIX" == "--fix" ]]; then
    if [[ "$ACCESS" == "null" || -z "$ACCESS" ]]; then
      NEXT="$GUARD_SERVICE"
    else
      NEXT="$ACCESS:$GUARD_SERVICE"
    fi
    "${ADB[@]}" shell settings put secure enabled_accessibility_services "$NEXT"
    "${ADB[@]}" shell settings put secure accessibility_enabled 1
    echo "FIX  Re-enabled GuardAccessibilityService"
  fi
fi

USAGE="$("${ADB[@]}" shell appops get "$PKG" GET_USAGE_STATS | tr -d '\r')"
if [[ "$USAGE" == *"allow"* ]]; then
  echo "OK   GET_USAGE_STATS allowed"
else
  echo "WARN GET_USAGE_STATS not allowed ($USAGE)"
  STATUS=1
  if [[ "$FIX" == "--fix" ]]; then
    "${ADB[@]}" shell appops set "$PKG" GET_USAGE_STATS allow || true
    echo "FIX  Granted GET_USAGE_STATS"
  fi
fi

exit "$STATUS"
