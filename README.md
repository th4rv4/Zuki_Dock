# Zuki Dock

Turns a spare Android phone into a wireless Android Auto screen for a motorcycle.

The dock phone joins your main phone's hotspot and talks to Android Auto's head unit server
(Android Auto → Developer settings → Start head unit server). Maps, music controls and the rest
come from Android Auto on your main phone; music and calls stay on the main phone and your earbuds.

Built only for that one path: Wi-Fi to the phone, Android Auto's video on screen, touch back to
the phone. No USB, no Bluetooth, no audio on the dock.

## Building

Builds run on GitHub Actions: push a version tag (`v0.1.0`) or run "Build Zuki Dock" from the
Actions tab. The APK is attached to the run as `zuki-dock-apk`, and a tag also publishes a release.

Locally: `./gradlew :app:assembleDebug`.
