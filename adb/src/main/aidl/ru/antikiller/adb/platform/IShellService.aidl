package ru.antikiller.adb.platform;

import android.os.ParcelFileDescriptor;

/** Работает в процессе Shizuku с правами shell или root. */
interface IShellService {
    /** Номер вызова, которым Shizuku завершает службу. */
    void destroy() = 16777114;

    /** Запускает команду, вывод пишет в переданные каналы. Возвращает номер для waitFor и kill. */
    int start(String command, in ParcelFileDescriptor stdout, in ParcelFileDescriptor stderr) = 1;

    int waitFor(int id) = 2;

    void kill(int id) = 3;
}
