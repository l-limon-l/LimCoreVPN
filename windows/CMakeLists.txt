# LimCore for Windows and Linux: C++ / Qt 6 / QML (the interface and the logic), talking to the Go
# core (limcore-core[.exe], native/libcore/cmd/limcore-core) and its service (a Windows service, or
# a systemd unit on Linux). What only one system has is in src/system/*, src/app/* (Windows) and
# ../linux/src (Linux), picked below.
cmake_minimum_required(VERSION 3.24)

project(LimCore VERSION 2.8.10 LANGUAGES C CXX)

# On Russian MSVC, CMake can decode UTF-8 /showIncludes output as OEM 866.
# Ninja then misses header dependencies and mixes incompatible object layouts.
if(MSVC AND CMAKE_GENERATOR MATCHES "Ninja" AND CMAKE_CL_SHOWINCLUDES_PREFIX MATCHES "^╨Я╤А")
    set(CMAKE_CL_SHOWINCLUDES_PREFIX "Примечание: включение файла: ")
endif()

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt6 6.8 REQUIRED COMPONENTS Core Concurrent Gui Network Qml Quick QuickControls2 Svg Widgets Test)
if(NOT WIN32)
    # The tray icon of its own (StatusNotifierItem) and desktop notifications.
    find_package(Qt6 6.8 REQUIRED COMPONENTS DBus)
endif()

qt_standard_project_setup(REQUIRES 6.8)

# Logic without any UI: models, parsers, the Xray config builder, the core client. Linked into
# the app and into the tests.
add_library(limcore_logic STATIC
    src/data/Models.h src/data/Models.cpp
    src/data/SubscriptionChoices.h
    src/data/RoutingProfile.h src/data/RoutingProfile.cpp
    src/data/Settings.h src/data/Settings.cpp
    src/data/ProviderHeaders.h src/data/ProviderHeaders.cpp
    src/data/ProfileRepository.h src/data/ProfileRepository.cpp
    src/data/TrafficStats.h src/data/TrafficStats.cpp
    src/data/ConnectionOptions.h src/data/ConnectionOptions.cpp
    src/data/DeepLink.h src/data/DeepLink.cpp
    src/parser/ShareUrl.h src/parser/ShareUrl.cpp
    src/parser/ShareLinkParser.h src/parser/ShareLinkParser.cpp
    src/parser/ManualLinks.h src/parser/ManualLinks.cpp
    src/parser/WireGuard.h src/parser/WireGuard.cpp
    src/parser/AmneziaVpn.h src/parser/AmneziaVpn.cpp
    src/parser/SubscriptionParser.h src/parser/SubscriptionParser.cpp
    src/xray/XrayConfigBuilder.h src/xray/XrayConfigBuilder.cpp
    src/xray/ServerResolver.h src/xray/ServerResolver.cpp
    src/xray/ManualServer.h src/xray/ManualServer.cpp
    src/vpn/Ipv4Routes.h src/vpn/Ipv4Routes.cpp
    src/core/AppPaths.h src/core/AppPaths.cpp
    src/core/AppLog.h src/core/AppLog.cpp
    src/core/LogArchive.h src/core/LogArchive.cpp
    src/core/Lang.h src/core/Lang.cpp
    src/core/CoreClient.h src/core/CoreClient.cpp
    src/core/ServiceManager.h
    src/core/ConnectionManager.h src/core/ConnectionManager.cpp
    src/core/CoreWatchdog.h src/core/CoreWatchdog.cpp
    src/core/CoreErrors.h src/core/CoreErrors.cpp
    src/core/SleepWatch.h src/core/SleepWatch.cpp
    src/core/SleepRecovery.h src/core/SleepRecovery.cpp
    src/core/ConflictNotice.h
    src/core/Pinger.h src/core/Pinger.cpp
    src/core/Updater.h src/core/Updater.cpp
    src/core/Promo.h src/core/Promo.cpp
    src/core/Scrubber.h src/core/Scrubber.cpp
    src/core/Telemetry.h src/core/Telemetry.cpp
    src/core/DiagnosticReport.h src/core/DiagnosticReport.cpp
    src/core/CrashGuard.h src/core/CrashGuard.cpp
    src/core/CpuWatch.h src/core/CpuWatch.cpp
    src/core/QrReader.h src/core/QrReader.cpp
    src/core/QrWriter.h src/core/QrWriter.cpp
    src/core/GeoData.h src/core/GeoData.cpp
    src/core/RoutingManager.h src/core/RoutingManager.cpp
    src/system/WindowsSystem.h
    src/system/SystemProxy.h src/system/ProxySession.h src/system/ProxySession.cpp
    src/system/SingleInstance.h src/system/SingleInstance.cpp
    src/system/PortOwner.h src/system/PortOwner.cpp
    src/system/Interception.h src/system/Interception.cpp
)
set(LIMCORE_LINUX_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../linux")
if(WIN32)
    target_sources(limcore_logic PRIVATE src/system/WindowsSystem.cpp src/system/WinInetProxy.h src/system/SystemProxy.cpp src/core/ServiceManager.cpp)
    target_link_libraries(limcore_logic PUBLIC wininet shell32 advapi32 dxgi powrprof iphlpapi ws2_32 version)
    target_compile_definitions(limcore_logic PUBLIC UNICODE _UNICODE NOMINMAX WIN32_LEAN_AND_MEAN)
else()
    target_sources(limcore_logic PRIVATE
        ${LIMCORE_LINUX_DIR}/src/LinuxSystem.cpp
        ${LIMCORE_LINUX_DIR}/src/SystemProxy.cpp
        ${LIMCORE_LINUX_DIR}/src/ServiceManager.cpp)
    target_include_directories(limcore_logic PUBLIC ${LIMCORE_LINUX_DIR}/src)
    # logind's PrepareForSleep (core/SleepWatch).
    target_link_libraries(limcore_logic PUBLIC Qt6::Gui Qt6::DBus)
endif()
target_include_directories(limcore_logic PUBLIC src)
target_link_libraries(limcore_logic PUBLIC Qt6::Core Qt6::Gui Qt6::Network Qt6::Qml)
target_link_libraries(limcore_logic PRIVATE Qt6::CorePrivate PUBLIC Qt6::Concurrent)
# Bounded decompression of qCompress payloads in Amnezia share links.
if(TARGET Qt6::ZlibPrivate)
    target_link_libraries(limcore_logic PRIVATE Qt6::ZlibPrivate)
else()
    find_package(ZLIB REQUIRED)
    target_link_libraries(limcore_logic PRIVATE ZLIB::ZLIB)
endif()

# quirc (ISC, github.com/dlbeer/quirc): reads QR codes from pictures (core/QrReader), pinned by SHA-256.
include(FetchContent)
FetchContent_Declare(quirc
    URL https://github.com/dlbeer/quirc/archive/refs/tags/v1.2.tar.gz
    URL_HASH SHA256=73c12ea33d337ec38fb81218c7674f57dba7ec0570bddd5c7f7a977c0deb64c5
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_GetProperties(quirc)
if(NOT quirc_POPULATED)
    FetchContent_Populate(quirc)
endif()
add_library(quirc STATIC
    ${quirc_SOURCE_DIR}/lib/decode.c ${quirc_SOURCE_DIR}/lib/identify.c
    ${quirc_SOURCE_DIR}/lib/quirc.c ${quirc_SOURCE_DIR}/lib/version_db.c)
target_include_directories(quirc PUBLIC ${quirc_SOURCE_DIR}/lib)
if(MSVC)
    target_compile_definitions(quirc PRIVATE _CRT_SECURE_NO_WARNINGS)
endif()
target_link_libraries(limcore_logic PRIVATE quirc)

# qrcodegen (MIT, github.com/nayuki/QR-Code-generator): makes QR codes of share links (core/QrWriter), pinned by SHA-256.
FetchContent_Declare(qrcodegen
    URL https://github.com/nayuki/QR-Code-generator/archive/refs/tags/v1.8.0.tar.gz
    URL_HASH SHA256=2ec0a4d33d6f521c942eeaf473d42d5fe139abcfa57d2beffe10c5cf7d34ae60
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_GetProperties(qrcodegen)
if(NOT qrcodegen_POPULATED)
    FetchContent_Populate(qrcodegen)
endif()
add_library(qrcodegen STATIC ${qrcodegen_SOURCE_DIR}/cpp/qrcodegen.cpp)
target_include_directories(qrcodegen PUBLIC ${qrcodegen_SOURCE_DIR}/cpp)
target_link_libraries(limcore_logic PRIVATE qrcodegen)
target_compile_definitions(limcore_logic PUBLIC LIMCORE_VERSION="${PROJECT_VERSION}")
# An official build: made where LimCore's signing keys are (only the owner's machines; signing/ is
# not in the public repository). Only such builds send telemetry (core/Telemetry.h).
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../signing/limcore.keystore")
    target_compile_definitions(limcore_logic PUBLIC LIMCORE_OFFICIAL_BUILD)
endif()
# The build date in About (C11): the last commit's, refreshed at every build.
set(LIMCORE_BUILD_DATE_HEADER "${CMAKE_CURRENT_BINARY_DIR}/generated/limcore_build_date.h")
add_custom_target(limcore_build_date
    COMMAND ${CMAKE_COMMAND} -DSOURCE_DIR=${CMAKE_CURRENT_SOURCE_DIR} -DOUT=${LIMCORE_BUILD_DATE_HEADER}
            -P ${CMAKE_CURRENT_SOURCE_DIR}/cmake/BuildDate.cmake
    BYPRODUCTS ${LIMCORE_BUILD_DATE_HEADER}
    COMMENT "Build date")
add_dependencies(limcore_logic limcore_build_date)
target_sources(limcore_logic PRIVATE src/app/BuildInfo.h src/app/BuildInfo.cpp)
target_include_directories(limcore_logic PRIVATE ${CMAKE_CURRENT_BINARY_DIR}/generated)

# Lucide icons, their morphing and the orb: drawn by C++ for QML, tested on their own.
add_library(limcore_icons STATIC
    src/ui/Icons.h src/ui/Icons.cpp src/ui/IconPaths.cpp
    src/ui/MemeScene.h src/ui/MemeScene.cpp
)
target_include_directories(limcore_icons PUBLIC src)
target_link_libraries(limcore_icons PUBLIC Qt6::Core Qt6::Gui)

include(cmake/CoreFiles.cmake)

qt_add_executable(LimCore WIN32
    src/main.cpp
    src/app/AppController.h src/app/AppController.cpp
    src/app/AppIconProvider.h
    src/app/WindowChrome.h
    src/app/ServerListModel.h src/app/ServerListModel.cpp
    src/app/Tray.h src/app/Tray.cpp
    src/app/SelfTest.h src/app/SelfTest.cpp src/app/SelfTestRouting.cpp
    src/app/Setup.h
)
if(WIN32)
    target_sources(LimCore PRIVATE src/app/AppIconProvider.cpp src/app/WindowChrome.cpp src/app/Setup.cpp
        resources/limcore.rc)
else()
    target_sources(LimCore PRIVATE
        ${LIMCORE_LINUX_DIR}/src/AppIconProvider.cpp
        ${LIMCORE_LINUX_DIR}/src/WindowChrome.cpp
        ${LIMCORE_LINUX_DIR}/src/Setup.cpp
        ${LIMCORE_LINUX_DIR}/src/AppControllerLinux.cpp
        ${LIMCORE_LINUX_DIR}/src/ControlServer.h ${LIMCORE_LINUX_DIR}/src/ControlServer.cpp
        ${LIMCORE_LINUX_DIR}/src/StatusNotifierItem.h ${LIMCORE_LINUX_DIR}/src/StatusNotifierItem.cpp)
    target_include_directories(LimCore PRIVATE ${LIMCORE_LINUX_DIR}/src)
    target_link_libraries(LimCore PRIVATE Qt6::DBus)
    set_target_properties(LimCore PROPERTIES OUTPUT_NAME limcore)
endif()
add_dependencies(LimCore limcore_core)
target_include_directories(LimCore PRIVATE src src/ui)
target_link_libraries(LimCore PRIVATE limcore_logic limcore_icons
    Qt6::Gui Qt6::GuiPrivate Qt6::Qml Qt6::Quick Qt6::QuickControls2 Qt6::Svg Qt6::Widgets Qt6::Test)
if(WIN32)
    target_link_libraries(LimCore PRIVATE dwmapi ole32 oleaut32 uuid wlanapi)
endif()

# The installer: the stub that unpacks the app and runs its LimCore.exe --setup (setup/SetupStub.cpp,
# also Uninstall.exe), and limcore-pack, which appends the app to it (package.ps1). The stub
# carries its own C runtime: it runs before anything is installed. On Linux the AppImage is the
# installer (../linux/package.sh): started from anywhere but its installed place, it opens the
# same setup window.
if(WIN32)
add_executable(limcore_setup_stub WIN32 setup/SetupStub.cpp setup/setup.rc setup/setup.manifest)
set_target_properties(limcore_setup_stub PROPERTIES OUTPUT_NAME LimCore-Setup-stub MSVC_RUNTIME_LIBRARY MultiThreaded)
target_compile_definitions(limcore_setup_stub PRIVATE UNICODE _UNICODE NOMINMAX
    LIMCORE_VERSION_COMMAS=${PROJECT_VERSION_MAJOR},${PROJECT_VERSION_MINOR},${PROJECT_VERSION_PATCH},0
    LIMCORE_VERSION_STRING="${PROJECT_VERSION}")
target_link_libraries(limcore_setup_stub PRIVATE cabinet dwmapi shell32 ole32 advapi32 user32 gdi32 gdiplus)
# The UAC level comes from setup.manifest alone.
target_link_options(limcore_setup_stub PRIVATE /MANIFESTUAC:NO)
# Its Russian strings are UTF-8, not the system code page.
target_compile_options(limcore_setup_stub PRIVATE /utf-8)
add_executable(limcore_pack setup/Pack.cpp)
set_target_properties(limcore_pack PROPERTIES OUTPUT_NAME limcore-pack)
target_compile_definitions(limcore_pack PRIVATE UNICODE _UNICODE NOMINMAX)
target_link_libraries(limcore_pack PRIVATE cabinet)
endif()

file(GLOB flag_files RELATIVE "${CMAKE_CURRENT_SOURCE_DIR}" CONFIGURE_DEPENDS resources/flags/*.svg)
file(GLOB promo_files RELATIVE "${CMAKE_CURRENT_SOURCE_DIR}" CONFIGURE_DEPENDS resources/promo/*.svg)

set_source_files_properties(qml/Theme.qml PROPERTIES QT_QML_SINGLETON_TYPE TRUE)

qt_add_qml_module(LimCore
    URI LimCore
    SOURCES
        src/ui/MorphIcon.h src/ui/MorphIcon.cpp
        src/ui/TextMenuFilter.h src/ui/TextMenuFilter.cpp
        src/ui/FlagIcon.h src/ui/FlagIcon.cpp
        src/ui/MemeFace.h src/ui/MemeFace.cpp
    QML_FILES
        qml/Main.qml
        qml/Theme.qml
        qml/Format.js
        qml/Palette.js
        qml/Routing.js
        qml/components/MemeFace.qml
        qml/components/PingIcon.qml
        qml/components/MorphIcon.qml
        qml/screens/settings/MemeSettings.qml
        qml/components/Page.qml
        qml/components/SectionLabel.qml
        qml/components/Group.qml
        qml/components/RowDivider.qml
        qml/components/SmoothWheel.qml
        qml/components/Hint.qml
        qml/components/SettingRow.qml
        qml/components/NavRow.qml
        qml/components/AppRow.qml
        qml/components/Tip.qml
        qml/components/SwitchRow.qml
        qml/components/LSwitch.qml
        qml/components/DropdownRow.qml
        qml/components/Dropdown.qml
        qml/components/TextRow.qml
        qml/components/InlineField.qml
        qml/components/NumberRow.qml
        qml/components/SliderRow.qml
        qml/components/RadioRow.qml
        qml/components/Unfold.qml
        qml/components/ActionControl.qml
        qml/components/PrimaryButton.qml
        qml/components/SecondaryButton.qml
        qml/components/IconButton.qml
        qml/components/TextAction.qml
        qml/components/AppMenu.qml
        qml/components/MenuEntry.qml
        qml/components/TextEditMenu.qml
        qml/components/ReconnectHint.qml
        qml/components/MenuDivider.qml
        qml/components/MenuLabel.qml
        qml/components/FlagBadge.qml
        qml/components/PingLabel.qml
        qml/components/Dialog.qml
        qml/components/ConfirmDialog.qml
        qml/components/TextAreaDialog.qml
        qml/components/Toast.qml
        qml/components/LText.qml
        qml/components/AccentText.qml
        qml/components/BackgroundFill.qml
        qml/components/PromoBadge.qml
        qml/components/ColorChip.qml
        qml/components/ColorPickerDialog.qml
        qml/screens/NavigationRail.qml
        qml/screens/ServersScreen.qml
        qml/screens/ServerList.qml
        qml/screens/PromoRow.qml
        qml/screens/GroupHeader.qml
        qml/screens/ServerRow.qml
        qml/screens/ConnectionPanel.qml
        qml/screens/PowerButton.qml
        qml/screens/TransportDropdown.qml
        qml/screens/TitleBar.qml
        qml/screens/SettingsScreen.qml
        qml/screens/settings/MainSettings.qml
        qml/screens/settings/InterfaceSettings.qml
        qml/screens/settings/ColorsSettings.qml
        qml/screens/settings/RoutingSettings.qml
        qml/screens/settings/PerAppSettings.qml
        qml/screens/settings/InboundsSettings.qml
        qml/screens/settings/AuthRows.qml
        qml/screens/settings/AdvancedSettings.qml
        qml/screens/settings/ConnectionPresets.qml
        qml/screens/settings/SubscriptionSettings.qml
        qml/screens/settings/PingSettings.qml
        qml/screens/settings/ResetSettings.qml
        qml/screens/settings/UrlSchemesSettings.qml
        qml/screens/settings/RoutingProfileRow.qml
        qml/screens/settings/RoutingProfileEditor.qml
        qml/screens/settings/RoutingRules.qml
        qml/screens/settings/RoutingListEditor.qml
        qml/screens/settings/RoutingTagPicker.qml
        qml/screens/settings/RoutingOwnerPage.qml
        qml/screens/RoutingDialogs.qml
        qml/screens/settings/ExcludedRoutes.qml
        qml/screens/SubscriptionOptionsDialog.qml
        qml/screens/StatisticsScreen.qml
        qml/screens/AboutScreen.qml
        qml/screens/DeviceDialog.qml
        qml/screens/AddScreen.qml
        qml/screens/AddConfigDialog.qml
        qml/screens/UpdateDialog.qml
        qml/screens/UpdateGateDialog.qml
        qml/screens/ConflictDialog.qml
        qml/screens/ClockDialog.qml
        qml/screens/ServerDeadDialog.qml
        qml/screens/PortBusyDialog.qml
        qml/screens/ImportErrorDialog.qml
        qml/screens/InterceptionDialog.qml
        qml/screens/GeoBanner.qml
        qml/screens/GeoDownloadsDialog.qml
        qml/screens/ShareQrDialog.qml
        qml/screens/CrashReportDialog.qml
        qml/screens/CpuReportDialog.qml
        qml/screens/SendLogsDialog.qml
        qml/screens/ZoomOverlay.qml
        qml/screens/ServerEditorDialog.qml
        qml/screens/TrayMenu.qml
        qml/setup/SetupWindow.qml
    RESOURCES
        ${flag_files}
        ${promo_files}
        resources/memes/smirk.svg
        resources/limcore.png
)

if(NOT WIN32)
    # Linux's own files: the Inter typeface (no Segoe UI there), the generic program icon.
    qt_add_resources(LimCore linux_resources
        PREFIX /linux
        BASE ${LIMCORE_LINUX_DIR}/resources
        FILES
            ${LIMCORE_LINUX_DIR}/resources/fonts/InterVariable.ttf
            ${LIMCORE_LINUX_DIR}/resources/program.svg
    )
    # Colour emoji for names like "⚡Auto⚡" (Noto Color Emoji, OFL): Linux systems may have no
    # emoji font or a plain one that wins. Big: linked as data, not compiled as C++.
    qt_add_resources(LimCore linux_emoji
        PREFIX /linux
        BASE ${LIMCORE_LINUX_DIR}/resources
        BIG_RESOURCES
        FILES ${LIMCORE_LINUX_DIR}/resources/fonts/NotoColorEmoji.ttf
    )
    # The AppImage's tree (../linux/package.sh): the core apart from the binaries linuxdeploy
    # rewrites (a static Go program must stay as it is).
    install(TARGETS LimCore RUNTIME DESTINATION bin)
    install(FILES "${LIMCORE_CORE_EXE}" "${LIMCORE_SINGBOX_EXE}" "${LIMCORE_TUN2PROXY_EXE}" DESTINATION share/limcore
        PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE GROUP_READ GROUP_EXECUTE WORLD_READ WORLD_EXECUTE)
    install(FILES "${LIMCORE_RESOURCES_DIR}/geoip.dat" "${LIMCORE_RESOURCES_DIR}/geosite.dat" DESTINATION share/limcore)
endif()

enable_testing()
add_subdirectory(tests)
