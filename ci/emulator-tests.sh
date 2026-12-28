#!/usr/bin/env bash
# Проверки на уже запущенном эмуляторе. APK собраны заранее, Gradle здесь не нужен.
# Использование: ci/emulator-tests.sh <каталог с APK> <каталог для отчётов>
set -euo pipefail

apks=$1
reports=$2
package=ru.antikiller.app
mkdir -p "$reports"

collect() {
    adb logcat -d > "$reports/logcat.txt" 2>/dev/null || true
    adb exec-out screencap -p > "$reports/last-screen.png" 2>/dev/null || true
    adb exec-out run-as "$package" cat files/journal.jsonl > "$reports/journal.jsonl" 2>/dev/null || true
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

# adbd эмулятора слушает канал QEMU, а не TCP, и `adb tcpip` этого не меняет. Поэтому порт 5555
# внутри эмулятора открывает adb reverse, а ведёт он через порт ADB этого эмулятора к тому же adbd.
serial=$(adb get-serialno)
adb reverse tcp:5555 "tcp:$((${serial#emulator-} + 1))"

# Окно «System UI isn't responding» на медленном эмуляторе закрывает экран приложения. На Android 8
# настройка не помогает, там окно закрывает сам тест.
adb shell settings put global hide_error_dialogs 1

adb install -r -t "$apks/app-debug.apk"
adb install -r -t "$apks/app-debug-androidTest.apk"
if [ "$api" -ge 33 ]; then
    adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
fi
adb logcat -c || true

run_tests LaunchTest launch
run_tests CodesTest codes
run_tests TcpConnectionTest tcp

# Сопряжение по Wi-Fi нажимает на экраны настроек и зависит от образа эмулятора. Его неудача
# видна в отчёте, но сборку не роняет: решающая проверка этого сценария идёт на телефоне.
if [ "$api" -ge 30 ]; then
    if run_tests WirelessPairingTest wireless; then
        echo "::notice title=API $api::Сопряжение по Wi-Fi на эмуляторе прошло"
    else
        echo "::warning title=API $api::Сопряжение по Wi-Fi на эмуляторе не прошло, подробности в отчёте"
    fi
fi
