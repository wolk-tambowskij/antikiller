#!/usr/bin/env bash
# Последняя проверка готового APK: подпись, состав, нативный код.
set -euo pipefail
apk=$1

tools=$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
"$tools/apksigner" verify --print-certs "$apk"
"$tools/zipalign" -c -P 16 4 "$apk"

if "$tools/aapt2" dump badging "$apk" | grep -q application-debuggable; then
    echo "::error::APK отладочный, выпускать его нельзя"
    exit 1
fi

files=$(unzip -Z1 "$apk")

# Чужие APK с телефона владельца и ключи не должны попасть внутрь ни при каких условиях.
if grep -iE '\.(apk|jks|keystore|p12)$|testdata|com\.pri\.' <<<"$files"; then
    echo "::error::В APK попали лишние файлы"
    exit 1
fi

# Своего нативного кода нет. Единственная библиотека приходит с Jetpack Compose, и у неё должны
# быть все ABI и выравнивание сегментов под страницы 16 КБ.
expected=$(printf 'lib/%s/libandroidx.graphics.path.so\n' arm64-v8a armeabi-v7a x86 x86_64)
actual=$(grep '^lib/.*\.so$' <<<"$files" | sort || true)
if [ "$actual" != "$(sort <<<"$expected")" ]; then
    echo "::error::Неожиданный набор нативных библиотек:"
    echo "$actual"
    exit 1
fi
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -q "$apk" 'lib/*' -d "$work"
for so in "$work"/lib/{arm64-v8a,x86_64}/*.so; do
    if grep -qvE '^0x(4000|10000)$' <<<"$(readelf -lW "$so" | awk '$1 == "LOAD" { print $NF }')"; then
        echo "::error::$so не готова к страницам памяти 16 КБ"
        exit 1
    fi
done
echo "APK в порядке: $(du -h "$apk" | cut -f1)"
