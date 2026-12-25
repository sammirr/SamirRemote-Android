set -x
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME; export ANDROID_HOME=${ANDROID_HOME:-/usr/local/lib/android/sdk}; export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null; sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
rm -rf /tmp/x; mkdir /tmp/x; tar --exclude=./buildSrc --exclude=./.git -cf - . | tar -xf - -C /tmp/x
(cd /tmp/x && gradle assembleRelease --no-daemon -q 2>&1 | tail -30) ; APK=/tmp/x/app/build/outputs/apk/release/app-release.apk; ls -l $APK || exit 1; $(ls -d $ANDROID_HOME/build-tools/* | tail -1)/aapt2 dump badging $APK | grep -i "application\|package:" | sed "s/^/RATE badging /"
sudo apt-get install -y -q ffmpeg >/dev/null 2>&1; pip install -q pillow --break-system-packages 2>&1 | tail -1
API=$(cat emu_api.txt 2>/dev/null || echo 34); IMG="system-images;android-$API;google_apis;x86_64"
yes | sdkmanager --licenses >/dev/null 2>&1; sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -2
echo no | avdmanager create avd -n t -k "$IMG" -d pixel_5 --force 2>&1 | tail -1
nohup emulator -avd t -no-window -gpu swangle_indirect -no-snapshot -noaudio -no-boot-anim -memory 3072 -cores 4 >/tmp/emu.log 2>&1 &
sleep 20; tail -15 /tmp/emu.log; pgrep -f qemu-system || exit 1; timeout 120 adb wait-for-device || { tail -30 /tmp/emu.log; exit 1; }; for i in $(seq 90); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 3; done; echo booted $i; sleep 15
adb root; sleep 3; adb wait-for-device; adb install -r $( [ -z "$(cat parts.txt)" ] || grep -q update parts.txt && cp old.apk.bin /tmp/old.apk && echo /tmp/old.apk || echo $APK ); adb shell appops set az.samir.remote PROJECT_MEDIA allow; adb shell pm grant az.samir.remote android.permission.POST_NOTIFICATIONS; adb shell settings put system accelerometer_rotation 0; adb shell settings put secure immersive_mode_confirmations confirmed
adb shell wm density 480; adb shell settings put secure show_ime_with_hard_keyboard 1; timeout 3000 python3 phone_test.py
timeout 30 adb logcat -d -s SBTEST AndroidRuntime | tail -70 | cut -c1-260 | sed 's/^/LOGCAT /'; 
timeout 20 adb emu kill; pkill -f qemu-system; true
