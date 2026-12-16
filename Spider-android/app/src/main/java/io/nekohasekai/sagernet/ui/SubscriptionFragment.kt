package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutSubscriptionItemBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 订阅管理页（从主页左上角 Spider 进入）。
 * 列出所有分组，点击设为当前，编辑按钮进 GroupSettingsActivity，
 * 底部「添加订阅 / 分组」提供扫码、剪贴板、文件、新建组、手动添加五条真实入口。
 * 导入逻辑与 TopologyFragment 同一口径，不重复解析规则。
 */
class SubscriptionFragment : ToolbarFragment(R.layout.layout_subscription) {

    private lateinit var groupList: RecyclerView
    private lateinit var addView: View
    private lateinit var adapter: GroupAdapter

    private var viewReady = false

    /**
     * 新建 / 编辑分组后必须真正拉一次订阅：
     * GroupSettingsActivity 只负责把链接存进数据库，旧版是在分组列表上手动点刷新才会更新。
     * 我们这里在它返回后自动触发，避免「加了订阅却没有节点」。
     */
    private val editGroup =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            runOnDefaultDispatcher {
                val group = runCatching {
                    SagerDatabase.groupDao.getById(DataStore.editingId)
                }.getOrNull()
                if (group != null && group.type == GroupType.SUBSCRIPTION &&
                    !group.subscription?.link.isNullOrBlank()
                ) {
                    GroupUpdater.startUpdate(group, true)
                }
                loadGroups()
            }
        }

    private val importFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
            if (file == null) return@registerForActivityResult
            val resolverContext = requireContext().applicationContext
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val proxies = ProfileImporter.parseFile(resolverContext, file)
                    if (proxies.isEmpty()) {
                        onMainDispatcher {
                            if (!viewReady || !isAdded || context == null) return@onMainDispatcher
                            snackbar(getString(R.string.no_proxies_found_in_file)).show()
                        }
                    } else {
                        finishImport(proxies)
                    }
                } catch (e: SubscriptionFoundException) {
                    (activity as? MainActivity)?.importSubscription(e.link.toUri())
                } catch (e: Exception) {
                    Logs.w(e)
                    onMainDispatcher {
                        if (!viewReady || !isAdded || context == null) return@onMainDispatcher
                        snackbar(e.readableMessage).show()
                    }
                }
            }
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar = view.findViewById<Toolbar>(R.id.toolbar)
        toolbar.setTitle(R.string.subscriptions)
        groupList = view.findViewById(R.id.group_list)
        addView = view.findViewById(R.id.add_subscription)
        groupList.layoutManager = LinearLayoutManager(requireContext())
        adapter = GroupAdapter()
        groupList.adapter = adapter
        addView.setOnClickListener { showAddMenu() }
        viewReady = true
    }

    override fun onDestroyView() {
        viewReady = false
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        loadGroups()
    }

    private fun loadGroups() = runOnDefaultDispatcher {
        val groups = runCatching { SagerDatabase.groupDao.allGroups() }.getOrDefault(emptyList())
        val counts = groups.associate { it.id to (runCatching { SagerDatabase.proxyDao.countByGroup(it.id) }.getOrDefault(0)) }
        onMainDispatcher {
            if (!viewReady || !isAdded || context == null) return@onMainDispatcher
            adapter.submit(groups, counts, DataStore.selectedGroup)
        }
    }

    private fun showAddMenu() {
        val items = arrayOf(
            getString(R.string.add_profile_methods_scan_qr_code),
            getString(R.string.action_import),
            getString(R.string.action_import_file),
            getString(R.string.group_create),
            getString(R.string.add_profile_methods_manual_settings),
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.add_subscription)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(requireContext(), ScannerActivity::class.java))
                    1 -> importFromClipboard()
                    2 -> startFilesForResult(importFile, "*/*")
                    3 -> editGroup.launch(Intent(requireContext(), GroupSettingsActivity::class.java))
                    4 -> editGroup.launch(Intent(requireContext(), GroupSettingsActivity::class.java))
                }
            }
            .show()
    }

    private fun importFromClipboard() {
        val text = SagerNet.getClipboardText()
        if (text.isBlank()) {
            snackbar(getString(R.string.clipboard_empty)).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val proxies = RawUpdater.parseRaw(text)
                if (proxies.isNullOrEmpty()) {
                    onMainDispatcher {
                        if (!viewReady || !isAdded || context == null) return@onMainDispatcher
                        snackbar(getString(R.string.no_proxies_found_in_clipboard)).show()
                    }
                } else {
                    finishImport(proxies)
                }
            } catch (e: SubscriptionFoundException) {
                (activity as? MainActivity)?.importSubscription(e.link.toUri())
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher { snackbar(e.readableMessage).show() }
            }
        }
    }

    private suspend fun finishImport(proxies: List<AbstractBean>) {
        ProfileImporter.import(proxies)
        onMainDispatcher {
            if (!viewReady || !isAdded || context == null) return@onMainDispatcher
            snackbar(requireContext().resources.getQuantityString(R.plurals.added, proxies.size, proxies.size)).show()
            loadGroups()
        }
    }

    /** 订阅组必须显式拉一次才会下载节点；新建/编辑后的自动更新也走这里。 */
    private fun updateGroup(group: ProxyGroup) {
        if (group.type != GroupType.SUBSCRIPTION) return
        GroupUpdater.startUpdate(group, true)
    }

    private fun selectGroup(group: ProxyGroup) = runOnDefaultDispatcher {
        val oldGroupId = DataStore.selectedGroup
        DataStore.selectedGroup = group.id
        // 关键：换订阅必须把「当前节点」一起换过去。
        // 之前只有新订阅保存过节点才覆盖，否则 selectedProxy 还指着上一个订阅的节点，
        // 结果状态卡、启动、节点选择器全都跟着旧订阅走。
        val saved = DataStore.getGroupSelectedProxy(group.id)
        val newProxy = if (saved != 0L) {
            // 这个订阅之前选过节点（含自动优选 -100），恢复它
            saved
        } else {
            // 没选过：自动挑延迟最低的节点，没测速数据就取第一个
            val nodes = SagerDatabase.proxyDao.getByGroup(group.id)
            nodes.filter { it.ping > 0 }.minByOrNull { it.ping }?.id
                ?: nodes.firstOrNull()?.id
                ?: 0L
        }

        // 关键②：换订阅必须把**所有规则**的节点一起换过去。
        // 规则存的是绝对节点 id，不处理的话 agent/券商等规则永远指向上一个订阅的节点。
        // 思路照抄 TopologyFragment.saveCurrentGroupState / switchGroupState：
        // 1) 离开前把旧订阅下每条规则的节点存档（switching back 时能恢复）；
        // 2) 到新订阅后恢复它的存档；没存档的规则回退到「跟随主节点」(0)，
        //    主节点上面已经切到新订阅了，等于自动跟着新订阅走。
        if (oldGroupId > 0L && oldGroupId != group.id) {
            for (rule in SagerDatabase.rulesDao.allRules()) {
                DataStore.setGroupRuleOutbound(oldGroupId, rule.id, rule.outbound)
            }
        }
        val rules = SagerDatabase.rulesDao.allRules()
        for (rule in rules) {
            val savedOutbound = DataStore.getGroupRuleOutbound(group.id, rule.id)
            if (savedOutbound != null) {
                if (savedOutbound <= 0L) {
                    // 直连(-1) / 阻断(-2) / 跟随主节点(0)：直接恢复
                    if (rule.outbound != savedOutbound) {
                        rule.outbound = savedOutbound
                        ProfileManager.updateRule(rule)
                    }
                } else {
                    val node = SagerDatabase.proxyDao.getById(savedOutbound)
                    if (node != null && node.groupId == group.id) {
                        if (rule.outbound != savedOutbound) {
                            rule.outbound = savedOutbound
                            ProfileManager.updateRule(rule)
                        }
                    } else {
                        // 存档的节点已失效（订阅刷新后 id 变了），回退到跟随主节点
                        rule.outbound = 0L
                        ProfileManager.updateRule(rule)
                        DataStore.setGroupRuleOutbound(group.id, rule.id, 0L)
                    }
                }
            } else if (rule.outbound > 0L) {
                // 新订阅从没单独配过这条规则：指向的还是旧订阅节点 → 跟随主节点
                val node = SagerDatabase.proxyDao.getById(rule.outbound)
                if (node == null || node.groupId != group.id) {
                    rule.outbound = 0L
                    ProfileManager.updateRule(rule)
                }
            }
        }

        DataStore.selectedProxy = newProxy
        DataStore.currentProfile = newProxy
        DataStore.setGroupSelectedProxy(group.id, newProxy)
        needReload()
        loadGroups()
    }

    inner class GroupAdapter : RecyclerView.Adapter<GroupHolder>() {
        private var groups: List<ProxyGroup> = emptyList()
        private var counts: Map<Long, Long> = emptyMap()
        private var currentId: Long = -1L

        fun submit(g: List<ProxyGroup>, c: Map<Long, Long>, current: Long) {
            groups = g
            counts = c
            currentId = current
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): GroupHolder =
            GroupHolder(LayoutSubscriptionItemBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: GroupHolder, position: Int) =
            holder.bind(groups[position], counts[groups[position].id] ?: 0, groups[position].id == currentId)

        override fun getItemCount() = groups.size
    }

    inner class GroupHolder(private val binding: LayoutSubscriptionItemBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(group: ProxyGroup, count: Long, isActive: Boolean) {
            binding.groupName.text = group.displayName()
            val typeLabel = if (group.type == GroupType.SUBSCRIPTION) getString(R.string.subscriptions) else getString(R.string.group_default)
            binding.groupDetail.text = "$typeLabel · $count"
            binding.groupActive.visibility = if (isActive) View.VISIBLE else View.GONE
            binding.groupActive.setTextColor(ContextCompat.getColor(requireContext(), R.color.material_green_700))
            binding.groupUpdate.visibility = if (group.type == GroupType.SUBSCRIPTION) View.VISIBLE else View.GONE
            binding.groupUpdate.setOnClickListener { updateGroup(group) }
            binding.root.setOnClickListener { selectGroup(group) }
            binding.groupEdit.setOnClickListener {
                editGroup.launch(
                    Intent(requireContext(), GroupSettingsActivity::class.java).apply {
                        putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                    },
                )
            }
        }
    }
}
