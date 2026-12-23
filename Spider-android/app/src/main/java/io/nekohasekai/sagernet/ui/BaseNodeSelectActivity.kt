package io.nekohasekai.sagernet.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 节点选择页（Hiddify 风格）：
 *   上面是「在用」的节点列表，下面一行是筛选 / 排序，最下面是半隐藏的休眠代理。
 *   休眠 = 超出 keep-top 数量、当前没有被内核加载测速的节点；点一下即可唤醒并选中。
 */
abstract class BaseNodeSelectActivity : ThemedActivity(R.layout.layout_node_select),
    ProfileManager.Listener, GroupManager.Listener {

    lateinit var toolbar: MaterialToolbar
    lateinit var progressTest: LinearProgressIndicator
    lateinit var searchInput: EditText
    lateinit var btnClearSearch: ImageView
    lateinit var nodeList: RecyclerView
    lateinit var autoSelectRow: View
    lateinit var autoSelectDesc: TextView
    lateinit var autoSelectCheck: ImageView
    lateinit var fabSpeedTest: View

    private val adapter = PickerAdapter()
    private var allProfiles: List<ProxyEntity> = emptyList()
    private var allGroups: List<ProxyGroup> = emptyList()
    private var selectedGroupId: Long = 0L
    private var searchKeyword: String = ""
    private var currentOrder: Int = GroupOrder.BY_DELAY
    private var isTesting = false

    // keep-top / 筛选状态：只对「展示」起作用
    private var keepTopCount: Int = DataStore.keepTopCount
    private var showSleeping: Boolean = DataStore.showSleepingProxies
    private var statusFilter: String = "all" // all | tested | untested | working | failed
    // 空 = 全部；支持多选地区；持久化，退出再进来仍保留，自动选路也会遵守
    private var regionFilter: Set<String> =
        DataStore.nodeRegionFilter.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    private var protocolFilter: String = "all"

    open var initialSelectedId: Long = 0L

    @StringRes
    open fun getTitleTextRes(): Int = R.string.select_profile

    abstract fun onProfileSelected(profileId: Long)

    /** 列表里的行类型：节点 / 筛选行 / 休眠头 / 空提示。 */
    sealed class PickerRow {
        data class Node(val entity: ProxyEntity, val sleeping: Boolean) : PickerRow()
        data class SleepingHeader(val count: Int, val shown: Boolean) : PickerRow()
        data class Summary(
            val total: Int,
            val running: Int,
            val available: Int,
            val unavailable: Int,
            val keep: Int,
            val resting: Int,
        ) : PickerRow()
        object FilterBar : PickerRow()
        object Empty : PickerRow()
    }

    companion object {
        private const val TYPE_NODE = 0
        private const val TYPE_FILTER = 1
        private const val TYPE_SLEEPING = 2
        private const val TYPE_EMPTY = 3
        private const val TYPE_SUMMARY = 4
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        toolbar = findViewById(R.id.toolbar)
        progressTest = findViewById(R.id.progress_test)
        searchInput = findViewById(R.id.search_input)
        btnClearSearch = findViewById(R.id.btn_clear_search)
        nodeList = findViewById(R.id.node_list)
        autoSelectRow = findViewById(R.id.auto_select_row)
        autoSelectDesc = findViewById(R.id.auto_select_desc)
        autoSelectCheck = findViewById(R.id.auto_select_check)
        fabSpeedTest = findViewById(R.id.fab_speed_test)
        fabSpeedTest.setOnClickListener { startSpeedTest() }
        selectedGroupId = if (intent.hasExtra(ProfileSelectActivity.EXTRA_GROUP_ID)) {
            intent.getLongExtra(ProfileSelectActivity.EXTRA_GROUP_ID, DataStore.currentGroupId())
        } else {
            DataStore.currentGroupId()
        }

        autoSelectRow.setOnClickListener {
            onProfileSelected(DataStore.ID_AUTO_BEST)
        }

        toolbar.setTitle(getTitleTextRes())
        toolbar.setNavigationOnClickListener {
            finish()
        }

        toolbar.inflateMenu(R.menu.node_select_menu)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_test_all -> {
                    startSpeedTest()
                    true
                }
                R.id.action_keep_top -> {
                    showKeepTopDialog()
                    true
                }
                R.id.action_filter -> {
                    showFilterMenu()
                    true
                }
                R.id.action_sort -> {
                    showSortDialog()
                    true
                }
                else -> false
            }
        }

        nodeList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        nodeList.adapter = adapter

        btnClearSearch.setOnClickListener {
            searchInput.setText("")
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchKeyword = s?.toString()?.trim().orEmpty()
                btnClearSearch.isVisible = searchKeyword.isNotEmpty()
                applyFilter()
            }
        })

        ProfileManager.addListener(this)
        GroupManager.addListener(this)

        loadData()
    }

    private fun showKeepTopDialog() {
        val options = arrayOf(3, 5, 10, 20, 50, 100)
        val labels = options.map { it.toString() }.toTypedArray()
        val current = options.indexOf(keepTopCount).let { if (it < 0) 1 else it }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.keep_top_title)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                keepTopCount = options[which]
                DataStore.keepTopCount = keepTopCount
                showSleeping = false
                DataStore.showSleepingProxies = false
                dialog.dismiss()
                applyFilter()
            }
            .show()
    }

    private fun showFilterMenu() {
        val items = arrayOf(
            getString(R.string.filter_status) + ": " + statusLabel(),
            getString(R.string.filter_region) + ": " + regionLabel(),
            getString(R.string.filter_protocol) + ": " + protocolLabel(),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.node_filter)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showStatusFilterDialog()
                    1 -> showRegionFilterDialog()
                    2 -> showProtocolFilterDialog()
                }
            }
            .show()
    }

    private fun statusLabel(): String = getString(
        when (statusFilter) {
            "tested" -> R.string.filter_tested
            "untested" -> R.string.filter_untested
            "working" -> R.string.filter_working
            "failed" -> R.string.filter_failed
            else -> R.string.filter_all
        }
    )

    private fun regionLabel(): String =
        if (regionFilter.isEmpty()) getString(R.string.filter_all) else regionFilter.sorted().joinToString(", ")

    private fun protocolLabel(): String =
        if (protocolFilter == "all") getString(R.string.filter_all) else protocolFilter

    private fun showChoiceDialog(title: String, labels: List<String>, checked: Int, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked.coerceAtLeast(0)) { dialog, which ->
                onPick(which)
                dialog.dismiss()
            }
            .show()
    }

    private fun showStatusFilterDialog() {
        val values = listOf("all", "tested", "untested", "working", "failed")
        val labels = listOf(
            R.string.filter_all, R.string.filter_tested, R.string.filter_untested,
            R.string.filter_working, R.string.filter_failed,
        ).map { getString(it) }
        showChoiceDialog(
            getString(R.string.filter_status), labels,
            values.indexOf(statusFilter).let { if (it < 0) 0 else it },
        ) { idx ->
            statusFilter = values[idx]
            applyFilter()
        }
    }

    private fun showRegionFilterDialog() {
        val codes = groupProfiles()
            .mapNotNull { NodeRegion.codeOf(it).takeIf { c -> c.isNotBlank() } }
            .distinct().sorted()
        if (codes.isEmpty()) return
        val checked = BooleanArray(codes.size) { codes[it] in regionFilter }
        val working = regionFilter.toMutableSet()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.filter_region)
            .setMultiChoiceItems(codes.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) working += codes[which] else working -= codes[which]
            }
            .setNegativeButton(R.string.filter_all) { _, _ ->
                regionFilter = emptySet()
                persistRegionFilter()
                applyFilter()
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                regionFilter = working.toSet()
                persistRegionFilter()
                applyFilter()
            }
            .show()
    }

    private fun persistRegionFilter() {
        DataStore.nodeRegionFilter = regionFilter.sorted().joinToString(",")
    }

    private fun showProtocolFilterDialog() {
        val types = groupProfiles()
            .map { runCatching { it.displayType() }.getOrDefault("") }
            .filter { it.isNotBlank() }.distinct().sorted()
        val values = listOf("all") + types
        val labels = listOf(getString(R.string.filter_all)) + types
        showChoiceDialog(
            getString(R.string.filter_protocol), labels,
            values.indexOf(protocolFilter).let { if (it < 0) 0 else it },
        ) { idx ->
            protocolFilter = values[idx]
            applyFilter()
        }
    }

    private fun groupProfiles(): List<ProxyEntity> =
        allProfiles.filter { selectedGroupId == 0L || it.groupId == selectedGroupId }

    override fun onDestroy() {
        super.onDestroy()
        ProfileManager.removeListener(this)
        GroupManager.removeListener(this)
    }

    private fun showSortDialog() {
        val sortOptions = arrayOf(
            getString(R.string.sort_by_delay),
            getString(R.string.sort_by_name),
        )
        val selectedIndex = if (currentOrder == GroupOrder.BY_NAME) 1 else 0
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.action_sort)
            .setSingleChoiceItems(sortOptions, selectedIndex) { dialog, which ->
                currentOrder = when (which) {
                    1 -> GroupOrder.BY_NAME
                    else -> GroupOrder.BY_DELAY
                }
                applyFilter()
                dialog.dismiss()
            }
            .show()
    }

    fun startSpeedTest() {
        if (isTesting) {
            Snackbar.make(toolbar, R.string.testing_progress, Snackbar.LENGTH_SHORT).show()
            return
        }
        val targets = adapter.getNodeItems().toList()
        if (targets.isEmpty()) return

        isTesting = true
        progressTest.isVisible = true
        progressTest.max = targets.size
        progressTest.progress = 0

        val queue = ConcurrentLinkedQueue(targets)
        val finishedCount = AtomicInteger(0)
        val concurrency = minOf(3, targets.size)

        lifecycleScope.launch(Dispatchers.IO) {
            val jobs = (0 until concurrency).map { workerIndex ->
                launch {
                    if (workerIndex > 0) kotlinx.coroutines.delay(workerIndex * 150L)
                    val tester = UrlTest()
                    while (isActive) {
                        val entity = queue.poll() ?: break
                        try {
                            val ping = tester.doTest(entity)
                            entity.status = 1
                            entity.ping = ping
                        } catch (e: Exception) {
                            Logs.w("UrlTest batch error on #${entity.id}: ${e.message}", e)
                            entity.status = 2
                            entity.ping = -1
                        }
                        ProfileManager.updateProfile(entity)
                        val done = finishedCount.incrementAndGet()
                        withContext(Dispatchers.Main) {
                            progressTest.progress = done
                            adapter.notifyPingChanged(entity.id, entity.ping)
                        }
                    }
                }
            }
            jobs.joinAll()
            withContext(Dispatchers.Main) {
                isTesting = false
                progressTest.isVisible = false
                applyFilter()
            }
        }
    }

    fun testSingleNode(entity: ProxyEntity) {
        lifecycleScope.launch(Dispatchers.IO) {
            val tester = UrlTest()
            try {
                val ping = tester.doTest(entity)
                entity.status = 1
                entity.ping = ping
            } catch (e: Exception) {
                Logs.w("UrlTest single error on #${entity.id}: ${e.message}", e)
                entity.status = 2
                entity.ping = -1
            }
            ProfileManager.updateProfile(entity)
            withContext(Dispatchers.Main) {
                adapter.notifyPingChanged(entity.id, entity.ping)
                if (currentOrder == GroupOrder.BY_DELAY) {
                    applyFilter()
                }
            }
        }
    }

    fun loadData() {
        lifecycleScope.launch(Dispatchers.IO) {
            allGroups = SagerDatabase.groupDao.allGroups()
            allProfiles = SagerDatabase.proxyDao.getAll().sortedBy { it.userOrder }

            withContext(Dispatchers.Main) {
                val currentGroup = allGroups.find { it.id == selectedGroupId } ?: DataStore.currentGroup()
                toolbar.subtitle = currentGroup.displayName()
                applyFilter()
            }
        }
    }

    private fun isAutoSelected(): Boolean =
        (initialSelectedId == DataStore.ID_AUTO_BEST) ||
                (initialSelectedId == 0L && DataStore.selectedProxy == DataStore.ID_AUTO_BEST)

    private fun isNodeSelected(entity: ProxyEntity): Boolean {
        if (isAutoSelected()) return false
        return if (initialSelectedId != 0L) {
            entity.id == initialSelectedId
        } else {
            entity.id == DataStore.selectedProxy
        }
    }

    private fun applyFilter() {
        val query = searchKeyword.lowercase()
        val filtered = allProfiles.filter { entity ->
            val matchGroup = (selectedGroupId == 0L || entity.groupId == selectedGroupId)
            if (!matchGroup) return@filter false

            // 状态筛选：ping>0 已测速、ping==-1 失败、ping==0 未测
            val statusOk = when (statusFilter) {
                "tested" -> entity.ping > 0 || entity.ping == -1
                "untested" -> entity.ping == 0
                "working" -> entity.ping > 0
                "failed" -> entity.ping == -1
                else -> true
            }
            if (!statusOk) return@filter false

            if (regionFilter.isNotEmpty() && NodeRegion.codeOf(entity) !in regionFilter) return@filter false
            if (protocolFilter != "all" &&
                runCatching { entity.displayType() }.getOrDefault("") != protocolFilter
            ) return@filter false

            if (query.isEmpty()) return@filter true
            val name = runCatching { entity.displayName() }.getOrElse { "" }.lowercase()
            val type = runCatching { entity.displayType() }.getOrElse { "" }.lowercase()
            val addr = runCatching { entity.displayAddress() }.getOrElse { "" }.lowercase()
            name.contains(query) || type.contains(query) || addr.contains(query)
        }

        val sorted = when (currentOrder) {
            GroupOrder.BY_NAME -> filtered.sortedBy { runCatching { it.displayName() }.getOrElse { "" }.lowercase() }
            GroupOrder.BY_DELAY -> filtered.sortedWith { a, b ->
                val pa = if (a.ping <= 0) 999999 else a.ping
                val pb = if (b.ping <= 0) 999999 else b.ping
                if (pa != pb) pa.compareTo(pb) else a.userOrder.compareTo(b.userOrder)
            }
            else -> filtered.sortedBy { it.userOrder }
        }

        // keep-top：前 N 个保持「清醒」展示，其余折叠为休眠代理
        val hasSleeping = sorted.size > keepTopCount
        val inUse = if (hasSleeping) sorted.take(keepTopCount) else sorted
        val resting = if (hasSleeping) sorted.drop(keepTopCount) else emptyList()

        val rows = ArrayList<PickerRow>()
        if (sorted.isEmpty()) rows += PickerRow.Empty
        inUse.forEach { rows += PickerRow.Node(it, sleeping = false) }
        if (allProfiles.isNotEmpty()) {
            rows += PickerRow.Summary(
                total = sorted.size,
                running = inUse.size,
                available = sorted.count { it.ping > 0 },
                unavailable = sorted.count { it.ping == -1 },
                keep = keepTopCount,
                resting = resting.size,
            )
        }
        if (resting.isNotEmpty()) {
            rows += PickerRow.SleepingHeader(resting.size, showSleeping)
            if (showSleeping) resting.forEach { rows += PickerRow.Node(it, sleeping = true) }
        }
        adapter.submit(rows)

        // 自动选路卡片选中态
        val autoSelected = isAutoSelected()
        autoSelectCheck.isVisible = autoSelected
        autoSelectDesc.alpha = 1f
        updateAutoSelectDesc()
    }

    private fun updateAutoSelectDesc() {
        val nodes = groupProfiles()
        // Auto 的语义就是「每次取最新测速里延迟最低的最佳节点」。
        // 直接按数据库里最新的 ping 取最优，不优先用滞后的 autoActiveNodeId ——
        // 否则用户测速后，这里仍显示旧节点的旧延迟，看起来像「ms 没更新」。
        val bestNode = nodes.filter { it.ping > 0 }.minByOrNull { it.ping }
        if (bestNode != null) {
            val bestName = runCatching { bestNode.displayName() }.getOrElse { "#${bestNode.id}" }
            autoSelectDesc.text = getString(R.string.auto_select_current, bestName, bestNode.ping)
        } else {
            autoSelectDesc.text = getString(R.string.auto_select_best_desc)
        }
    }

    // ProfileManager.Listener
    override suspend fun onAdd(profile: ProxyEntity) {
        onMainDispatcher { loadData() }
    }
    override suspend fun onUpdated(data: TrafficData) = Unit
    override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) {
        onMainDispatcher { loadData() }
    }
    override suspend fun onRemoved(groupId: Long, profileId: Long) {
        onMainDispatcher { loadData() }
    }

    // GroupManager.Listener
    override suspend fun groupAdd(group: ProxyGroup) {
        onMainDispatcher { loadData() }
    }
    override suspend fun groupUpdated(group: ProxyGroup) {
        onMainDispatcher { loadData() }
    }
    override suspend fun groupRemoved(groupId: Long) {
        onMainDispatcher { loadData() }
    }
    override suspend fun groupUpdated(groupId: Long) {
        onMainDispatcher { loadData() }
    }

    inner class PickerAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var items: List<PickerRow> = emptyList()

        fun getNodeItems(): List<ProxyEntity> =
            items.filterIsInstance<PickerRow.Node>().filter { !it.sleeping }.map { it.entity }

        fun submit(rows: List<PickerRow>) {
            items = rows
            notifyDataSetChanged()
        }

        fun notifyPingChanged(profileId: Long, ping: Int) {
            val index = items.indexOfFirst { it is PickerRow.Node && it.entity.id == profileId }
            if (index != -1) {
                (items[index] as PickerRow.Node).entity.ping = ping
                notifyItemChanged(index)
            }
            updateAutoSelectDesc()
        }

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is PickerRow.Node -> TYPE_NODE
            is PickerRow.FilterBar -> TYPE_FILTER
            is PickerRow.SleepingHeader -> TYPE_SLEEPING
            is PickerRow.Summary -> TYPE_SUMMARY
            PickerRow.Empty -> TYPE_EMPTY
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                TYPE_NODE -> NodeHolder(inflater.inflate(R.layout.layout_node_item_modern, parent, false))
                TYPE_FILTER -> FilterHolder(inflater.inflate(R.layout.layout_node_picker_filter_row, parent, false))
                TYPE_SLEEPING -> SleepingHolder(inflater.inflate(R.layout.layout_node_picker_sleeping_row, parent, false))
                TYPE_SUMMARY -> SummaryHolder(inflater.inflate(R.layout.layout_node_picker_summary, parent, false))
                else -> EmptyHolder(inflater.inflate(R.layout.layout_node_picker_empty_row, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = items[position]) {
                is PickerRow.Node -> (holder as NodeHolder).bind(row.entity, row.sleeping)
                is PickerRow.SleepingHeader -> (holder as SleepingHolder).bind(row)
                is PickerRow.Summary -> (holder as SummaryHolder).bind(row)
                PickerRow.FilterBar -> (holder as FilterHolder).bind()
                PickerRow.Empty -> Unit
            }
        }
    }

    private fun nodeSubtitleOf(entity: ProxyEntity): String {
        val parts = ArrayList<String>()
        runCatching { entity.displayType() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { parts += it }
        val bean = runCatching { entity.requireBean() }.getOrNull()
        when (bean) {
            is io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean -> {
                val t = bean.type?.lowercase().orEmpty()
                if (t.isNotBlank() && t != "tcp") parts += t.uppercase()
                val sec = bean.security?.lowercase().orEmpty()
                if (sec.isNotBlank() && sec != "none") parts += sec.uppercase()
            }
            is io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean -> {
                bean.method?.takeIf { it.isNotBlank() }?.let { parts += it }
            }
        }
        return parts.joinToString(" · ")
    }

    inner class NodeHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val nodeFlag: TextView = view.findViewById(R.id.node_flag)
        private val nodeAwakeBadge: View = view.findViewById(R.id.node_awake_badge)
        private val nodeName: TextView = view.findViewById(R.id.node_name)
        private val nodeSubtitle: TextView = view.findViewById(R.id.node_subtitle)
        private val nodeDelay: TextView = view.findViewById(R.id.node_delay)
        private val nodeCheck: ImageView = view.findViewById(R.id.node_check)

        fun bind(entity: ProxyEntity, sleeping: Boolean) {
            val name = runCatching { entity.displayName() }.getOrElse { "#${entity.id}" }

            nodeName.text = name
            nodeFlag.text = NodeRegion.flagOf(NodeRegion.codeOf(entity))
            nodeSubtitle.text = nodeSubtitleOf(entity)
            // 橙色闪电徽标 = 正在「值班」的节点（非休眠区）
            nodeAwakeBadge.isVisible = !sleeping

            val primaryColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorPrimary)
            val onSurfaceColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurface)
            val secondaryColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)

            if (sleeping) {
                // 休眠代理：变淡、不显示延迟（没有被内核加载）
                itemView.alpha = 0.55f
                nodeName.setTextColor(onSurfaceColor)
                nodeDelay.text = itemView.context.getString(R.string.node_sleeping)
                nodeDelay.setTextColor(secondaryColor)
                nodeDelay.isVisible = true
                nodeDelay.setOnClickListener(null)
                nodeCheck.isInvisible = true
            } else {
                itemView.alpha = 1f
                val selected = isNodeSelected(entity)
                nodeName.setTextColor(if (selected) primaryColor else onSurfaceColor)
                nodeCheck.isVisible = selected
                nodeCheck.imageTintList = ColorStateList.valueOf(primaryColor)

                val ping = entity.ping
                if (ping > 0) {
                    nodeDelay.text = ping.toString()
                    nodeDelay.setTextColor(
                        if (ping < 200) Color.parseColor("#2E9E5B")
                        else if (ping < 500) Color.parseColor("#F59E0B")
                        else Color.parseColor("#E0524B")
                    )
                    nodeDelay.isVisible = true
                } else if (ping == -1) {
                    nodeDelay.text = itemView.context.getString(R.string.unavailable)
                    nodeDelay.setTextColor(Color.parseColor("#E0524B"))
                    nodeDelay.isVisible = true
                } else {
                    nodeDelay.text = "—"
                    nodeDelay.setTextColor(secondaryColor)
                    nodeDelay.isVisible = true
                }

                nodeDelay.setOnClickListener {
                    nodeDelay.text = "..."
                    testSingleNode(entity)
                }
            }

            itemView.setOnClickListener {
                // 休眠节点点一下即被唤醒并选中
                onProfileSelected(entity.id)
            }
            itemView.setOnLongClickListener {
                runCatching {
                    itemView.context.startActivity(
                        entity.settingIntent(itemView.context, false)
                    )
                }
                true
            }
        }
    }

    inner class SummaryHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val summaryRunning: TextView = view.findViewById(R.id.summary_running)
        private val summaryRunningTotal: TextView = view.findViewById(R.id.summary_running_total)
        private val summaryAvailable: TextView = view.findViewById(R.id.summary_available)
        private val summaryUnavailable: TextView = view.findViewById(R.id.summary_unavailable)
        private val summaryProgress: com.google.android.material.progressindicator.LinearProgressIndicator =
            view.findViewById(R.id.summary_progress)
        private val btnChangeCount: TextView = view.findViewById(R.id.btn_change_count)
        private val chipFastest: TextView = view.findViewById(R.id.chip_fastest)
        private val chipRegion: TextView = view.findViewById(R.id.chip_region)
        private val restingCard: View = view.findViewById(R.id.resting_card)
        private val restingTitle: TextView = view.findViewById(R.id.resting_title)
        private val btnTestAgain: TextView = view.findViewById(R.id.btn_test_again)

        fun bind(row: PickerRow.Summary) {
            val ctx = itemView.context
            summaryRunning.text = row.running.toString()
            summaryRunningTotal.text = " / ${row.total} " + ctx.getString(R.string.node_running)
            summaryAvailable.text = ctx.getString(R.string.node_available_count, row.available)
            summaryUnavailable.text = ctx.getString(R.string.node_unavailable_count, row.unavailable)
            summaryProgress.max = row.total.coerceAtLeast(1)
            summaryProgress.setProgressCompat(row.running.coerceAtMost(row.total), false)

            chipFastest.text = ctx.getString(R.string.node_fastest_chip, row.keep, row.available)
            val regionText = if (regionFilter.isEmpty()) {
                ctx.getString(R.string.filter_all)
            } else {
                regionFilter.sorted().joinToString(" ") { NodeRegion.flagOf(it) }
            }
            chipRegion.text = ctx.getString(R.string.node_region_chip) + " " + regionText

            restingCard.isVisible = row.resting > 0
            restingTitle.text = ctx.getString(R.string.node_resting_title, row.resting)

            btnChangeCount.setOnClickListener { showKeepTopDialog() }
            chipFastest.setOnClickListener { showKeepTopDialog() }
            chipRegion.setOnClickListener { showRegionFilterDialog() }
            btnTestAgain.setOnClickListener { startSpeedTest() }
        }
    }

    inner class FilterHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val btnFilter: TextView = view.findViewById(R.id.btn_filter)
        private val btnSort: TextView = view.findViewById(R.id.btn_sort)

        fun bind() {
            val active = listOf(
                statusFilter != "all", regionFilter.isNotEmpty(), protocolFilter != "all",
            ).count { it }
            btnFilter.text = if (active > 0) {
                itemView.context.getString(R.string.node_filter) + " ($active)"
            } else {
                itemView.context.getString(R.string.node_filter)
            }
            val sortName = if (currentOrder == GroupOrder.BY_NAME) {
                itemView.context.getString(R.string.sort_by_name)
            } else {
                itemView.context.getString(R.string.sort_by_delay)
            }
            btnSort.text = itemView.context.getString(R.string.action_sort) + ": " + sortName
            btnFilter.setOnClickListener { showFilterMenu() }
            btnSort.setOnClickListener { showSortDialog() }
        }
    }

    inner class SleepingHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val header: TextView = view.findViewById(R.id.sleeping_header)

        fun bind(row: PickerRow.SleepingHeader) {
            header.text = if (row.shown) {
                itemView.context.getString(R.string.sleeping_proxies_hide)
            } else {
                itemView.context.getString(R.string.sleeping_proxies, row.count)
            }
            header.setOnClickListener {
                showSleeping = !showSleeping
                DataStore.showSleepingProxies = showSleeping
                applyFilter()
            }
        }
    }

    inner class EmptyHolder(view: View) : RecyclerView.ViewHolder(view)
}
