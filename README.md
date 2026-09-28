# LimCore VPN

Android-клиент для Xray-core (аналог Happ): подписки с Xray JSON-конфигами (балансировщики,
маршрутизация, DNS), ссылки `vless://`, `vmess://`, `trojan://`, `ss://`, Material You.

## Сборка

Нужны JDK 17+, Go и Android SDK + NDK:

```bash
./scripts/setup-android-sdk.sh --ndk      # SDK в /opt/android-sdk (или $ANDROID_HOME)
export ANDROID_HOME=/opt/android-sdk
./gradlew assembleDebug                   # собирает Go-ядро (gomobile) и APK
```

APK: `app/build/outputs/apk/debug/` — отдельно под `arm64-v8a`, `armeabi-v7a`, `x86_64` и universal.
CI (GitHub Actions) собирает APK на каждый push/PR — артефакт `apk-debug`.

Подробности об устройстве проекта — в [CLAUDE.md](CLAUDE.md), дизайн — в `docs/design/`.
