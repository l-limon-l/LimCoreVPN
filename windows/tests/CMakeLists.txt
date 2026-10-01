# Ports of the Kotlin unit tests (shared/src/test), so the C++ logic keeps the same behaviour.
function(limcore_test name)
    qt_add_executable(${name} ${name}.cpp)
    target_link_libraries(${name} PRIVATE limcore_logic Qt6::Test)
    add_test(NAME ${name} COMMAND ${name})
endfunction()

limcore_test(tst_sharelinks)
limcore_test(tst_subscriptions)
limcore_test(tst_configbuilder)
limcore_test(tst_routing)
