package me.purainity.miuithemeextension

import me.purainity.miuithemeextension.dex.DexIndex
import me.purainity.miuithemeextension.dex.HostDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DexIndexTest {
    @Test
    fun rejectsMalformedDexHeaders() {
        listOf(ByteArray(0), ByteArray(112), byteArrayOf(100, 101, 120, 10)).forEach { bytes ->
            assertThrows(IllegalArgumentException::class.java) { DexIndex(bytes).methods("Lcom/") }
        }
    }

    @Test
    fun hostDiscoveryMatchesDrmByEitherStringSignature() {
        val resource = "Lcom/android/thememanager/basemodule/resource/model/Resource;"
        val result = $$"Lmiui/drm/DrmManager$DrmResult;"

        val byPrefix = DexIndex.MethodRef(
            owner = "Lcom/android/thememanager/controller/online/a;",
            name = "b",
            parameters = listOf(resource),
            returns = result,
            access = 0x1,
            strings = setOf("check rights isLegal: %s"),
        )
        val byTriple = byPrefix.copy(strings = setOf("theme", "ThemeManagerTag", "/system"))

        assertTrue(HostDiscovery.drm(byPrefix))
        assertTrue(HostDiscovery.drm(byTriple))
        assertFalse(HostDiscovery.drm(byPrefix.copy(access = 0x9)))
        assertFalse(HostDiscovery.drm(byPrefix.copy(owner = "Lcom/android/thememanager/other/a;")))
    }

    @Test
    fun hostDiscoveryMatchesLargeIconTask() {
        val valid = DexIndex.MethodRef(
            owner = "Lcom/android/thememanager/task/a;",
            name = "doInBackground",
            parameters = listOf("[Ljava/lang/Void;"),
            returns = "Ljava/lang/Boolean;",
            access = 0x1,
            strings = setOf("apply failed", "/data/system/theme/large_icons/", "default_large_icon_product_id"),
        )
        assertTrue(HostDiscovery.largeIcon(valid))
        assertFalse(HostDiscovery.largeIcon(valid.copy(access = 0x9)))
        assertFalse(HostDiscovery.largeIcon(valid.copy(parameters = emptyList())))
        assertFalse(HostDiscovery.largeIcon(valid.copy(strings = setOf("apply failed"))))
    }

    @Test
    fun discoveryCacheRoundTripsAndRejectsCorruptedEntries() {
        val entries = listOf(
            HostDiscovery.DiscoveredMethod(
                HostDiscovery.TargetType.DRM,
                DexIndex.MethodRef("La/b;", "c", listOf("Lp/R;"), "Lr/D;", 0, emptySet()),
            ),
            HostDiscovery.DiscoveredMethod(
                HostDiscovery.TargetType.LARGE_ICON,
                DexIndex.MethodRef("La/t;", "d", listOf("[Ljava/lang/Void;"), "Ljava/lang/Boolean;", 0, emptySet()),
            ),
        )
        val decoded = HostDiscovery.decodeCache(HostDiscovery.encodeCache(entries))
        assertEquals(entries.toSet(), decoded.toSet())
        assertThrows(IllegalArgumentException::class.java) {
            HostDiscovery.decodeCache(setOf("broken|line"))
        }
    }
}
