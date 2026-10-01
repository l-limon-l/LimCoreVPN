# LimCore for Windows: C++ / Qt 6 / QML (the interface and the logic), talking to the Go core
# (limcore-core.exe, native/libcore/cmd/limcore-core) and its Windows service.
cmake_minimum_required(VERSION 3.24)

project(LimCore VERSION 2.0.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt6 6.8 REQUIRED COMPONENTS Core Gui Network Qml Quick QuickControls2 Svg Test)

qt_standard_project_setup(REQUIRES 6.8)

# Logic without any UI: models, parsers, the Xray config builder, the core client. Linked into
# the app and into the tests.
add_library(limcore_logic STATIC
    src/data/Models.h src/data/Models.cpp
    src/data/RoutingProfile.h src/data/RoutingProfile.cpp
    src/data/Settings.h src/data/Settings.cpp
    src/data/ProviderHeaders.h src/data/ProviderHeaders.cpp
    src/data/ProfileRepository.h src/data/ProfileRepository.cpp
    src/parser/ShareUrl.h src/parser/ShareUrl.cpp
    src/parser/ShareLinkParser.h src/parser/ShareLinkParser.cpp
    src/parser/SubscriptionParser.h src/parser/SubscriptionParser.cpp
    src/xray/XrayConfigBuilder.h src/xray/XrayConfigBuilder.cpp
)
target_include_directories(limcore_logic PUBLIC src)
target_link_libraries(limcore_logic PUBLIC Qt6::Core Qt6::Network Qt6::Qml)
target_compile_definitions(limcore_logic PUBLIC LIMCORE_VERSION="${PROJECT_VERSION}")

qt_add_executable(LimCore WIN32
    src/main.cpp
)
target_link_libraries(LimCore PRIVATE limcore_logic Qt6::Gui Qt6::Qml Qt6::Quick Qt6::QuickControls2 Qt6::Svg)

qt_add_qml_module(LimCore
    URI LimCore
    QML_FILES
        qml/Main.qml
)

enable_testing()
add_subdirectory(tests)
