#!/usr/bin/env bash
# 手工构建 APK（不依赖 Gradle/AGP）：aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"

SDK="$PWD/.build/android-sdk"
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
WORK="$PWD/.build/apk-work"
APP="$PWD/app"
OUT="$PWD/月球中天.apk"

rm -rf "$WORK"; mkdir -p "$WORK/compiled" "$WORK/classes" "$WORK/dex" "$WORK/unaligned"

# 1) 编译资源
"$BT/aapt2.exe" compile --dir "$APP/res" -o "$WORK/compiled/res.zip"

# 2) 链接资源 + 生成 R.java / 打包 assets
mkdir -p "$WORK/gen"
"$BT/aapt2.exe" link -o "$WORK/base.apk" \
  -I "$AJAR" \
  --manifest "$APP/AndroidManifest.xml" \
  --java "$WORK/gen" \
  -A "$APP/assets" \
  "$WORK/compiled/res.zip"

# 3) 编译 Java（含 R.java）

# javac 是 Windows 程序，不认 Git Bash 的 /c/... 路径；换成相对路径（脚本已 cd 到工作区）
(cd "$PWD" && find app/java "$WORK/gen" -name '*.java') | sed "s|^$PWD/||" > "$WORK/sources.txt"
echo "源文件:"; cat "$WORK/sources.txt"
(cd "$PWD" && javac -source 17 -target 17 -encoding UTF-8 -classpath "$AJAR" \
  -d "$WORK/classes" @"$WORK/sources.txt")

# 4) dex
"$BT/d8.bat" --lib "$AJAR" --min-api 26 \
  --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')

# 5) 合并 dex 到 apk（用 Python zipfile，环境无 zip 命令）
cp "$WORK/base.apk" "$WORK/unaligned/app.apk"
python -c "
import zipfile
with zipfile.ZipFile('.build/apk-work/unaligned/app.apk','a',zipfile.ZIP_DEFLATED) as z:
    z.write('.build/apk-work/dex/classes.dex','classes.dex')
print('dex 已合并')
"

# 6) 对齐
"$BT/zipalign.exe" -f -p 4 "$WORK/unaligned/app.apk" "$WORK/aligned.apk"

# 7) 生成调试密钥并签名
if [ ! -f "$PWD/.build/debug.keystore" ]; then
  keytool -genkeypair -v -keystore "$PWD/.build/debug.keystore" \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Android Debug,OU=Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks "$PWD/.build/debug.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$WORK/aligned.apk"

"$BT/apksigner.bat" verify --print-certs "$OUT"
ls -lh "$OUT"
echo "APK 完成: $OUT"
