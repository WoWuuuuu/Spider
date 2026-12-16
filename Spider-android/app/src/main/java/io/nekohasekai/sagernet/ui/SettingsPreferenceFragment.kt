package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.app.ActivityCompat
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.Theme
import moe.matsuri.nb4a.ui.*

class SettingsPreferenceFragment : PreferenceFragmentCompat() {

    companion object {
        /** 只显示这些 PreferenceCategory（传 key，如 cat_general）。不传则显示完整设置。 */
        const val ARG_CATEGORIES = "categories"

        /** 在选中分类里进一步只显示这些 preference key。 */
        const val ARG_KEYS = "keys"
    }

    private lateinit var isProxyApps: SwitchPreference

    private lateinit var globalCustomConfig: EditConfigPreference

    /**
     * 五个跳转链接用的 FragmentManager。
     *
     * 必须是 **Activity 的**，不能用 `parentFragmentManager` —— 这个 Fragment 现在有两个宿主：
     *   1. `MainActivity` 的 `R.id.fragment_holder`（抽屉里的「设置」）；
     *   2. `TopologyFragment` 设置面板里的 `R.id.topology_panel_host`（childFragmentManager）。
     *
     * 情况 2 下 `parentFragmentManager` 指向面板的 child manager，而 `R.id.fragment_holder`
     * 不在那棵视图树里，`replace` 会直接抛「No view found for id 0x…」。
     * 情况 1 下两者本来就是同一个对象，所以换成 Activity 的**行为完全不变**。
     */
    private val linkFragmentManager get() = requireActivity().supportFragmentManager

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        listView.layoutManager = FixedLinearLayoutManager(listView)
    }

    private val reloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        needReload()
        true
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        DataStore.initGlobal()
        addPreferencesFromResource(R.xml.global_preferences)

        findPreference<Preference>("routingRulesLink")?.setOnPreferenceClickListener {
            linkFragmentManager.beginTransaction()
                .replace(R.id.fragment_holder, RouteFragment())
                .addToBackStack(null)
                .commit()
            true
        }

        findPreference<Preference>("backupAndToolsLink")?.setOnPreferenceClickListener {
            linkFragmentManager.beginTransaction()
                .replace(R.id.fragment_holder, ToolsFragment())
                .addToBackStack(null)
                .commit()
            true
        }

        findPreference<Preference>("systemLogsLink")?.setOnPreferenceClickListener {
            linkFragmentManager.beginTransaction()
                .replace(R.id.fragment_holder, LogcatFragment())
                .addToBackStack(null)
                .commit()
            true
        }

        findPreference<Preference>("clashDashboardLink")?.setOnPreferenceClickListener {
            linkFragmentManager.beginTransaction()
                .replace(R.id.fragment_holder, WebviewFragment())
                .addToBackStack(null)
                .commit()
            true
        }

        findPreference<Preference>("aboutLink")?.setOnPreferenceClickListener {
            linkFragmentManager.beginTransaction()
                .replace(R.id.fragment_holder, AboutFragment())
                .addToBackStack(null)
                .commit()
            true
        }

        // 主题已固定为 Hiddify 配色（不再提供主题选择器）
        val nightTheme = findPreference<SimpleMenuPreference>(Key.NIGHT_THEME)!!
        nightTheme.setOnPreferenceChangeListener { _, newTheme ->
            Theme.currentNightMode = (newTheme as String).toInt()
            Theme.applyNightTheme()
            true
        }
        val mixedPort = findPreference<EditTextPreference>(Key.MIXED_PORT)!!
        val serviceMode = findPreference<Preference>(Key.SERVICE_MODE)!!
        val allowAccess = findPreference<Preference>(Key.ALLOW_ACCESS)!!
        val appendHttpProxy = findPreference<SwitchPreference>(Key.APPEND_HTTP_PROXY)!!

        val showDirectSpeed = findPreference<SwitchPreference>(Key.SHOW_DIRECT_SPEED)!!
        val ipv6Mode = findPreference<Preference>(Key.IPV6_MODE)!!
        val trafficSniffing = findPreference<Preference>(Key.TRAFFIC_SNIFFING)!!

        val bypassLan = findPreference<SwitchPreference>(Key.BYPASS_LAN)!!
        val bypassLanInCore = findPreference<SwitchPreference>(Key.BYPASS_LAN_IN_CORE)!!

        val remoteDns = findPreference<EditTextPreference>(Key.REMOTE_DNS)!!
        val directDns = findPreference<EditTextPreference>(Key.DIRECT_DNS)!!
        val enableDnsRouting = findPreference<SwitchPreference>(Key.ENABLE_DNS_ROUTING)!!
        val enableFakeDns = findPreference<SwitchPreference>(Key.ENABLE_FAKEDNS)!!

        val logLevel = findPreference<LongClickListPreference>(Key.LOG_LEVEL)!!
        val mtu = findPreference<MTUPreference>(Key.MTU)!!
        globalCustomConfig = findPreference(Key.GLOBAL_CUSTOM_CONFIG)!!
        globalCustomConfig.useConfigStore(Key.GLOBAL_CUSTOM_CONFIG)

        logLevel.dialogLayoutResource = R.layout.layout_loglevel_help
        logLevel.setOnPreferenceChangeListener { _, _ ->
            needRestart()
            true
        }
        logLevel.setOnLongClickListener {
            if (context == null) return@setOnLongClickListener true

            val view = EditText(context).apply {
                inputType = EditorInfo.TYPE_CLASS_NUMBER
                var size = DataStore.logBufSize
                if (size == 0) size = 50
                setText(size.toString())
            }

            MaterialAlertDialogBuilder(requireContext()).setTitle("Log buffer size (kb)")
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    DataStore.logBufSize = view.text.toString().toInt()
                    if (DataStore.logBufSize <= 0) DataStore.logBufSize = 50
                    needRestart()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        mixedPort.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)

        val autoInterval = findPreference<EditTextPreference>("autoSelectInterval")
        autoInterval?.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        autoInterval?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { pref ->
            val v = pref.text?.toIntOrNull()?.coerceAtLeast(1) ?: 10
            getString(R.string.auto_select_interval_summary, v)
        }
        autoInterval?.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, newValue ->
            val v = (newValue as? String)?.toIntOrNull()
            if (v == null || v < 1) {
                snackbar(R.string.auto_select_interval_invalid).show()
                false
            } else {
                needReload()
                true
            }
        }

        val metedNetwork = findPreference<Preference>(Key.METERED_NETWORK)!!
        if (Build.VERSION.SDK_INT < 28) {
            metedNetwork.remove()
        }
        isProxyApps = findPreference(Key.PROXY_APPS)!!
        isProxyApps.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            DataStore.proxyApps = enabled
            DataStore.dirty = true
            needReload()
            true
        }

        findPreference<Preference>("proxyAppsManageLink")?.setOnPreferenceClickListener {
            startActivity(Intent(activity, AppManagerActivity::class.java))
            true
        }

        val profileTrafficStatistics =
            findPreference<SwitchPreference>(Key.PROFILE_TRAFFIC_STATISTICS)!!
        val speedInterval = findPreference<SimpleMenuPreference>(Key.SPEED_INTERVAL)!!
        profileTrafficStatistics.isEnabled = speedInterval.value.toString() != "0"
        speedInterval.setOnPreferenceChangeListener { _, newValue ->
            profileTrafficStatistics.isEnabled = newValue.toString() != "0"
            needReload()
            true
        }

        serviceMode.setOnPreferenceChangeListener { _, _ ->
            if (DataStore.serviceState.started) SagerNet.stopService()
            true
        }

        val tunImplementation = findPreference<SimpleMenuPreference>(Key.TUN_IMPLEMENTATION)!!
        val resolveDestination = findPreference<SwitchPreference>(Key.RESOLVE_DESTINATION)!!
        val acquireWakeLock = findPreference<SwitchPreference>(Key.ACQUIRE_WAKE_LOCK)!!
        val enableClashAPI = findPreference<SwitchPreference>(Key.ENABLE_CLASH_API)!!
        val clashDashboard = findPreference<Preference>("clashDashboardLink")
        clashDashboard?.isVisible = DataStore.enableClashAPI

        enableClashAPI.setOnPreferenceChangeListener { _, newValue ->
            clashDashboard?.isVisible = newValue as Boolean
            /* 这里原来还有一句 `refreshNavMenu(newValue)` —— 开关抽屉里「流量」那一项用的。
               抽屉 2026-09-16 删掉了，那个回调也一起删了。
               新主页的 ① 层在 `onStart` 里重新读 `DataStore.enableClashAPI`，不需要额外通知。 */
            needReload()
            true
        }

        mixedPort.onPreferenceChangeListener = reloadListener
        appendHttpProxy.onPreferenceChangeListener = reloadListener
        showDirectSpeed.onPreferenceChangeListener = reloadListener
        trafficSniffing.onPreferenceChangeListener = reloadListener
        bypassLan.onPreferenceChangeListener = reloadListener
        bypassLanInCore.onPreferenceChangeListener = reloadListener
        mtu.onPreferenceChangeListener = reloadListener

        enableFakeDns.onPreferenceChangeListener = reloadListener
        remoteDns.onPreferenceChangeListener = reloadListener
        directDns.onPreferenceChangeListener = reloadListener
        enableDnsRouting.onPreferenceChangeListener = reloadListener

        ipv6Mode.onPreferenceChangeListener = reloadListener
        allowAccess.onPreferenceChangeListener = reloadListener

        resolveDestination.onPreferenceChangeListener = reloadListener
        tunImplementation.onPreferenceChangeListener = reloadListener
        acquireWakeLock.onPreferenceChangeListener = reloadListener
        globalCustomConfig.onPreferenceChangeListener = reloadListener

        applyCategoryFilter()
    }

    /** 设置主页的 10 个分组共用这一份真实设置项，但每组只露出属于自己的那几项。 */
    private fun applyCategoryFilter() {
        val categories = arguments?.getStringArray(ARG_CATEGORIES)?.toSet() ?: return
        val keys = arguments?.getStringArray(ARG_KEYS)?.toSet()
        val screen = preferenceScreen ?: return
        for (i in 0 until screen.preferenceCount) {
            val pref = screen.getPreference(i)
            if (pref.key !in categories) {
                pref.isVisible = false
                continue
            }
            if (keys != null && pref is PreferenceCategory) {
                for (j in 0 until pref.preferenceCount) {
                    val child = pref.getPreference(j)
                    if (child.key !in keys) child.isVisible = false
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (::isProxyApps.isInitialized) {
            isProxyApps.isChecked = DataStore.proxyApps
        }
        if (::globalCustomConfig.isInitialized) {
            globalCustomConfig.notifyChanged()
        }
    }

}