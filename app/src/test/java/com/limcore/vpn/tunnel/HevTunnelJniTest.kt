package com.limcore.vpn.tunnel

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * hev's JNI_OnLoad registers every entry of native_methods[] on HevTunnel; a single
 * missing or mistyped method makes System.loadLibrary fail and the VPN crash.
 */
class HevTunnelJniTest {

    @Test
    fun `declares exactly the natives hev registers`() {
        // The build copy with LimCore's hooks (prepareHevSources), which is what gets compiled.
        val source = File(System.getProperty("user.dir"), "build/hev-socks5-tunnel/src/hev-jni.c").readText()
        val table = source.substringAfter("native_methods[] = {").substringBefore("};")
        val registered = Regex("""\{\s*"(\w+)",\s*"([^"]+)"""").findAll(table)
            .associate { it.groupValues[1] to it.groupValues[2] }

        // Loading the class without initializing it doesn't load the native library.
        val klass = Class.forName(HevTunnel::class.java.name, false, javaClass.classLoader)
        val declared = klass.declaredMethods.filter { Modifier.isNative(it.modifiers) }
            .associate { it.name to jniSignature(it) }

        assertEquals(registered, declared)
    }

    private fun jniSignature(method: Method) =
        method.parameterTypes.joinToString("", "(", ")") { descriptor(it) } + descriptor(method.returnType)

    private fun descriptor(type: Class<*>): String = when {
        type == Void.TYPE -> "V"
        type == java.lang.Boolean.TYPE -> "Z"
        type == Integer.TYPE -> "I"
        type == java.lang.Long.TYPE -> "J"
        type.isArray -> "[" + descriptor(type.componentType!!)
        else -> "L" + type.name.replace('.', '/') + ";"
    }
}
