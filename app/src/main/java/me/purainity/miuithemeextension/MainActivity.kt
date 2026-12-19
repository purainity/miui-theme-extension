package me.purainity.miuithemeextension

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import me.purainity.miuithemeextension.config.ConfigStore
import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.databinding.ActivityMainBinding
import me.purainity.miuithemeextension.databinding.ItemSettingRowBinding
import me.purainity.miuithemeextension.ui.EnvironmentInfo
import me.purainity.miuithemeextension.ui.HostPackage
import me.purainity.miuithemeextension.ui.IconHider
import me.purainity.miuithemeextension.ui.applySystemBarInsets

/** 模块配置首页：激活与系统框架状态、版本信息、功能开关与关于入口 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var store: ConfigStore
    private lateinit var iconHider: IconHider
    private lateinit var rows: List<SettingRow>
    private var bindingValues = false

    private data class SettingRow(
        val setting: Setting,
        val row: ItemSettingRowBinding,
        val icon: Int,
        val label: Int,
        val summaryRes: Int,
    ) {
        val container: View get() = row.root
        val iconView: ImageView get() = row.rowIcon
        val title: TextView get() = row.rowTitle
        val summary: TextView get() = row.rowSummary
        val control: MaterialSwitch get() = row.rowSwitch
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()

        store = ConfigStore(this)
        iconHider = IconHider(packageManager, ComponentName(this, "$packageName.Launcher"))
        rows = listOf(
            SettingRow(Setting.MASTER, binding.masterRow, R.drawable.ic_power_settings_new, R.string.master_label, R.string.master_summary),
            SettingRow(Setting.THIRD_THEME, binding.thirdThemeRow, R.drawable.ic_palette, R.string.third_theme_label, R.string.third_theme_summary),
            SettingRow(Setting.RESOURCES, binding.resourcesRow, R.drawable.ic_lock_open, R.string.resources_label, R.string.resources_summary),
            SettingRow(Setting.PAID_BADGES, binding.paidBadgesRow, R.drawable.ic_money_off, R.string.paid_badges_label, R.string.paid_badges_summary),
            SettingRow(Setting.LARGE_ICONS, binding.largeIconsRow, R.drawable.ic_apps, R.string.large_icons_label, R.string.large_icons_summary),
            SettingRow(Setting.WIDGETS, binding.widgetsRow, R.drawable.ic_widgets, R.string.widgets_label, R.string.widgets_summary),
            SettingRow(Setting.WIDGET_BADGES, binding.widgetBadgesRow, R.drawable.ic_money_off, R.string.widget_badges_label, R.string.widget_badges_summary),
            SettingRow(Setting.ADS, binding.adsRow, R.drawable.ic_ad_off, R.string.ads_label, R.string.ads_summary),
            SettingRow(Setting.HIDE_ICON, binding.hideIconRow, R.drawable.ic_visibility_off, R.string.hide_icon_label, R.string.hide_icon_summary),
        )

        rows.forEach { row ->
            row.iconView.setImageResource(row.icon)
            row.title.setText(row.label)
            row.summary.setText(row.summaryRes)
            row.container.setOnClickListener { if (row.control.isEnabled) row.control.performClick() }
            row.control.setOnCheckedChangeListener { _, checked ->
                if (!bindingValues) onToggle(row.setting, checked)
            }
        }

        binding.aboutRow.icon.setImageResource(R.drawable.ic_info)
        binding.aboutRow.title.setText(R.string.about)
        binding.aboutRow.subtitle.visibility = View.GONE
        binding.aboutRow.trailingIcon.setImageResource(R.drawable.ic_chevron)
        binding.aboutRow.root.isFocusable = true
        binding.aboutRow.root.setOnClickListener { startActivity(Intent(this, AboutActivity::class.java)) }

        renderEnvironment()
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    private fun onToggle(setting: Setting, checked: Boolean) {
        val old = store.read()[setting]
        if (!store.write(setting, checked)) {
            toast(R.string.save_failed)
        } else if (setting == Setting.HIDE_ICON) {
            try {
                iconHider.apply(checked)
            } catch (_: Exception) {
                store.write(setting, old)
                toast(R.string.icon_failed)
            }
        }
        refreshState()
    }

    private fun refreshState() {
        val synced = store.syncOnOpen()
        renderSettings(synced.config)
        renderActivation(synced.bridgeReady)
    }

    private fun renderSettings(initialConfig: ModuleConfig) {
        bindingValues = true
        try {
            val hidden = iconHider.hidden()
            var config = initialConfig
            if (hidden != config[Setting.HIDE_ICON]) {
                store.write(Setting.HIDE_ICON, hidden)
                config = store.read()
            }
            rows.forEach { row ->
                row.control.isChecked = if (row.setting == Setting.HIDE_ICON) hidden else config[row.setting]
                row.control.isEnabled = config.interactive(row.setting)
                row.container.isClickable = row.control.isEnabled
            }
        } finally {
            bindingValues = false
        }
    }

    /** 三态激活卡片：未激活 / 模块已激活但系统框架未就绪 / 已激活 */
    private fun renderActivation(bridgeReady: Boolean) {
        val active = ModuleStatus.isActive()
        val ready = active && bridgeReady
        val container = MaterialColors.getColor(
            binding.activationCard,
            if (ready) com.google.android.material.R.attr.colorPrimaryContainer
            else com.google.android.material.R.attr.colorErrorContainer,
        )
        val content = MaterialColors.getColor(
            binding.activationCard,
            if (ready) com.google.android.material.R.attr.colorOnPrimaryContainer
            else com.google.android.material.R.attr.colorOnErrorContainer,
        )
        val titleRes = when {
            !active -> R.string.inactive
            !bridgeReady -> R.string.framework_not_ready
            else -> R.string.active
        }
        val hintRes = when {
            !active -> R.string.inactive_hint
            !bridgeReady -> R.string.framework_not_ready_hint
            else -> R.string.active_hint
        }
        binding.activationCard.setCardBackgroundColor(container)
        binding.activation.setText(titleRes)
        binding.activationHint.setText(hintRes)
        binding.activation.setTextColor(content)
        binding.activationHint.setTextColor(content)
        binding.activationIcon.contentDescription = getString(titleRes)
        binding.activationIcon.setImageResource(if (ready) R.drawable.ic_status_active else R.drawable.ic_status_inactive)
        binding.activationIcon.imageTintList = ColorStateList.valueOf(content)
    }

    private fun renderEnvironment() {
        val info = EnvironmentInfo(
            resolve = { getString(it) },
            format = { id, args -> getString(id, *args) },
            moduleVersionName = BuildConfig.VERSION_NAME,
            moduleVersionCode = BuildConfig.VERSION_CODE.toLong(),
            androidRelease = Build.VERSION.RELEASE,
            androidSdk = Build.VERSION.SDK_INT,
            miuiVersion = Build.VERSION.INCREMENTAL,
            xposedApiVersion = ModuleStatus.xposedApiVersion()?.toString(),
            systemProperty = ::readSystemProperty,
            fallbackModel = Build.MODEL,
            device = Build.DEVICE,
            hostLookup = ::hostPackage,
        )
        val infoRows = listOf(
            binding.moduleVersionRow,
            binding.deviceModelRow,
            binding.androidVersionRow,
            binding.miuiVersionRow,
            binding.xposedApiRow,
            binding.hostThemeRow,
            binding.hostAssistantRow,
            binding.hostHomeRow,
        )
        info.entries().forEachIndexed { index, entry ->
            infoRows[index].rowLabel.setText(entry.label)
            infoRows[index].rowValue.text = entry.value
        }
    }

    private fun hostPackage(pkg: String): HostPackage? = try {
        val info = packageManager.getPackageInfo(pkg, 0)
        HostPackage(info.versionName, info.longVersionCode)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun readSystemProperty(name: String): String = try {
        ProcessBuilder("getprop", name).start().inputStream.bufferedReader().use { it.readLine().orEmpty().trim() }
    } catch (_: Exception) {
        ""
    }

    private fun toast(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
