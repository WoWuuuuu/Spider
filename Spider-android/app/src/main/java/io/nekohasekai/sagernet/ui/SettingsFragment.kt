package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutSettingsGroupItemBinding
import io.nekohasekai.sagernet.widget.ListListener

/**
 * 设置主页：Hiddify 风格的分组菜单（图标 + 标题 + 说明）。
 *
 * 分组按「用户想改什么」划分，不再把同一个功能拆到多个入口：
 *   - 订阅管理只保留在主页左上角 Spider，不在这里重复；
 *   - 链式代理是「分组 / 订阅」级别的配置（前置代理 / 落地代理），只在订阅编辑页里设置；
 *   - 路由组包含：路由规则、分应用代理、绕过局域网、嗅探、IPv6、规则数据源。
 *
 * 一级菜单的标题 / 说明字体与二级页面（androidx Preference）完全一致，
 * 样式见 TextAppearance.SagerNet.ItemTitle / ItemSummary。
 */
class SettingsFragment : ToolbarFragment(R.layout.layout_settings_home) {

    private lateinit var settingsList: RecyclerView

    data class Group(
        val title: String,
        val desc: String,
        val icon: Int,
        val target: Int,
    )

    private object Target {
        const val GENERAL = 1
        const val ROUTING = 2
        const val DNS = 3
        const val AUTO_SELECT = 4
        const val CONNECTION = 5
        const val ADVANCED = 6
        const val DIAGNOSTICS = 7
        const val ABOUT = 8
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setTransitionName(view, "settings_container")
        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.settings)

        settingsList = view.findViewById(R.id.settings_list)
        settingsList.layoutManager = LinearLayoutManager(requireContext())
        settingsList.adapter = GroupAdapter(groups())
    }

    private fun groups(): List<Group> = listOf(
        Group(getString(R.string.settings_general), getString(R.string.settings_general_desc), R.drawable.ic_action_settings, Target.GENERAL),
        Group(getString(R.string.settings_routing), getString(R.string.settings_routing_desc), R.drawable.ic_baseline_rule_folder_24, Target.ROUTING),
        Group(getString(R.string.settings_dns), getString(R.string.settings_dns_desc), R.drawable.ic_action_dns, Target.DNS),
        Group(getString(R.string.settings_auto_select), getString(R.string.settings_auto_select_desc), R.drawable.ic_baseline_speed_24, Target.AUTO_SELECT),
        Group(getString(R.string.settings_inbound), getString(R.string.settings_inbound_desc), R.drawable.ic_baseline_vpn_key_24, Target.CONNECTION),
        Group(getString(R.string.settings_advanced), getString(R.string.settings_advanced_desc), R.drawable.ic_baseline_layers_24, Target.ADVANCED),
        Group(getString(R.string.settings_diagnostics), getString(R.string.settings_diagnostics_desc), R.drawable.ic_baseline_info_24, Target.DIAGNOSTICS),
        Group(getString(R.string.about_title), getString(R.string.settings_about_desc), R.drawable.ic_baseline_info_24, Target.ABOUT),
    )

    private fun open(group: Group) {
        val main = activity as? MainActivity ?: return
        when (group.target) {
            Target.GENERAL -> main.pushFragment(
                categoryPage(group.title, arrayOf("cat_general")),
            )
            Target.ROUTING -> main.pushFragment(
                categoryPage(group.title, arrayOf("cat_routing")),
            )
            Target.DNS -> main.pushFragment(
                categoryPage(group.title, arrayOf("cat_dns")),
            )
            Target.AUTO_SELECT -> main.pushFragment(
                categoryPage(
                    group.title,
                    arrayOf("cat_debug"),
                    arrayOf("autoSelectStrategy", "autoSelectInterval", "connectionTestURL"),
                ),
            )
            Target.CONNECTION -> main.pushFragment(
                categoryPage(group.title, arrayOf("cat_connection")),
            )
            Target.ADVANCED -> main.pushFragment(
                categoryPage(group.title, arrayOf("cat_advanced")),
            )
            Target.DIAGNOSTICS -> main.pushFragment(
                categoryPage(
                    group.title,
                    arrayOf("cat_debug"),
                    arrayOf(
                        "systemLogsLink",
                        "backupAndToolsLink",
                        "clashDashboardLink",
                        "logLevel",
                        "globalCustomConfig",
                        "enableClashAPI",
                    ),
                ),
            )
            Target.ABOUT -> main.pushFragment(AboutFragment())
        }
    }

    private fun categoryPage(
        title: String,
        categories: Array<String>,
        keys: Array<String>? = null,
    ): SettingsCategoryFragment = SettingsCategoryFragment().apply {
        arguments = Bundle().apply {
            putString(SettingsCategoryFragment.ARG_TITLE, title)
            putStringArray(SettingsCategoryFragment.ARG_CATEGORIES, categories)
            if (keys != null) {
                putStringArray(SettingsCategoryFragment.ARG_KEYS, keys)
            }
        }
    }

    inner class GroupAdapter(private val items: List<Group>) : RecyclerView.Adapter<GroupHolder>() {
        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): GroupHolder =
            GroupHolder(LayoutSettingsGroupItemBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: GroupHolder, position: Int) = holder.bind(items[position])

        override fun getItemCount() = items.size
    }

    inner class GroupHolder(private val binding: LayoutSettingsGroupItemBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(group: Group) {
            binding.groupTitle.text = group.title
            binding.groupDesc.text = group.desc
            binding.groupIcon.setImageResource(group.icon)
            binding.root.setOnClickListener { open(group) }
        }
    }
}
