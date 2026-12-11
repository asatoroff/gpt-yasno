#!/usr/bin/env bash
set -euo pipefail
gradle assembleDebug
cp app/build/outputs/apk/debug/app-debug.apk ./ZhivoyDialog.apk
echo 'APK: ./ZhivoyDialog.apk'
