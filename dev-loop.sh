#!/bin/bash

# Configuration
API_KEY="qeVbODRaOPMSFRbGthQYmMGUDnhWlJEmaYiaYyTlwVnYHOtusPoAIMLbsZnyvotd"
CF_URL="https://mariah-finance-batch-retail.trycloudflare.com"
ADB_PATH="/Users/blue1/Library/Android/sdk/platform-tools/adb"
PROJECT_DIR="/Users/blue1/Projects/ussdpay"

echo "🔍 Checking for Android source changes..."
# Find files in app/ or VoIpUSSD/ modified# We check app and library source dirs for Kotlin/Java files
LAST_BUILD=$(find app/src VoIpUSSD -name "*.kt" -o -name "*.java" -o -name "*.xml" | xargs stat -f "%m" | sort -nr | head -n 1)
# The original logic checked for files modified in the last 5 minutes.
# To maintain similar behavior, we'll compare LAST_BUILD with current time minus 5 minutes.
# If LAST_BUILD is more recent than (current_time - 5 minutes), then rebuild.
CURRENT_TIME=$(date +%s)
FIVE_MINUTES_AGO=$((CURRENT_TIME - 300)) # 300 seconds = 5 minutes

if [ -n "$LAST_BUILD" ] && [ "$LAST_BUILD" -gt "$FIVE_MINUTES_AGO" ]; then
    echo "🏗️ Android changes detected. Rebuilding APK..."
    ./gradlew assembleDebug
    echo "📲 Installing updated APK..."
    $ADB_PATH install -r "$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
else
    echo "⏩ No Android changes detected, skipping APK build."
fi

echo "🔄 [1/2] Syncing local code to SD card..."
$ADB_PATH shell "mkdir -p /sdcard/ussdpay_updates/"
$ADB_PATH push "$PROJECT_DIR/upihttps/server.js" /sdcard/ussdpay_updates/
$ADB_PATH push "$PROJECT_DIR/upihttps/setup-upi-api.sh" /sdcard/ussdpay_updates/

echo "✅ Sync complete. Run 'bash termux-watch.sh' in Termux to apply."

echo "🧪 [2/2] Running status check via Cloudflare..."
curl -H "x-api-key: $API_KEY" "$CF_URL/api/status"
echo ""
