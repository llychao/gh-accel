#!/bin/bash
# 构建 GitHub 加速 APK（无 Gradle：aapt + javac + D8 + apksigner）
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_SDK:-/root/android-sdk}
JAR=$SDK/p33/android-13/android.jar
D8JAR=$SDK/bt/android-14/lib/d8.jar
OUT=build
VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -1)
APK_NAME="GitHubAccel-v${VERSION}.apk"
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"

# 先生成 R.java，再编译（源码里用到了 R.drawable / R.string）
aapt package -f -M AndroidManifest.xml -S res -I "$JAR" -F "$OUT/app-unsigned.apk" -J "$OUT/gen"

SRC=$(find src -name '*.java')
R_JAVA=$(find "$OUT/gen" -name 'R.java')
javac -source 8 -target 8 -cp "$JAR" -encoding UTF-8 -nowarn -d "$OUT/classes" $SRC $R_JAVA

# 用 D8（构建快），不做 R8 裁剪
java -cp "$D8JAR" com.android.tools.r8.D8 --release --min-api 24 --lib "$JAR" \
    --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

aapt package -f -M AndroidManifest.xml -S res -I "$JAR" -F "$OUT/app-unsigned.apk"
( cd "$OUT/dex" && aapt add ../app-unsigned.apk classes.dex >/dev/null )

zipalign -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
KS=ghaccel.keystore
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass ghaccel123 -keypass ghaccel123 \
    -alias ghaccel -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=GitHub Accel, OU=DSH, O=DSH, L=Local, S=Local, C=CN" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-key-alias ghaccel --ks-pass pass:ghaccel123 \
    --key-pass pass:ghaccel123 --v1-signing-enabled true --v2-signing-enabled true \
    --out "$OUT/$APK_NAME" "$OUT/app-aligned.apk"
apksigner verify --verbose "$OUT/$APK_NAME" | head -6
ls -lh "$OUT/$APK_NAME"
