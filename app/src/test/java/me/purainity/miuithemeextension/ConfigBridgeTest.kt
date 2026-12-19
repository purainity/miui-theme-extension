package me.purainity.miuithemeextension

import me.purainity.miuithemeextension.config.ConfigBridgeContract
import me.purainity.miuithemeextension.config.ConfigFileStore
import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.Setting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ConfigBridgeTest {
    @Test
    fun authorizationRestrictsWriteToModuleAndReadToModuleAndAppHosts() {
        assertTrue(ConfigBridgeContract.canRead(setOf(ConfigBridgeContract.MODULE_PACKAGE)))
        assertTrue(ConfigBridgeContract.canWrite(setOf(ConfigBridgeContract.MODULE_PACKAGE)))

        ConfigBridgeContract.APP_HOSTS.forEach { host ->
            assertTrue(ConfigBridgeContract.canRead(setOf(host)))
            assertFalse(ConfigBridgeContract.canWrite(setOf(host)))
        }

        listOf(emptySet(), setOf("com.eltavine.duckdetector"), setOf("com.example.other")).forEach { caller ->
            assertFalse(ConfigBridgeContract.canRead(caller))
            assertFalse(ConfigBridgeContract.canWrite(caller))
        }
    }

    @Test
    fun fileStorePersistsAtomicallyAndFailsClosedWhenMissing() {
        val dir = Files.createTempDirectory("mte-config").toFile()
        try {
            val file = File(dir, "sub/config.properties")
            val store = ConfigFileStore(file)

            assertEquals(ModuleConfig(), store.read())

            val expected = ModuleConfig(
                version = 5L,
                values = Setting.entries.associateWith { it == Setting.MASTER || it == Setting.LARGE_ICONS },
            )
            assertTrue(store.write(expected))
            assertTrue(file.isFile)
            assertFalse(File(file.path + ".tmp").exists())
            assertEquals(expected, store.read())

            // 文件损坏或包含非法数值时回退默认值（fail-closed）
            file.writeText("revision=not_a_number\nmaster_enabled=invalid\n")
            val fallback = store.read()
            assertEquals(0L, fallback.version)
            assertFalse(fallback[Setting.MASTER])
        } finally {
            dir.deleteRecursively()
        }
    }
}
