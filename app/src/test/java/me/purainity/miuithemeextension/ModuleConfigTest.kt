package me.purainity.miuithemeextension

import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.ResourcePolicy
import me.purainity.miuithemeextension.config.Setting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleConfigTest {
    @Test
    fun defaultsAndMasterGate() {
        val defaultConfig = ModuleConfig()
        assertFalse(defaultConfig[Setting.MASTER])
        assertTrue(defaultConfig[Setting.THIRD_THEME])
        assertTrue(defaultConfig[Setting.PAID_BADGES])
        assertTrue(defaultConfig[Setting.WIDGET_BADGES])
        assertTrue(defaultConfig[Setting.ADS])
        assertFalse(defaultConfig[Setting.RESOURCES])
        assertFalse(defaultConfig[Setting.LARGE_ICONS])
        assertFalse(defaultConfig[Setting.WIDGETS])
        assertFalse(defaultConfig[Setting.HIDE_ICON])

        Setting.entries.forEach { setting ->
            assertFalse(defaultConfig.enabled(setting))
            assertEquals(setting == Setting.MASTER, defaultConfig.interactive(setting))
        }
    }

    @Test
    fun dependentSwitchesRespectParentsAndKeepStoredValues() {
        val blockedResources = ModuleConfig(
            values = mapOf(
                Setting.MASTER to true,
                Setting.THIRD_THEME to false,
                Setting.RESOURCES to true,
                Setting.PAID_BADGES to true,
            ),
        )
        assertFalse(blockedResources.enabled(Setting.RESOURCES))
        assertFalse(blockedResources.interactive(Setting.RESOURCES))
        assertFalse(blockedResources.enabled(Setting.PAID_BADGES))
        assertFalse(blockedResources.interactive(Setting.PAID_BADGES))
        assertTrue(blockedResources[Setting.RESOURCES])
        assertTrue(blockedResources[Setting.PAID_BADGES])

        val largeIconsOnly = ModuleConfig(
            values = mapOf(
                Setting.MASTER to true,
                Setting.LARGE_ICONS to true,
                Setting.PAID_BADGES to true,
            ),
        )
        assertFalse(largeIconsOnly.enabled(Setting.PAID_BADGES))
        assertFalse(largeIconsOnly.interactive(Setting.PAID_BADGES))

        val widgetsEnabled = ModuleConfig(
            values = mapOf(
                Setting.MASTER to true,
                Setting.WIDGETS to true,
            ),
        )
        assertTrue(widgetsEnabled.enabled(Setting.WIDGET_BADGES))
        assertTrue(widgetsEnabled.interactive(Setting.WIDGET_BADGES))
    }

    @Test
    fun resourceClassificationAndPriorityOrder() {
        listOf("largeicons", "Largeicon", "large_icons").forEach {
            assertEquals(ResourceKind.LARGE_ICON, ResourcePolicy.kind(it))
        }
        listOf("maml", "widget", "widget_suit", "spwallpaper", "splockscreen", "spaod", "SuperWallpaper").forEach {
            assertEquals(ResourceKind.MAML, ResourcePolicy.kind(it))
        }
        listOf(
            "theme", "hybrid", "fonts", "wallpaper", "videowallpaper", "miwallpaper",
            "lockscreen", "lockstyle", "icons", "aod", "ringtone", "mmsringtone",
            "notification", "alarm", "bootaudio", "audioeffect",
        ).forEach {
            assertEquals(ResourceKind.STANDARD, ResourcePolicy.kind(it))
        }
        listOf("", "unknown", "framework-res", "launcher", "statusbar", "clock_1x2", "HOVER").forEach {
            assertEquals(ResourceKind.UNSUPPORTED, ResourcePolicy.kind(it))
        }
    }

    @Test
    fun allowsEnforcesProbeProtectionAndCategoryIsolation() {
        val gates = mapOf(
            ResourceKind.STANDARD to Setting.RESOURCES,
            ResourceKind.LARGE_ICON to Setting.LARGE_ICONS,
            ResourceKind.MAML to Setting.WIDGETS,
        )
        for ((kind, setting) in gates) {
            val config = ModuleConfig(values = mapOf(Setting.MASTER to true, setting to true))
            for (other in ResourceKind.entries) {
                assertEquals(kind == other, ResourcePolicy.allows(config, "prod-001", other))
            }
            assertFalse(ResourcePolicy.allows(config, null, kind))
            assertFalse(ResourcePolicy.allows(config, "", kind))
            assertFalse(ResourcePolicy.allows(config, "   ", kind))
        }
    }

    @Test
    fun safeProductIdRejectsPathTraversalAndControlChars() {
        assertTrue(ResourcePolicy.safeProductId("9d57-12345_abc"))
        listOf("", " ", ".", "..", "../x", "a/b", "a\\b", "a\u0000b", "x".repeat(181)).forEach {
            assertFalse(ResourcePolicy.safeProductId(it))
        }
    }
}
