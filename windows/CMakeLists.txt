# LimCore for Windows: C++ / Qt 6 / QML (the interface and the logic), talking to the Go core
# (limcore-core.exe, native/libcore/cmd/limcore-core) and its Windows service.
cmake_minimum_required(VERSION 3.24)

project(LimCore VERSION 2.4.8 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt6 6.8 REQUIRED COMPONENTS Core Gui Network Qml Quick QuickControls2 Svg Widgets Test)

qt_standard_project_setup(REQUIRES 6.8)

# Logic without any UI: models, parsers, the Xray config builder, the core client. Linked into
# the app and into the tests.
add_library(limcore_logic STATIC
    src/data/Models.h src/data/Models.cpp
    src/data/RoutingProfile.h src/data/RoutingProfile.cpp
    src/data/Settings.h src/data/Settings.cpp
    src/data/ProviderHeaders.h src/data/ProviderHeaders.cpp
    src/data/ProfileRepository.h src/data/ProfileRepository.cpp
    src/data/TrafficStats.h src/data/TrafficStats.cpp
    src/data/ConnectionOptions.h src/data/ConnectionOptions.cpp
    src/data/DeepLink.h src/data/DeepLink.cpp
    src/parser/ShareUrl.h src/parser/ShareUrl.cpp
    src/parser/ShareLinkParser.h src/parser/ShareLinkParser.cpp
    src/parser/SubscriptionParser.h src/parser/SubscriptionParser.cpp
    src/xray/XrayConfigBuilder.h src/xray/XrayConfigBuilder.cpp
    src/xray/ServerResolver.h src/xray/ServerResolver.cpp
    src/vpn/Ipv4Routes.h src/vpn/Ipv4Routes.cpp
    src/core/AppPaths.h src/core/AppPaths.cpp
    src/core/AppLog.h src/core/AppLog.cpp
    src/core/Lang.h src/core/Lang.cpp
    src/core/CoreClient.h src/core/CoreClient.cpp
    src/core/ServiceManager.h src/core/ServiceManager.cpp
    src/core/ConnectionManager.h src/core/ConnectionManager.cpp
    src/core/Pinger.h src/core/Pinger.cpp
    src/core/Updater.h src/core/Updater.cpp
    src/core/Promo.h src/core/Promo.cpp
    src/system/WindowsSystem.h src/system/WindowsSystem.cpp
    src/system/SystemProxy.h src/system/SystemProxy.cpp
    src/system/SingleInstance.h src/system/SingleInstance.cpp
)
target_include_directories(limcore_logic PUBLIC src)
target_link_libraries(limcore_logic PUBLIC Qt6::Core Qt6::Network Qt6::Qml wininet shell32 advapi32)
target_compile_definitions(limcore_logic PUBLIC UNICODE _UNICODE NOMINMAX WIN32_LEAN_AND_MEAN LIMCORE_VERSION="${PROJECT_VERSION}")

# Lucide icons, their morphing and the orb: drawn by C++ for QML, tested on their own.
add_library(limcore_icons STATIC
    src/ui/Icons.h src/ui/Icons.cpp src/ui/IconPaths.cpp
)
target_include_directories(limcore_icons PUBLIC src)
target_link_libraries(limcore_icons PUBLIC Qt6::Core Qt6::Gui)

include(cmake/CoreFiles.cmake)

qt_add_executable(LimCore WIN32
    src/main.cpp
    src/app/AppController.h src/app/AppController.cpp
    src/app/AppIconProvider.h src/app/AppIconProvider.cpp
    src/app/WindowChrome.h src/app/WindowChrome.cpp
    src/app/ServerListModel.h src/app/ServerListModel.cpp
    src/app/Tray.h src/app/Tray.cpp
    src/app/SelfTest.h src/app/SelfTest.cpp
    src/app/Setup.h src/app/Setup.cpp
    resources/limcore.rc
)
add_dependencies(LimCore limcore_core)
target_include_directories(LimCore PRIVATE src src/ui)
target_link_libraries(LimCore PRIVATE limcore_logic limcore_icons
    Qt6::Gui Qt6::GuiPrivate Qt6::Qml Qt6::Quick Qt6::QuickControls2 Qt6::Svg Qt6::Widgets Qt6::Test dwmapi ole32 oleaut32 uuid)

# The installer: the stub that unpacks the app and runs its LimCore.exe --setup (setup/SetupStub.cpp,
# also Uninstall.exe), and limcore-pack, which appends the app to it (package.ps1). The stub
# carries its own C runtime: it runs before anything is installed.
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

file(GLOB flag_files RELATIVE "${CMAKE_CURRENT_SOURCE_DIR}" CONFIGURE_DEPENDS resources/flags/*.svg)
file(GLOB promo_files RELATIVE "${CMAKE_CURRENT_SOURCE_DIR}" CONFIGURE_DEPENDS resources/promo/*.svg)

set_source_files_properties(qml/Theme.qml PROPERTIES QT_QML_SINGLETON_TYPE TRUE)

qt_add_qml_module(LimCore
    URI LimCore
    SOURCES
        src/ui/MorphIcon.h src/ui/MorphIcon.cpp
        src/ui/FlagIcon.h src/ui/FlagIcon.cpp
    QML_FILES
        qml/Main.qml
        qml/Theme.qml
        qml/Format.js
        qml/Palette.js
        qml/components/Page.qml
        qml/components/SectionLabel.qml
        qml/components/Group.qml
        qml/components/RowDivider.qml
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
        qml/components/PrimaryButton.qml
        qml/components/SecondaryButton.qml
        qml/components/IconButton.qml
        qml/components/TextAction.qml
        qml/components/AppMenu.qml
        qml/components/MenuEntry.qml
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
        qml/screens/settings/SubscriptionSettings.qml
        qml/screens/settings/PingSettings.qml
        qml/screens/settings/ResetSettings.qml
        qml/screens/settings/UrlSchemesSettings.qml
        qml/screens/settings/RoutingEditor.qml
        qml/screens/settings/ExcludedRoutes.qml
        qml/screens/SubscriptionOptionsDialog.qml
        qml/screens/StatisticsScreen.qml
        qml/screens/LogsScreen.qml
        qml/screens/AboutScreen.qml
        qml/screens/DeviceDialog.qml
        qml/screens/AddScreen.qml
        qml/screens/AddConfigDialog.qml
        qml/screens/UpdateDialog.qml
        qml/screens/ConflictDialog.qml
        qml/screens/ServerEditorDialog.qml
        qml/screens/TrayMenu.qml
        qml/setup/SetupWindow.qml
    RESOURCES
        ${flag_files}
        ${promo_files}
        resources/limcore.png
)

enable_testing()
add_subdirectory(tests)
