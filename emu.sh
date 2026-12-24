set -x
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME; export ANDROID_HOME=${ANDROID_HOME:-/usr/local/lib/android/sdk}; export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null; sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
rm -rf /tmp/x; mkdir /tmp/x; tar --exclude=./buildSrc --exclude=./.git -cf - . | tar -xf - -C /tmp/x
(cd /tmp/x && gradle assembleRelease --no-daemon -q 2>&1 | tail -30) ; APK=/tmp/x/app/build/outputs/apk/release/app-release.apk; ls -l $APK || exit 1
sudo apt-get install -y -q ffmpeg >/dev/null 2>&1; pip install -q pillow --break-system-packages 2>&1 | tail -1
API=$(cat emu_api.txt 2>/dev/null || echo 34); IMG="system-images;android-$API;google_apis;x86_64"
yes | sdkmanager --licenses >/dev/null 2>&1; sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -2
echo no | avdmanager create avd -n t -k "$IMG" -d pixel_5 --force 2>&1 | tail -1
nohup emulator -avd t -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -memory 3072 -cores 4 >/tmp/emu.log 2>&1 &
sleep 20; tail -15 /tmp/emu.log; pgrep -f qemu-system || exit 1; timeout 120 adb wait-for-device || { tail -30 /tmp/emu.log; exit 1; }; for i in $(seq 90); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 3; done; echo booted $i; sleep 15
adb install -r $APK; adb shell appops set az.samir.remote PROJECT_MEDIA allow; adb shell pm grant az.samir.remote android.permission.POST_NOTIFICATIONS; adb shell settings put system accelerometer_rotation 0; adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c; adb shell am start -n az.samir.remote/.TestActivity; sleep 8; adb shell dumpsys activity activities | grep -m2 ResumedActivity
adb forward tcp:5900 tcp:5900
timeout 400 python3 phone_test.py 127.0.0.1 5900 test-pass-123 /tmp; echo "RATE exit $?"
adb logcat -d | grep -v "EGL_emulation\|ImeTracker\|WindowManager\|AiAi\|InputM" | grep -i "SBTEST\|AndroidRuntime\|az.samir\|BufferQueue.*abandon\|EGL_\|MediaCodec.*rror" | grep -v "ActivityTaskManager\|PackageManager" | tail -60 | sed 's/^/LOGCAT /'
adb emu kill
