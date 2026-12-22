#!/usr/bin/env bash
# 在 macOS + Xcode 上构建 iPhone 安装包（.ipa）。
# 用法示例：
#   TEAM_ID=ABCDE12345 ./build-ipa.sh
#   TEAM_ID=ABCDE12345 METHOD=release-testing BUNDLE_ID=asia.lingxuapp.ios ./build-ipa.sh
set -euo pipefail
cd "$(dirname "$0")"

: "${TEAM_ID:?请先设置 TEAM_ID（Apple Developer Team ID），例如：TEAM_ID=ABCDE12345 ./build-ipa.sh}"
BUNDLE_ID="${BUNDLE_ID:-com.meetingnotes.app.ios}"
# Xcode 15 使用 development / ad-hoc / app-store；
# Xcode 16+ 使用 debug / release-testing / ad-hoc / app-store-connect。
METHOD="${METHOD:-development}"
BUILD_DIR="${BUILD_DIR:-build}"

mkdir -p "$BUILD_DIR"

xcodebuild \
  -project LingXu.xcodeproj \
  -scheme LingXu \
  -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath "$BUILD_DIR/LingXu.xcarchive" \
  -allowProvisioningUpdates \
  DEVELOPMENT_TEAM="$TEAM_ID" \
  PRODUCT_BUNDLE_IDENTIFIER="$BUNDLE_ID" \
  CODE_SIGN_STYLE=Automatic \
  archive

cat > "$BUILD_DIR/ExportOptions.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>method</key>
	<string>${METHOD}</string>
	<key>teamID</key>
	<string>${TEAM_ID}</string>
	<key>signingStyle</key>
	<string>automatic</string>
	<key>stripSwiftSymbols</key>
	<true/>
	<key>compileBitcode</key>
	<false/>
</dict>
</plist>
EOF

xcodebuild -exportArchive \
  -archivePath "$BUILD_DIR/LingXu.xcarchive" \
  -exportOptionsPlist "$BUILD_DIR/ExportOptions.plist" \
  -exportPath "$BUILD_DIR/ipa" \
  -allowProvisioningUpdates

echo "IPA 输出目录：$BUILD_DIR/ipa"
ls -l "$BUILD_DIR/ipa"
