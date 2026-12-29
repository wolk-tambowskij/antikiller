#!/usr/bin/env bash
# Проверки на уже запущенном эмуляторе. APK собраны заранее, Gradle здесь не нужен.
# Использование: ci/emulator-tests.sh <каталог с APK> <каталог для отчётов>
set -euo pipefail

apks=$1
reports=$2
package=ru.antikiller.app
mkdir -p "$reports"

collect() {
    local status=$?
    adb logcat -d > "$reports/logcat.txt" 2>/dev/null || true
    adb exec-out screencap -p > "$reports/last-screen.png" 2>/dev/null || true
    # Выпускной APK отладку не разрешает, поэтому run-as не подходит, а su есть в образах эмулятора.
    adb exec-out su 0 cat "/data/data/$package/files/journal.jsonl" > "$reports/journal.jsonl" 2>/dev/null || true
    # Главное сразу в журнал сборки, чтобы за ним не нужно было скачивать отчёт.
    if [ "$status" -ne 0 ]; then
        echo "::group::Последнее, что делало приложение"
        grep -E 'AndroidRuntime|OutOfMemoryError|ANR in|TestRunner' "$reports/logcat.txt" | tail -n 40 | cut -c1-300 || true
        tail -n 20 "$reports/journal.jsonl" | cut -c1-300 || true
        echo "::endgroup::"
    fi
}
trap collect EXIT

run_tests() { # <класс> <имя отчёта>
    local out="$reports/$2.txt"
    adb shell am instrument -w -r -e class "$package.$1" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$out"
    # am instrument возвращает 0 и при упавших тестах, поэтому смотрим на вывод.
    grep -q '^OK (' "$out"
}

adb wait-for-device
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
echo "Android API $api"

# Начиная с Android 13 adbd эмулятора сам слушает TCP 5555 (5555 = 15B3, 0A = порт слушают). В более
# старых образах он слушает только канал QEMU, и `adb tcpip` этого не меняет. Там порт 5555 внутри
# эмулятора открывает adb reverse, а ведёт он через порт ADB этого эмулятора к тому же adbd.
sockets=$(adb shell cat /proc/net/tcp /proc/net/tcp6)
if grep -qE ':15B3 0+:0000 0A ' <<<"$sockets"; then
    echo "adbd уже слушает порт 5555"
else
    serial=$(adb get-serialno)
    adb reverse tcp:5555 "tcp:$((${serial#emulator-} + 1))"
fi

# Окно «System UI isn't responding» на медленном эмуляторе закрывает экран приложения. На Android 8
# настройка не помогает, там окно закрывает сам тест.
adb shell settings put global hide_error_dialogs 1

adb install -r -t "$apks/app.apk"
adb install -r -t "$apks/app-tests.apk"
if [ "$api" -ge 33 ]; then
    adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
fi
adb logcat -c || true

run_tests LaunchTest launch
run_tests CodeScreensTest screens
run_tests OwnScreensTest settings
run_tests CodesTest codes
run_tests TcpConnectionTest tcp
run_tests KillersTest killers
run_tests ListsTest lists

# Сопряжение по Wi-Fi нажимает на экраны настроек и зависит от образа эмулятора. Его неудача
# видна в отчёте, но сборку не роняет: решающая проверка этого сценария идёт на телефоне.
if [ "$api" -ge 30 ]; then
    if run_tests WirelessPairingTest wireless; then
        echo "::notice title=API $api::Сопряжение по Wi-Fi на эмуляторе прошло"
    else
        echo "::warning title=API $api::Сопряжение по Wi-Fi на эмуляторе не прошло, подробности в отчёте"
    fi
fi
