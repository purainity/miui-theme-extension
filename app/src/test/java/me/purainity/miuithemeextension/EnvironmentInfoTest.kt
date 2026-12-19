package me.purainity.miuithemeextension

import me.purainity.miuithemeextension.ui.EnvironmentInfo
import me.purainity.miuithemeextension.ui.HostPackage
import org.junit.Assert.assertEquals
import org.junit.Test

class EnvironmentInfoTest {
    private val strings = mapOf(
        R.string.module_version to "模块版本",
        R.string.device_model to "设备型号",
        R.string.android_version to "系统版本",
        R.string.miui_version to "MIUI 版本",
        R.string.xposed_api_version to "Xposed API 版本",
        R.string.host_theme to "主题壁纸",
        R.string.host_assistant to "智能助理",
        R.string.host_home to "系统桌面",
        R.string.version_format to $$"%1$s (%2$d)",
        R.string.model_format to $$"%1$s (%2$s)",
        R.string.android_format to $$"Android %1$s (API %2$d)",
        R.string.not_installed to "未安装",
        R.string.unknown_version to "无法读取",
        R.string.not_detected to "未检测到",
    )

    private fun buildInfo(
        marketName: String = "",
        xposedApi: String? = "101",
        hostLookup: (String) -> HostPackage? = { null },
    ) = EnvironmentInfo(
        resolve = { strings.getValue(it) },
        format = { id, args -> String.format(strings.getValue(id), *args) },
        moduleVersionName = "1.1",
        moduleVersionCode = 2L,
        androidRelease = "13",
        androidSdk = 33,
        miuiVersion = "V14.0.8.0",
        xposedApiVersion = xposedApi,
        systemProperty = { if (it == "ro.product.marketname") marketName else "" },
        fallbackModel = "22081212C",
        device = "diting",
        hostLookup = hostLookup,
    )

    @Test
    fun formatsDeviceModelAndXposedFallback() {
        val withMarket = buildInfo(marketName = "Redmi K50 Ultra", xposedApi = null).entries()
        assertEquals(8, withMarket.size)
        assertEquals("Redmi K50 Ultra (diting)", withMarket[1].value)
        assertEquals("未检测到", withMarket[4].value)

        val fallback = buildInfo(marketName = "  ").entries()
        assertEquals("22081212C (diting)", fallback[1].value)
    }

    @Test
    fun handlesMissingAndUnreadableHostPackages() {
        assertEquals("未安装", buildInfo().entries()[5].value)
        assertEquals("无法读取", buildInfo(hostLookup = { throw SecurityException() }).entries()[5].value)
        assertEquals("无法读取 (10)", buildInfo(hostLookup = { HostPackage(null, 10L) }).entries()[5].value)
        assertEquals("4.2.6.7 (4020607)", buildInfo(hostLookup = { HostPackage("4.2.6.7", 4020607L) }).entries()[5].value)
    }
}
