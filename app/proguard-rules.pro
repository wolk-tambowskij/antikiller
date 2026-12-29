# Запускаются по имени через app_process, из кода приложения на них никто не ссылается.
-keep class ru.antikiller.app.shell.* { public static void main(java.lang.String[]); }
