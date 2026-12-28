#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:?}"
NDK="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:?}}"
JAR="$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)"
D8="$(ls -d "$SDK"/build-tools/*/d8 | sort -V | tail -1)"
rm -rf build dist && mkdir -p build/classes build/dex build/gen dist

javac -source 8 -target 8 -encoding UTF-8 -classpath "$JAR" -d build/classes java/BrowserWindow.java
"$D8" --min-api 28 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')

python3 - <<'PY'
data = open("build/dex/classes.dex", "rb").read()
open("build/gen/dex_data.h", "w").write(
    "static const unsigned char kDex[] = {" + ",".join(map(str, data)) + "};\n")
PY

cmake -S . -B build/native -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
  -DANDROID_ALLOW_UNDEFINED_SYMBOLS=ON -DCMAKE_BUILD_TYPE=Release
cmake --build build/native --target browser_mod

python3 - <<'PY'
import zipfile
with zipfile.ZipFile("dist/browser_mod.levipack", "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr(zipfile.ZipInfo("browser_mod/"), b"")
    z.write("manifest.json", "browser_mod/manifest.json")
    z.write("build/native/libbrowser_mod.so", "browser_mod/libbrowser_mod.so")
PY
echo "Selesai: dist/browser_mod.levipack"

# Pastikan titik masuk mod benar-benar diekspor
"$NDK"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm -D build/native/libbrowser_mod.so > build/symbols.txt
grep -q ' T PLGetModRegistration' build/symbols.txt
echo "Cek ekspor: OK"
