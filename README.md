<p align="center">
  <img src="windows/resources/limcore.png" width="112" alt="LimCore">
</p>

<h1 align="center">LimCore VPN</h1>

<p align="center">
  Клиент Xray-core для Android, Windows, Linux, Steam Deck и роутеров OpenWrt.<br>
  <a href="https://limcore.cc/vpn/">Скачать</a> ·
  <a href="https://limcore.cc/changelog/">Что нового</a> ·
  <a href="https://t.me/l_limon_l">Связь с автором</a>
</p>

---

LimCore — VPN-клиент для подписок на Xray. Он понимает полные Xray JSON-конфиги провайдеров
(балансировщики, observatory, маршрутизация, DNS), а не только одиночные ссылки, и следует
заголовкам провайдера, которые знакомы пользователям Happ и Incy.

## Возможности

- **Подписки**: Xray JSON (массив или объект), списки ссылок `vless://`, `vmess://`, `trojan://`,
  `ss://` в base64 или текстом; заголовки `subscription-userinfo`,
  `profile-title`, `profile-update-interval`, `routing` и другие.
- **Добавление подписки по ссылке** работает с `limcore://add/`, `happ://add/`, `incy://add/` и
  `incy://import/`. После префикса укажите обычный HTTP(S)-адрес подписки, например
  `incy://import/https://example.com/sub`. Если уже выбран другой клиент, можно вставить ссылку
  в LimCore вручную. В OpenWrt вставьте её в поле URL подписки. Зашифрованные ссылки не поддерживаются.
- **Балансировщики без провалов**: ядро само замечает упавший сервер и за секунды переключается
  на живой, не дожидаясь observatory.
- **Профили маршрутизации** с geoip/geosite, импорт ссылками `happ://`, `limcore://`, `incy://`.
- **Режимы**: TUN, системный прокси, локальный SOCKS/HTTP; раздельное туннелирование по приложениям.
- **Фрагментация, noise, mux** поверх любого конфига; пинг прокси, TCP или ICMP.
- **Ручной ввод** поддерживает VLESS, VMess, Trojan, Shadowsocks, SOCKS, WireGuard, AmneziaWG и Hysteria2.
- **OpenWrt**: страница в LuCI, ядро sing-box, перехват по правилам для России, своя тема LuCI.
- **Steam Deck**: плагин Decky для игрового режима.

## AmneziaWG (AWG)

На Android, Windows и Linux выберите добавление конфигурации и откройте файл `.conf`
или вставьте его содержимое целиком. Можно также отсканировать QR-код или вставить ссылку
`vpn://` с клиентским профилем AmneziaWG, `awg://`, `amneziawg://`, `wg://` или
`wireguard://` с параметрами AWG. Для ручной настройки выберите **AmneziaWG** и перенесите
параметры AWG из секции `[Interface]` по одному на строку. Сами ключи вводятся в отдельные поля.

- **Android TV.** Выберите «Отправить с телефона», откройте на телефоне страницу по адресу
  с экрана телевизора и вставьте ссылку или текст `.conf`. Передача идёт по HTTP, поэтому
  используйте эту функцию только в доверенной локальной сети.
- **Steam Deck.** Добавьте профиль в LimCore в режиме рабочего стола. После этого сервер
  можно выбрать в Decky в игровом режиме.
- **OpenWrt.** Откройте импорт узлов в LuCI. Если в профиле несколько пиров, в LuCI можно
  редактировать первый. Чтобы изменить остальных, отредактируйте исходный файл и импортируйте
  его заново. Для автоматического обновления подписок со сжатыми ссылками `vpn://` на роутере
  нужен `ucode-mod-zlib`.

Профили используют правила маршрутизации LimCore. Внутри туннеля доступ к сетям каждого
пира задаёт `AllowedIPs`. Команды `PreUp`, `PostUp`, `PreDown` и `PostDown` из файла
не выполняются. Файлы, ссылки и QR-коды могут содержать приватный ключ.

## Платформы

| Папка | Платформа | Стек |
|---|---|---|
| [`app/`](app) | Android 8+ | Kotlin, Jetpack Compose |
| [`windows/`](windows) | Windows (x64) | C++, Qt 6.8, QML |
| [`linux/`](linux) | Linux (AppImage, .deb, .rpm) | тот же Qt-проект |
| [`decky/`](decky) | Steam Deck, игровой режим | Decky Loader, TypeScript |
| [`openwrt/`](openwrt) | роутеры OpenWrt | LuCI, ucode, sing-box |
| [`shared/`](shared) | общий Kotlin-код | Kotlin/JVM |
| [`native/`](native) | ядро всех клиентов | Go, Xray-core, hev-socks5-tunnel |

## Установка

Готовые сборки — на [limcore.cc/vpn](https://limcore.cc/vpn/). Приложения обновляются сами.

Роутер с OpenWrt:

```sh
wget -qO- https://limcore.cc/updates/openwrt/install.sh | sh
```

## Сборка

Клонируйте вместе с подмодулями:

```sh
git clone --recurse-submodules https://github.com/l-limon-l/LimCoreVPN.git
```

**Android.** Нужны JDK 21, Android SDK с NDK и Go 1.27+ (ядро собирается gomobile автоматически).

```sh
./gradlew assembleDebug                 # APK в app/build/outputs/apk/debug
./gradlew testDebugUnitTest lintDebug   # тесты и lint
```

Release-сборка без своего ключа (`LIMCORE_KEYSTORE`, `LIMCORE_KEYSTORE_PASSWORD`,
`LIMCORE_KEY_ALIAS`, `LIMCORE_KEY_PASSWORD`) подписывается debug-ключом и не обновит
официальное приложение.

**Windows.** MSVC 2022, Qt 6.8 (`LIMCORE_QT`), CMake, Ninja, Go.

```powershell
windows\build.ps1            # сборка и тесты
windows\package.ps1          # установщик в windows\build\installer
```

**Linux.** Для сборки нужны Qt 6.8, CMake, Go и zlib (`zlib1g-dev`). Пакеты собираются на Ubuntu 22.04.

```sh
linux/build.sh --tests
linux/package.sh             # AppImage
linux/packages.sh            # .deb и .rpm
```

**Ядро.**

```sh
cd native/libcore && go run ./cmd/xray-patch && go vet ./... && go test ./...
```

## Лицензии

Клиенты (Android, Windows, Linux, Steam Deck) и ядро — [GPL-3.0](LICENSE).
`openwrt/` — GPL-2.0-only ([openwrt/LICENSE](openwrt/LICENSE)), тема LuCI в `openwrt/theme/` —
Apache-2.0. Сторонние компоненты (Xray-core, sing-box, hev-socks5-tunnel, Qt, флаги, шрифты)
распространяются на своих условиях, их лицензии лежат рядом с ними.

Имя LimCore, логотип и значок не входят в лицензию кода.
