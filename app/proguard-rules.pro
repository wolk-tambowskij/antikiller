# Запускается по имени через app_process, из кода приложения на него никто не ссылается.
-keep class ru.antikiller.app.shell.ProcessLimitReset { public static void main(java.lang.String[]); }
