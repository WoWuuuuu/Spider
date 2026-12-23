package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.widget.MosaicLayout
import kotlin.math.abs

/**
 * 拼贴式磁贴主页（Windows Phone 风格，方案 E）。
 *
 * - 左上角 Spider → 订阅管理；右上角电源 → 连/断；铅笔 → 编辑磁贴布局。
 * - 顶部状态卡就是「默认分流」：连接状态 + 当前出口节点。
 * - 下面的方块每块对应一条规则：淡色底 + 左上图标 + 左下规则名和出口节点。
 * - 编辑模式里长按拖动磁贴换位置、点磁贴（或右上角角标）改大小（1×1 / 2×1 / 1×2 / 2×2）。
 * - 顺序和尺寸都会记住，下次进主页还是这个样子。
 */
class RuleHomeFragment : ToolbarFragment(R.layout.layout_home_rules),
    ProfileManager.Listener {

    private lateinit var tileGrid: MosaicLayout
    private lateinit var hiddenRulesView: TextView
    private lateinit var emptyState: View
    private lateinit var editHint: View
    private lateinit var homeStatus: View
    private lateinit var statusTitle: TextView
    private lateinit var statusDesc: TextView
    private lateinit var statusDot: View
    private lateinit var startStopFab: ImageButton
    private lateinit var addTileButton: View

    private var viewReady = false
    private var pendingRule: RuleEntity? = null
    private var editMode = false

    /** 磁贴配色：浅色底 + 同色系强调色（图标 / 角标 / 圆点）。 */
    private data class TilePalette(val bg: Int, val accent: Int)

    /** 磁贴数据：id=0 是「默认分流」，其余是规则 id。 */
    private data class TileItem(
        val id: Int,
        val title: String,
        val subtitle: String,
        val detail: String = "",
        val palette: TilePalette,
        val iconRes: Int,
        val active: Boolean,
        val rule: RuleEntity?,
    )

    private val tileItems = ArrayList<TileItem>()
    private var tileOrder = ArrayList<Int>()
    private val tileSpans = HashMap<Int, IntArray>()

    // 拖动相关
    private var dragging = false
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dropTarget: View? = null

    private val selectOutbound =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
            val profileId = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
            // ID_AUTO_BEST 是负数（-100），不能按 <= 0 过滤掉
            if (profileId == 0L) return@registerForActivityResult
            val rule = pendingRule
            pendingRule = null
            runOnDefaultDispatcher {
                if (rule == null) {
                    DataStore.selectedProxy = profileId
                    DataStore.currentProfile = profileId
                    // 记到当前订阅组：下次切回这个订阅时才能恢复这个节点
                    DataStore.setGroupSelectedProxy(DataStore.selectedGroup, profileId)
                } else {
                    rule.outbound = profileId
                    SagerDatabase.rulesDao.updateRule(rule)
                    // 同时记到当前订阅组：切走再切回来，这条规则还是这个节点
                    DataStore.setGroupRuleOutbound(DataStore.selectedGroup, rule.id, profileId)
                }
                needReload()
                loadRules()
            }
        }

    private val connect =
        registerForActivityResult(VpnRequestActivity.StartService()) {
            if (it) snackbar(R.string.vpn_permission_denied).show()
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        toolbar = view.findViewById<Toolbar>(R.id.toolbar)
        toolbar.navigationIcon = null
        toolbar.title = ""
        setupToolbarBrand()
        toolbar.inflateMenu(R.menu.menu_home)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_edit_tiles -> {
                    toggleEditMode()
                    true
                }
                else -> false
            }
        }

        tileGrid = view.findViewById(R.id.tile_grid)
        hiddenRulesView = view.findViewById(R.id.hidden_rules)
        emptyState = view.findViewById(R.id.empty_state)
        editHint = view.findViewById(R.id.edit_hint)
        homeStatus = view.findViewById(R.id.home_status)
        statusTitle = view.findViewById(R.id.status_title)
        statusDesc = view.findViewById(R.id.status_desc)
        statusDot = view.findViewById(R.id.status_dot)
        homeStatus.setOnClickListener { openNodePicker(null) }
        startStopFab = view.findViewById(R.id.fab_start_stop)
        addTileButton = view.findViewById(R.id.btn_add_tile)
        startStopFab.setOnClickListener { toggleService() }
        // 「添加方块」= 去规则编辑页新建一条规则，建好之后主页上就会多一块磁贴
        addTileButton.setOnClickListener { openRuleEditor() }
        view.findViewById<View>(R.id.empty_action).setOnClickListener {
            (activity as? MainActivity)?.pushFragment(RouteFragment())
        }
        view.findViewById<View>(R.id.empty_enable).setOnClickListener {
            runOnDefaultDispatcher {
                ProfileManager.getRules().forEach { rule ->
                    if (!rule.enabled) {
                        rule.enabled = true
                        SagerDatabase.rulesDao.updateRule(rule)
                    }
                }
                needReload()
                loadRules()
            }
        }
        hiddenRulesView.setOnClickListener { showHiddenRules() }
        loadTileLayout()
        viewReady = true
        ProfileManager.addListener(this)
    }

    override fun onDestroyView() {
        viewReady = false
        ProfileManager.removeListener(this)
        super.onDestroyView()
    }

    // 节点测速（手动或 AutoSelector 后台）写回新 ping 后会走到这里，
    // 防抖刷新主页磁贴的小灰字延迟，避免批量测速时每条都重绘一遍。
    private val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun scheduleRulesRefresh() {
        refreshHandler.removeCallbacksAndMessages(null)
        refreshHandler.postDelayed({
            if (viewReady && isAdded && context != null) loadRules()
        }, 400)
    }

    override suspend fun onAdd(profile: ProxyEntity) = Unit
    override suspend fun onUpdated(data: io.nekohasekai.sagernet.aidl.TrafficData) = Unit
    override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) {
        if (!noTraffic) scheduleRulesRefresh()
    }
    override suspend fun onRemoved(groupId: Long, profileId: Long) = Unit

    /** 左上角 Spider → 订阅管理。 */
    private fun setupToolbarBrand() {
        val brand = layoutInflater.inflate(R.layout.layout_home_toolbar, toolbar, false)
        val lp = Toolbar.LayoutParams(
            Toolbar.LayoutParams.WRAP_CONTENT,
            Toolbar.LayoutParams.MATCH_PARENT,
            Gravity.START,
        )
        toolbar.addView(brand, 0, lp)
        brand.setOnClickListener {
            (activity as? MainActivity)?.navigateTo(MainActivity.DEST_SUBSCRIPTIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        updatePowerButton()
        loadRules()
    }

    fun onServiceStateChanged() {
        updatePowerButton()
        loadRules()
    }

    /**
     * 顶部状态卡：它就是「默认分流」本身——连接状态 + 当前出口节点。
     * 下面磁贴只放真正的规则，不再重复一遍默认分流的信息。
     */
    private fun bindStatusCard() {
        if (!viewReady) return
        // 区分三态：Connected（绿）/ Connecting（琥珀，隧道还在建立中）/ 未连接（灰）
        val connecting = DataStore.serviceState == BaseService.State.Connecting
        val connected = DataStore.serviceState.connected
        statusTitle.text = getString(R.string.home_default_title)
        statusDot.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                requireContext(),
                when {
                    connected -> R.color.tile_accent_green
                    connecting -> R.color.tile_accent_amber
                    else -> R.color.tile_accent_slate
                },
            ),
        )
        val state = getString(
            when {
                connected -> R.string.home_status_connected
                connecting -> R.string.home_status_connecting
                else -> R.string.home_status_disconnected
            },
        )
        val current = currentOutboundName
        statusDesc.text = if (current.isNullOrBlank()) {
            state
        } else {
            "$state · $current"
        }
    }

    /** 当前选中的出口节点名（自动优选时显示正在用的那个节点）；在后台线程算好再给界面用。 */
    private var currentOutboundName: String = ""

    private fun computeCurrentOutboundText(): String {
        val selectedId = DataStore.selectedProxy
        if (selectedId == 0L) return ""
        if (selectedId == DataStore.ID_AUTO_BEST) {
            // 与 AutoSelector / 节点选择页口径一致：取最新测速里延迟最低的最佳节点 + ms，
            // 不优先用滞后的 autoActiveNodeId，否则测速后这里的名字和延迟都不变。
            val node = SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                .filter { it.ping > 0 }.minByOrNull { it.ping }
            return node?.displayName().orEmpty() + latencyMs(node)
        }
        val node = SagerDatabase.proxyDao.getById(selectedId) ?: return ""
        return node.displayName() + latencyMs(node)
    }

    private fun latencyMs(profile: ProxyEntity?): String {
        val ping = profile?.ping ?: 0
        return if (ping > 0) " · $ping ms" else ""
    }

    /** 右下角那个按钮：没连上是「播放」，连上了是「暂停」。 */
    private fun updatePowerButton() {
        if (!viewReady) return
        val running = DataStore.serviceState.canStop
        startStopFab.setImageResource(if (running) R.drawable.ic_baseline_pause_24 else R.drawable.ic_baseline_play_24)
        startStopFab.contentDescription =
            getString(if (running) R.string.home_stop else R.string.home_start)
    }

    /** 启动前把「当前节点」对齐到当前订阅：节点没了或属于别的订阅就自动换一个。 */
    private suspend fun pickNodeForCurrentGroup(): Long {
        val groupId = DataStore.currentGroupId()
        val nodes = SagerDatabase.proxyDao.getByGroup(groupId)
        return nodes.filter { it.ping > 0 }.minByOrNull { it.ping }?.id
            ?: nodes.firstOrNull()?.id
            ?: 0L
    }

    private fun toggleService() {
        if (DataStore.serviceState.canStop) {
            SagerNet.stopService()
            toolbar.postDelayed({ updatePowerButton() }, 300)
            return
        }
        // 启动是异步准备：先在后台确认节点有效，再请求 VPN 权限。
        // 之前直接拿 selectedProxy 启动，如果它属于旧订阅（或已被删），服务会立刻失败，
        // 表现就是「点了启动但 VPN 图标根本不出现」。
        runOnDefaultDispatcher {
            val groupId = DataStore.currentGroupId()
            var selected = DataStore.selectedProxy
            if (selected > 0L) {
                val ent = SagerDatabase.proxyDao.getById(selected)
                if (ent == null || ent.groupId != groupId) {
                    selected = pickNodeForCurrentGroup()
                    DataStore.selectedProxy = selected
                    DataStore.currentProfile = selected
                    if (selected > 0L) DataStore.setGroupSelectedProxy(groupId, selected)
                }
            } else if (selected == 0L) {
                selected = pickNodeForCurrentGroup()
                DataStore.selectedProxy = selected
                DataStore.currentProfile = selected
                if (selected > 0L) DataStore.setGroupSelectedProxy(groupId, selected)
            }
            onMainDispatcher {
                when {
                    // 当前订阅一个节点都没有：引导去节点选择器
                    selected == 0L -> snackbar(R.string.topology_need_node)
                        .setAction(R.string.topology_pick_node) { openNodePicker(null) }
                        .show()
                    // 自动优选(-100)和正常节点都直接启动
                    else -> connect.launch(null)
                }
                toolbar.postDelayed({ updatePowerButton() }, 600)
            }
        }
    }

    /** 「添加方块」= 打开规则编辑，新建一条规则，主页上就会多一块磁贴。 */
    private fun openRuleEditor() {
        (activity as? MainActivity)?.pushFragment(RouteFragment())
    }

    /** 编辑模式开关：铅笔变对勾，并弹一条说明，告诉他怎么挪、怎么改大小。 */
    private fun setEditMode(on: Boolean) {
        editMode = on
        toolbar.menu.findItem(R.id.action_edit_tiles)?.apply {
            setIcon(if (on) R.drawable.ic_action_done else R.drawable.ic_image_edit)
            setTitle(if (on) R.string.home_edit_tiles_done else R.string.home_edit_tiles)
        }
        editHint.isVisible = on
        addTileButton.isVisible = on
        // 编辑模式下右下角让位给「添加方块」，启动/暂停按钮先收起来
        startStopFab.isVisible = !on
        renderTiles()
        if (on) snackbar(R.string.home_edit_tiles_on).show()
    }

    private fun toggleEditMode() = setEditMode(!editMode)

    private fun openNodePicker(rule: RuleEntity?) {
        pendingRule = rule
        val intent = Intent(requireContext(), ProfileSelectActivity::class.java)
        val selectedId = when {
            rule != null && rule.outbound > 0 -> rule.outbound
            rule != null && rule.outbound == DataStore.ID_AUTO_BEST -> DataStore.ID_AUTO_BEST
            else -> DataStore.selectedProxy
        }
        if (selectedId != 0L) intent.putExtra(ProfileSelectActivity.EXTRA_SELECTED_ID, selectedId)
        if (DataStore.selectedGroup > 0L) {
            intent.putExtra(ProfileSelectActivity.EXTRA_GROUP_ID, DataStore.selectedGroup)
        }
        selectOutbound.launch(intent)
    }

    private fun showHiddenRules() = runOnDefaultDispatcher {
        ProfileManager.getRules()
            .filter { it.enabled && !DataStore.isRuleShownOnHome(it.id) }
            .forEach { DataStore.setRuleShownOnHome(it.id, true) }
        loadRules()
    }

    private fun loadRules() = runOnDefaultDispatcher {
        // 后台线程一律用 Application 的 resources 取字符串：
        // 用 Fragment.getString 时，用户可能已切到别的页面（Fragment detach）→ IllegalStateException 崩溃
        val res = SagerNet.application.resources
        val all = ProfileManager.getRules()
        val shown = all.filter { it.enabled && DataStore.isRuleShownOnHome(it.id) }
        // 预取出口节点（带延迟），避免在绑定视图时查库
        val profiles = shown.mapNotNull { rule ->
            val p = if (rule.outbound > 0) SagerDatabase.proxyDao.getById(rule.outbound) else null
            if (p != null) rule.outbound to p else null
        }.toMap()
        // 有规则选了「自动选节点」时，顺手算出当前订阅里延迟最低的那个，显示真实走向
        val autoBestNode = if (shown.any { it.outbound == DataStore.ID_AUTO_BEST }) {
            SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                .filter { it.ping > 0 }.minByOrNull { it.ping }
        } else null
        val defaultId = DataStore.selectedProxy

        currentOutboundName = computeCurrentOutboundText()

        val items = ArrayList<TileItem>()
        var colorIndex = 0
        shown.forEach { rule ->
            val profile = profiles[rule.outbound]
            var detail = ""
            val (subtitle, color, icon) = when (rule.outbound) {
                -1L -> Triple(
                    res.getString(R.string.route_bypass),
                    PALETTE_GREEN,
                    R.drawable.ic_baseline_domain_24,
                )
                -2L -> Triple(
                    res.getString(R.string.route_block),
                    PALETTE_RED,
                    R.drawable.ic_baseline_warning_24,
                )
                DataStore.ID_AUTO_BEST -> {
                    // 规则选了「自动选节点」：主行固定显示「自动选路中」（表明一直处于 Auto 模式），
                    // 实际节点的名字+延迟放到下面一行更小的灰字，不抢主视觉。
                    val best = autoBestNode
                    detail = if (best != null) {
                        res.getString(R.string.home_tile_detail_current, best.displayName() + latencyText(best))
                    } else {
                        ""
                    }
                    Triple(
                        res.getString(R.string.home_tile_auto),
                        PROXY_PALETTES[colorIndex % PROXY_PALETTES.size],
                        RuleIconMapper.iconFor(rule),
                    )
                }
                else -> {
                    val name = profile?.displayName()
                        ?: res.getString(R.string.home_tile_no_node)
                    Triple(
                        name + latencyText(profile),
                        PROXY_PALETTES[colorIndex % PROXY_PALETTES.size],
                        RuleIconMapper.iconFor(rule),
                    )
                }
            }
            if (rule.outbound != -1L && rule.outbound != -2L) colorIndex++
            items.add(
                TileItem(
                    id = rule.id.toInt(),
                    title = rule.displayName(),
                    subtitle = subtitle,
                    detail = detail,
                    palette = color,
                    iconRes = icon,
                    active = DataStore.selectedProxy != 0L && rule.outbound == DataStore.selectedProxy,
                    rule = rule,
                ),
            )
        }

        onMainDispatcher {
            // loadRules 在后台线程执行，期间用户可能已经点左上角进了订阅页；
            // 此时 Fragment 已 detach，再碰 getString / 视图会抛 IllegalStateException。
            if (!viewReady || !isAdded || context == null) return@onMainDispatcher
            tileItems.clear()
            tileItems.addAll(items)
            renderTiles()
            bindStatusCard()
            // 默认分流现在由顶部状态卡代表，这里只有一条规则都没展示时才提示去加
            val isEmpty = shown.isEmpty()
            emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
            tileGrid.visibility = if (isEmpty) View.GONE else View.VISIBLE
            hiddenRulesView.text = getString(R.string.hidden_rules, hiddenCount(all))
            hiddenRulesView.visibility = if (hiddenCount(all) > 0) View.VISIBLE else View.GONE
        }
    }

    private fun hiddenCount(all: List<RuleEntity>): Int =
        all.count { it.enabled && !DataStore.isRuleShownOnHome(it.id) }

    private fun latencyText(profile: ProxyEntity?): String {
        val ping = profile?.ping ?: 0
        return when {
            ping > 0 -> " · ${ping} ms"
            // 可能从后台线程（loadRules）调用，不能用 Fragment.getString
            ping == -1 -> " · " + SagerNet.application.getString(R.string.unavailable)
            else -> ""
        }
    }

    // ---------------- 磁贴布局（顺序 / 尺寸） ----------------

    private fun loadTileLayout() {
        tileOrder = ArrayList(
            DataStore.homeTileOrder.split(",").mapNotNull { it.trim().toIntOrNull() },
        )
        tileSpans.clear()
        DataStore.homeTileSizes.split(",").forEach { part ->
            val kv = part.split(":")
            if (kv.size != 2) return@forEach
            val id = kv[0].trim().toIntOrNull() ?: return@forEach
            val wh = kv[1].trim().split("x")
            val w = wh.getOrNull(0)?.toIntOrNull() ?: 1
            val h = wh.getOrNull(1)?.toIntOrNull() ?: 1
            tileSpans[id] = intArrayOf(w, h)
        }
    }

    private fun saveTileLayout() {
        DataStore.homeTileOrder = tileOrder.joinToString(",")
        DataStore.homeTileSizes = tileSpans.entries.joinToString(",") {
            "${it.key}:${it.value[0]}x${it.value[1]}"
        }
    }

    private fun spanOf(id: Int): IntArray = tileSpans[id] ?: defaultSpan(id)

    private fun defaultSpan(id: Int): IntArray =
        if (id == 0) intArrayOf(2, 2) else intArrayOf(1, 1)

    private fun renderTiles() {
        if (!viewReady) return
        // 顺序：保存过的按保存顺序，新的规则补到末尾
        val known = tileOrder.filter { id -> tileItems.any { it.id == id } }
        val rest = tileItems.filter { it.id !in known }.map { it.id }
        val ordered = (known + rest).distinct()
        tileOrder = ArrayList(ordered)

        tileGrid.removeAllViews()
        ordered.forEach { id ->
            val item = tileItems.firstOrNull { it.id == id } ?: return@forEach
            val tile = layoutInflater.inflate(R.layout.layout_home_tile, tileGrid, false)
            bindTile(tile, item)
            val span = spanOf(item.id)
            tileGrid.addTile(tile, span[0], span[1])
        }
        editHint.isVisible = editMode
        addTileButton.isVisible = editMode
        startStopFab.isVisible = !editMode
    }

    private fun bindTile(tile: View, item: TileItem) {
        val title = tile.findViewById<TextView>(R.id.tile_title)
        val subtitle = tile.findViewById<TextView>(R.id.tile_subtitle)
        val detail = tile.findViewById<TextView>(R.id.tile_detail)
        val icon = tile.findViewById<androidx.appcompat.widget.AppCompatImageView>(R.id.tile_icon)
        val badge = tile.findViewById<TextView>(R.id.tile_size_badge)
        val dot = tile.findViewById<View>(R.id.tile_active_dot)

        title.text = item.title
        subtitle.text = item.subtitle
        detail.text = item.detail
        detail.isVisible = item.detail.isNotBlank()
        icon.setImageResource(item.iconRes)
        val bg = ContextCompat.getColor(requireContext(), item.palette.bg)
        val accent = ContextCompat.getColor(requireContext(), item.palette.accent)
        tile.backgroundTintList = ColorStateList.valueOf(bg)
        icon.imageTintList = ColorStateList.valueOf(accent)
        dot.backgroundTintList = ColorStateList.valueOf(accent)
        // 角标做成实心按钮：白字 + 同色系深底，一眼能看出是可以点的
        badge.setTextColor(ColorStateList.valueOf(ContextCompat.getColor(requireContext(), android.R.color.white)))
        badge.backgroundTintList = ColorStateList.valueOf(accent)
        dot.isVisible = item.active

        val span = spanOf(item.id)
        badge.text = getString(R.string.home_tile_size, span[0], span[1])
        badge.isVisible = editMode
        badge.setOnClickListener { cycleSize(item) }

        tile.setOnClickListener {
            // 编辑模式里点磁贴就是改大小（比找角标容易发现）
            if (editMode) {
                cycleSize(item)
                return@setOnClickListener
            }
            openNodePicker(item.rule)
        }
        tile.setOnLongClickListener {
            if (editMode) return@setOnLongClickListener true
            // 平时长按 = 进入编辑模式，这是「怎么挪、怎么改大小」最直接的入口
            tile.post { setEditMode(true) }
            true
        }

        if (editMode) attachDrag(tile, item) else tile.setOnTouchListener(null)
    }

    /** 循环改变磁贴大小：1×1 → 2×1 → 1×2 → 2×2 → 1×1。 */
    private fun cycleSize(item: TileItem) {
        val span = spanOf(item.id)
        // 注意：IntArray 是引用比较，indexOf 永远找不到，必须按内容找
        val currentIndex = SIZE_CYCLE.indexOfFirst { it[0] == span[0] && it[1] == span[1] }
            .let { if (it < 0) 0 else it }
        val next = SIZE_CYCLE[(currentIndex + 1) % SIZE_CYCLE.size]
        tileSpans[item.id] = intArrayOf(next[0], next[1])
        saveTileLayout()
        renderTiles()
        snackbar(getString(R.string.home_tile_resized, next[0], next[1])).show()
    }

    /** 编辑模式：长按拖动磁贴换位置。 */
    private fun attachDrag(tile: View, item: TileItem) {
        val detector = GestureDetector(
            requireContext(),
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onLongPress(e: MotionEvent) {
                    dragging = true
                    dragDownRawX = e.rawX
                    dragDownRawY = e.rawY
                    // 关键：磁贴外面套着 NestedScrollView，不打招呼的话
                    // 手指一竖着划，滚动容器就把手势抢走，磁贴根本拖不动。
                    tile.parent?.requestDisallowInterceptTouchEvent(true)
                    tile.elevation = dpToPx(16).toFloat()
                    tile.scaleX = 1.05f
                    tile.scaleY = 1.05f
                    tile.alpha = 0.95f
                }
            },
        )
        tile.setOnTouchListener { v, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (dragging) {
                    v.translationX = event.rawX - dragDownRawX
                    v.translationY = event.rawY - dragDownRawY
                    highlightDropTarget(v)
                    true
                } else false
                MotionEvent.ACTION_UP -> if (dragging) {
                    finishDrag(v, item, true)
                    true
                } else false
                MotionEvent.ACTION_CANCEL -> if (dragging) {
                    finishDrag(v, item, false)
                    true
                } else false
                else -> false
            }
        }
    }

    /** 拖动时把「会落到哪一块」的那块缩小一点，让人一眼看出来。 */
    private fun highlightDropTarget(dragged: View) {
        val centerX = dragged.left + dragged.translationX + dragged.width / 2f
        val centerY = dragged.top + dragged.translationY + dragged.height / 2f
        var best: View? = null
        var bestDist = Float.MAX_VALUE
        for (i in 0 until tileGrid.childCount) {
            val child = tileGrid.getChildAt(i)
            if (child === dragged) continue
            val dx = (child.left + child.width / 2f) - centerX
            val dy = (child.top + child.height / 2f) - centerY
            val dist = abs(dx) + abs(dy)
            if (dist < bestDist) {
                bestDist = dist
                best = child
            }
        }
        if (best !== dropTarget) {
            dropTarget?.let {
                it.scaleX = 1f
                it.scaleY = 1f
                it.alpha = 1f
            }
            dropTarget = best
            best?.let {
                it.scaleX = 0.94f
                it.scaleY = 0.94f
                it.alpha = 0.7f
            }
        }
    }

    /** 松手：找到离得最近的那块磁贴，把自己挪到那个位置。 */
    private fun finishDrag(dragged: View, item: TileItem, committed: Boolean) {
        dragging = false
        // 关键：落点必须在复位 translation 之前算。
        // 之前先把 translation 清零再算中心，结果永远等于原位 —— 拖了半天等于没拖。
        val offsetX = dragged.translationX
        val offsetY = dragged.translationY
        val centerX = dragged.left + offsetX + dragged.width / 2f
        val centerY = dragged.top + offsetY + dragged.height / 2f
        dragged.translationX = 0f
        dragged.translationY = 0f
        dragged.elevation = 0f
        dragged.scaleX = 1f
        dragged.scaleY = 1f
        dragged.alpha = 1f
        dropTarget?.let {
            it.scaleX = 1f
            it.scaleY = 1f
            it.alpha = 1f
        }
        dropTarget = null

        if (!committed) {
            renderTiles()
            return
        }

        // 只是长按没真挪动，别把它当成换位（否则长按一下就莫名其妙跟旁边的磁贴换了位置）
        if (abs(offsetX) < dpToPx(16) && abs(offsetY) < dpToPx(16)) {
            renderTiles()
            return
        }

        var bestIndex = -1
        var bestDist = Float.MAX_VALUE
        for (i in 0 until tileGrid.childCount) {
            val child = tileGrid.getChildAt(i)
            if (child === dragged) continue
            val dx = (child.left + child.width / 2f) - centerX
            val dy = (child.top + child.height / 2f) - centerY
            val dist = abs(dx) + abs(dy)
            if (dist < bestDist) {
                bestDist = dist
                bestIndex = i
            }
        }
        if (bestIndex >= 0) {
            val from = tileOrder.indexOf(item.id)
            if (from >= 0 && from != bestIndex) {
                tileOrder.removeAt(from)
                // 插到目标原来的位置上：把磁贴从 from 摘走后，后面的下标会整体前移一位，
                // 所以这里直接用目标原下标插入，才是「插到它原来的位置」而不是「插到它前面」。
                tileOrder.add(bestIndex.coerceIn(0, tileOrder.size), item.id)
                saveTileLayout()
            }
        }
        renderTiles()
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    companion object {
        private val SIZE_CYCLE = arrayOf(
            intArrayOf(1, 1),
            intArrayOf(2, 1),
            intArrayOf(1, 2),
            intArrayOf(2, 2),
        )

        private val PALETTE_INDIGO = TilePalette(R.color.tile_bg_indigo, R.color.tile_accent_indigo)
        private val PALETTE_TEAL = TilePalette(R.color.tile_bg_teal, R.color.tile_accent_teal)
        private val PALETTE_PURPLE = TilePalette(R.color.tile_bg_purple, R.color.tile_accent_purple)
        private val PALETTE_PINK = TilePalette(R.color.tile_bg_pink, R.color.tile_accent_pink)
        private val PALETTE_GREEN = TilePalette(R.color.tile_bg_green, R.color.tile_accent_green)
        private val PALETTE_RED = TilePalette(R.color.tile_bg_red, R.color.tile_accent_red)
        private val PALETTE_AMBER = TilePalette(R.color.tile_bg_amber, R.color.tile_accent_amber)
        private val PALETTE_SLATE = TilePalette(R.color.tile_bg_slate, R.color.tile_accent_slate)

        /** 走代理的规则按顺序取色，做出拼贴墙那种多彩但不刺眼的效果。 */
        private val PROXY_PALETTES = arrayOf(
            PALETTE_INDIGO,
            PALETTE_TEAL,
            PALETTE_PURPLE,
            PALETTE_PINK,
            PALETTE_SLATE,
            PALETTE_AMBER,
        )
    }
}
