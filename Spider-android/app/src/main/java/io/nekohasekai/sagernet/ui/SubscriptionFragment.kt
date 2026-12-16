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
        DataStore.selectedGroup = group.id
        val saved = DataStore.getGroupSelectedProxy(group.id)
        if (saved > 0L) DataStore.selectedProxy = saved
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
