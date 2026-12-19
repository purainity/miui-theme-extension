package me.purainity.miuithemeextension

import android.view.View
import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.DiagnosticLog
import me.purainity.miuithemeextension.hook.core.ReversibleMutationJournal
import me.purainity.miuithemeextension.hook.core.WeakIdentityMap
import me.purainity.miuithemeextension.hook.theme.FeedBinding
import me.purainity.miuithemeextension.hook.theme.OwnedRightsFiles
import me.purainity.miuithemeextension.hook.widget.WidgetBadgeVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HookRuntimeTest {
    private class DummyProduct
    private class ProductWrapper(@Suppress("unused") val item: DummyProduct)
    private class Unrelated(@Suppress("unused") val text: String)

    @Test
    fun mutationJournalRecordsOncePerIdentityAndRestoresWhenDisabled() {
        val journal = ReversibleMutationJournal()
        val target = Any()
        var restores = 0
        val on = ModuleConfig(values = mapOf(Setting.MASTER to true, Setting.RESOURCES to true))

        assertTrue(journal.record(target, "prod-1", ResourceKind.STANDARD) { restores++ })
        assertFalse(journal.record(target, "prod-1", ResourceKind.STANDARD) { restores++ })

        journal.restoreDisabled(on)
        assertEquals(0, restores)

        journal.restoreDisabled(ModuleConfig())
        assertEquals(1, restores)

        // 还原后允许再次记录
        assertTrue(journal.record(target, "prod-1", ResourceKind.STANDARD) { restores++ })
    }

    @Test
    fun ownedRightsFilesOnlyDeletesEmptyModuleCreatedFiles() {
        val root = Files.createTempDirectory("mte-rights").toFile()
        try {
            val folder = File(root, "rights").apply { mkdirs() }
            val journal = File(root, "journal")
            val existing = File(folder, "existing-largeicons.mra").apply { writeText("") }

            val manager = OwnedRightsFiles(folder, journal)
            assertFalse(manager.prepare("existing") { true })
            assertTrue(manager.prepare("owned") { true })
            assertTrue(manager.prepare("populated") { true })
            assertFalse(manager.prepare("disabled") { false })
            File(folder, "populated-largeicons.mra").writeText("real rights")

            OwnedRightsFiles(folder, journal).cleanup()

            assertTrue(existing.exists())
            assertFalse(File(folder, "owned-largeicons.mra").exists())
            assertEquals("real rights", File(folder, "populated-largeicons.mra").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun widgetBadgeVisibilityHidesOnlyVisibleAndTracksLatestRequest() {
        val visibility = WidgetBadgeVisibility()
        val badge = Any()

        assertEquals(View.GONE, visibility.intercept(badge, View.VISIBLE, hidden = true))
        assertEquals(View.INVISIBLE, visibility.intercept(badge, View.INVISIBLE, hidden = true))
        assertEquals(View.INVISIBLE, visibility.snapshot().single().second)
        assertEquals(View.VISIBLE, visibility.intercept(badge, View.VISIBLE, hidden = false))
    }

    @Test
    fun feedBindingMatchesDirectAndWrappedProductParameters() {
        val product = DummyProduct::class.java
        val direct = FeedBinding.productSlot(arrayOf(product, Int::class.javaPrimitiveType!!, Int::class.javaObjectType), product)
        assertEquals(0, direct?.first)
        assertNull(direct?.second)

        val wrapped = FeedBinding.productSlot(arrayOf(ProductWrapper::class.java, Int::class.javaPrimitiveType!!), product)
        assertEquals(0, wrapped?.first)
        assertEquals(ProductWrapper::class.java.getDeclaredField("item"), wrapped?.second)

        assertNull(FeedBinding.productSlot(emptyArray(), product))
        assertNull(FeedBinding.productSlot(arrayOf(product, Unrelated::class.java), product))
        assertNull(FeedBinding.productSlot(arrayOf(Unrelated::class.java, Int::class.javaPrimitiveType!!), product))
    }

    @Test
    fun weakIdentityMapDistinguishesValueEqualInstances() {
        data class Item(val id: Int)
        val first = Item(1)
        val second = Item(1)
        val map = WeakIdentityMap<String>()
        map[first] = "a"
        assertEquals("a", map[first])
        assertNull(map[second])
    }

    @Test
    fun diagnosticLogDeduplicatesOmitsMessagesAndRethrowsFatal() {
        val lines = mutableListOf<String>()
        val log = DiagnosticLog(lines::add, maxErrors = 2)

        log.info("android", "ready")
        log.error("com.android.thememanager", "drm", "after", IllegalStateException("secret_id"))
        log.error("com.android.thememanager", "drm", "after", IllegalStateException("another"))
        log.error("com.miui.home", "widget", "before", IllegalArgumentException())
        log.error("android", "overflow", "install", IllegalStateException())

        assertEquals("[MIUIThemeExtension][I][android] ready", lines[0])
        assertTrue(lines[1].startsWith("[MIUIThemeExtension][E][com.android.thememanager] Failure: phase=after point=drm type=java.lang.IllegalStateException"))
        assertFalse(lines[1].contains("secret_id"))
        assertEquals(4, lines.size)
        assertTrue(lines.last().contains("limit=2"))

        assertThrows(OutOfMemoryError::class.java) {
            log.error("android", "oom", "before", OutOfMemoryError())
        }
    }
}
