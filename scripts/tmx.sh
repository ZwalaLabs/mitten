#!/bin/bash
# Runs stdin as a bash script inside Termux on the device named by ANDROID_SERIAL (needs the debuggable GitHub build of Termux).
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
P=/data/data/com.termux/files
adb -s "$ANDROID_SERIAL" shell "run-as com.termux $P/usr/bin/env -i HOME=$P/home PREFIX=$P/usr PATH=$P/usr/bin TMPDIR=$P/usr/tmp LANG=en_US.UTF-8 TERM=dumb ANDROID_DATA=/data ANDROID_ROOT=/system $P/usr/bin/bash -l"
