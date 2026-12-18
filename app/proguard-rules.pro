# Shrink and optimise, but keep names: stack traces from testers stay readable without a mapping file,
# and enum names written into files/ (runs, routines) keep reading back.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
# Started by name through app_process as the shell user, so nothing in the app calls it.
-keep class com.askmitten.app.ShellHelper { public static void main(java.lang.String[]); }
