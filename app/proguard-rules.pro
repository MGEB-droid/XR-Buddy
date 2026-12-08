# Shizuku instantiates the UserService by class name inside the shell process.
-keep class dev.nargarnd.xrbuddy.shell.ShellService { *; }
-keep class dev.nargarnd.xrbuddy.shell.IShellService** { *; }
# JNI callbacks are looked up by name.
-keep class dev.nargarnd.xrbuddy.glasses.GlassesBridge { *; }
