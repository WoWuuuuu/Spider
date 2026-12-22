package io.nekohasekai.sagernet.bg

import android.os.SystemClock
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ui.NodeRegion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import libcore.Libcore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 自动选路（App 层实现，对齐 Hiddify 的 keep-top + first-alive）：
 *
 * 1. 连接前：把订阅里所有节点全测一遍，按「先找到足够多的可用节点就停」的方式选秀，
 *    只保留前 keep-top 个可用节点作为「清醒」候选；其余节点保持休眠（不参与自动选择）。
 * 2. 连接后：后台定时健康检查当前节点；挂了就按顺序测试候选节点，切到下一个可用的
 *    （通过 sing-box 的 selector 热切换，不用重连）；定期还会复测候选节点，按策略决定是否换节点。
 *
 * 底层内核只有 selector / urltest，没有 Hiddify 的 balance 组，所以「分散 / 抖动」仍然是近似，
 * 但「先全测选前 N 个」「挂了按顺序找下一个」现在是真正按 Hiddify 的语义在跑。
 */
object AutoSelector {

    private const val HEALTH_CHECK_INTERVAL_MS = 15_000L
    private const val HEALTH_CHECK_TIMEOUT_MS = 4_000

    /** 节点选择器里选过的地区（空 = 不限地区）。自动选路只在选中的地区里挑节点。 */
    private fun regionFilter(): Set<String> =
        DataStore.nodeRegionFilter.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** 按地区筛选候选节点；筛选后一个都不剩时退回全部，避免因为换组/旧筛选把连接卡死。 */
    private fun allowed(nodes: List<ProxyEntity>): List<ProxyEntity> {
        val regions = regionFilter()
        if (regions.isEmpty()) return nodes
        val hit = nodes.filter { NodeRegion.codeOf(it) in regions }
        return if (hit.isEmpty()) nodes else hit
    }

    /** 先找到多少个可用节点就结束选秀：keep=5 → 20，keep=1 → 4，keep=30 → 60（同 Hiddify）。 */
    fun firstFoundCount(keep: Int): Int =
        if (keep <= 0) 0 else maxOf(2 * keep, minOf(20, 4 * keep))

    /** 当前策略下候选节点的顺序。 */
    private fun ordered(list: List<ProxyEntity>): List<ProxyEntity> =
        when (DataStore.autoSelectStrategy) {
            // 首个可用：按订阅里的原始顺序找第一个能用的
            "first-alive" -> list.sortedBy { it.userOrder }
            else -> list.sortedWith(compareBy({ it.ping }, { it.userOrder }))
        }

    private fun toleranceFor(strategy: String): Int = when (strategy) {
        "stable", "first-alive" -> Int.MAX_VALUE
        "streaming" -> 300
        "spread" -> 0
        "gaming" -> 20
        else -> 10 // lowest（Auto select best node 默认策略）：只要明显更快就切，别锁死
    }

    /** 当前组里按策略排序最优的「已测可用」节点。 */
    private fun bestAlive(groupId: Long): ProxyEntity? =
        ordered(allowed(SagerDatabase.proxyDao.getByGroup(groupId)).filter { it.ping > 0 })
            .firstOrNull()

    /**
     * 是否应该从 current 切到更优的 best。
     * stable / first-alive 是「选定后保持」策略，永不因「更好」主动切（只在挂了时 failover）。
     */
    private fun shouldSwitch(current: ProxyEntity?, best: ProxyEntity?): Boolean {
        if (best == null) return false
        if (current == null || current.id == best.id) return false
        if (current.ping <= 0) return true // 当前节点已失效
        return when (DataStore.autoSelectStrategy) {
            "stable", "first-alive" -> false
            else -> best.ping + toleranceFor(DataStore.autoSelectStrategy) < current.ping
        }
    }

    /**
     * 用数据库里最新的测速结果评估一次切优（不重新测速，开销极小）。
     * 用户手动测速、后台复测写回的新 ping 都会被这里立即采纳 —— 这是 Auto 真正「持续选最优」的关键。
     */
    private fun applyBestFromDb(proxy: ProxyInstance, groupId: Long, currentId: Long): ProxyEntity? {
        val best = bestAlive(groupId) ?: return null
        val current = SagerDatabase.proxyDao.getById(currentId)
        if (!shouldSwitch(current, best)) return null
        if (selectNode(proxy, best)) {
            DataStore.autoActiveNodeId = best.id
            Logs.d("AutoSelector switch to better #${best.id} (${best.displayName()}) ping=${best.ping}, was #$currentId (${current?.ping})")
            return best
        }
        return null
    }

    private fun retestIntervalMs(): Long {
        val minutes = if (DataStore.autoSelectStrategy == "gaming") {
            1
        } else {
            DataStore.autoSelectInterval.toIntOrNull()?.coerceAtLeast(1) ?: 10
        }
        return minutes * 60_000L
    }

    /**
     * 并发测速一批节点，结果写回数据库；[stopAfter] > 0 时，凑够这么多可用节点就提前收工。
     * 返回「本次真的测到的」节点 id → 延迟（>0 可用，-1 失败）。
     */
    private suspend fun testNodes(
        nodes: List<ProxyEntity>,
        stopAfter: Int = 0,
        concurrency: Int = 6,
    ): Map<Long, Int> {
        if (nodes.isEmpty()) return emptyMap()
        val results = ConcurrentHashMap<Long, Int>()
        val queue = ConcurrentLinkedQueue(nodes)
        val working = AtomicInteger(0)
        val stop = AtomicBoolean(false)
        coroutineScope {
            val workers = minOf(concurrency, nodes.size)
            val jobs = (0 until workers).map { index ->
                launch(Dispatchers.IO) {
                    if (index > 0) delay(index * 80L)
                    val tester = UrlTest()
                    while (isActive && !stop.get()) {
                        val entity = queue.poll() ?: break
                        val ping = try {
                            tester.doTest(entity)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logs.w("AutoSelector test error on #${entity.id}: ${e.message}")
                            -1
                        }
                        val normalized = if (ping > 0) ping else -1
                        entity.ping = normalized
                        entity.status = if (normalized > 0) 1 else 2
                        results[entity.id] = normalized
                        runCatching { ProfileManager.updateProfile(entity) }
                        if (normalized > 0 && stopAfter > 0 &&
                            working.incrementAndGet() >= stopAfter
                        ) {
                            stop.set(true)
                        }
                    }
                }
            }
            jobs.joinAll()
        }
        return results
    }

    /** 选秀：全测订阅节点，只留前 keep-top 个可用节点作为清醒候选，返回选中的节点。 */
    suspend fun pick(groupId: Long): ProxyEntity? {
        val all = allowed(SagerDatabase.proxyDao.getByGroup(groupId))
        if (all.isEmpty()) return null
        val keep = DataStore.keepTopCount.coerceAtLeast(1)
        val firstAlive = DataStore.autoSelectStrategy == "first-alive"
        // 首个可用：按订阅顺序一个一个测，找到第一个能用的就停；其它策略：凑够一批可用节点就停
        val stopAfter = if (firstAlive) 1 else firstFoundCount(keep)
        val results = testNodes(
            all,
            stopAfter = stopAfter,
            concurrency = if (firstAlive) 1 else 6,
        )

        // 本次没测到的节点（因为提前收工）标记为未测，避免旧延迟干扰下一轮排序
        val untouched = all.filter { !results.containsKey(it.id) }
        if (untouched.isNotEmpty()) {
            untouched.forEach {
                it.ping = 0
                it.status = 0
            }
            runCatching { ProfileManager.updateProfile(untouched) }
        }

        val alive = all.filter { (results[it.id] ?: -1) > 0 }
        if (alive.isEmpty()) return null
        val chosen = ordered(alive).first()
        DataStore.autoActiveNodeId = chosen.id
        Logs.d("AutoSelector picked #${chosen.id} (${chosen.displayName()}) ping=${chosen.ping} strategy=${DataStore.autoSelectStrategy}")
        return chosen
    }

    private fun selectNode(proxy: ProxyInstance, entity: ProxyEntity): Boolean {
        val tag = proxy.config.profileTagMap[entity.id] ?: return false
        val ok = runCatching { proxy.box.selectOutbound(tag) }.getOrDefault(false)
        Logs.d("AutoSelector selectOutbound #${entity.id} tag=$tag ok=$ok")
        return ok
    }

    private fun activeCandidates(groupId: Long): List<ProxyEntity> {
        val keep = DataStore.keepTopCount.coerceAtLeast(1)
        val all = allowed(SagerDatabase.proxyDao.getByGroup(groupId))
        // 已知可用（ping>0）按策略取前 keep 个值班节点 + 全部未测新节点（ping==0）。
        // 新订阅节点必须进池，否则永远没机会冒头；ping==-1 明确失败的暂时排除（手动测速或全量 pick 会复活）。
        val tested = all.filter { it.ping > 0 }
        val untested = all.filter { it.ping == 0 }
        return (ordered(tested).take(keep) + untested).distinctBy { it.id }
    }

    /** 当前节点挂了：按顺序测试候选节点，切到下一个可用的；候选全挂则重新全量选秀。 */
    private suspend fun failover(
        proxy: ProxyInstance,
        groupId: Long,
        currentId: Long,
    ): ProxyEntity? {
        val candidates = activeCandidates(groupId)
        val currentIndex = candidates.indexOfFirst { it.id == currentId }
        // 从当前节点的下一个开始轮询，当前节点本身最后再试
        val rotated = if (currentIndex >= 0) {
            candidates.drop(currentIndex + 1) + candidates.take(currentIndex + 1)
        } else {
            candidates
        }
        val tester = UrlTest()
        for (entity in rotated) {
            val ping = try {
                tester.doTest(entity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                -1
            }
            val normalized = if (ping > 0) ping else -1
            entity.ping = normalized
            entity.status = if (normalized > 0) 1 else 2
            runCatching { ProfileManager.updateProfile(entity) }
            if (normalized > 0) {
                if (selectNode(proxy, entity)) {
                    DataStore.autoActiveNodeId = entity.id
                    return entity
                }
            }
        }
        // 候选都不行：重新全量测一遍，选一个能用的（config 里包含全部节点，可直接热切）
        val picked = pick(groupId) ?: return null
        return if (selectNode(proxy, picked)) picked else null
    }

    /** 定期复测候选节点，按策略决定是否切换（lowest/streaming/spread/gaming 看容差，stable/first-alive 不主动切）。 */
    private suspend fun retest(
        proxy: ProxyInstance,
        groupId: Long,
        currentId: Long,
    ): ProxyEntity? {
        val candidates = activeCandidates(groupId)
        if (candidates.isEmpty()) return null
        val results = testNodes(candidates)
        val alive = candidates.filter { (results[it.id] ?: -1) > 0 }
        if (alive.isEmpty()) return null
        val current = SagerDatabase.proxyDao.getById(currentId)
        // 当前节点本次复测没通过 → 走 failover 从候选里找下一个可用的
        if (current == null || (results[currentId] ?: -1) <= 0) {
            return failover(proxy, groupId, currentId)
        }
        // 当前节点还活着：只要按策略判定有更优节点就热切换（不再锁死旧节点）
        return applyBestFromDb(proxy, groupId, currentId)
    }

    /** 连接成功后启动后台守护：立即后台选秀一次 + 健康检查 + 挂了切换 + 定期复测。 */
    fun startMonitor(service: BaseService.Interface, groupId: Long): Job =
        CoroutineScope(Dispatchers.IO).launch {
            var currentId = DataStore.autoActiveNodeId
            var nextRetestAt = SystemClock.elapsedRealtime() + retestIntervalMs()
            var consecutiveFails = 0
            try {
                // 连接后立即后台选秀（不阻塞连接）：测候选池（含新节点），按策略选出最优。
                // 关键：选出的最优只要比当前节点好就热切换过去 —— 当前节点活着也照切，
                // 这才是「Auto select best node」的语义（持续保持最优，而不是选一次就锁死）。
                runCatching {
                    val proxy = service.data.proxy
                    if (proxy != null) {
                        var picked: ProxyEntity? = null
                        val pool = activeCandidates(groupId)
                        if (pool.isNotEmpty()) {
                            val results = testNodes(pool)
                            val alive = pool.filter { (results[it.id] ?: -1) > 0 }
                            if (alive.isNotEmpty()) picked = ordered(alive).first()
                        }
                        if (picked == null) picked = runCatching { pick(groupId) }.getOrNull()
                        if (picked != null) {
                            val current = SagerDatabase.proxyDao.getById(currentId)
                            if (shouldSwitch(current, picked) && selectNode(proxy, picked)) {
                                val wasId = currentId
                                DataStore.autoActiveNodeId = picked.id
                                currentId = picked.id
                                Logs.d("AutoSelector initial switch to #${picked.id} (${picked.displayName()}) ping=${picked.ping}, was #$wasId")
                            }
                        }
                    }
                }
                while (isActive) {
                    delay(HEALTH_CHECK_INTERVAL_MS)
                    val proxy = service.data.proxy ?: break
                    if (service.data.state != BaseService.State.Connected) continue
                    val box = runCatching { proxy.box }.getOrNull() ?: continue

                    val healthy = runCatching {
                        Libcore.urlTest(box, DataStore.connectionTestURL, HEALTH_CHECK_TIMEOUT_MS) > 0
                    }.getOrDefault(false)

                    if (!healthy) {
                        consecutiveFails++
                        if (consecutiveFails >= 2) {
                            consecutiveFails = 0
                            val switched = failover(proxy, groupId, currentId)
                            if (switched != null) {
                                currentId = switched.id
                                nextRetestAt = SystemClock.elapsedRealtime() + retestIntervalMs()
                            }
                        }
                        continue
                    }
                    consecutiveFails = 0

                    // 每次健康检查都用数据库里最新的 ping 评估一次切优（开销极小，不重新测速）。
                    // 用户手动测速写入的新结果、或后台复测的结果，都能在 15 秒内被采纳，
                    // 不用再等 10 分钟的复测周期 —— 这是「持续保持最优」的关键一环。
                    runCatching {
                        val switched = applyBestFromDb(proxy, groupId, currentId)
                        if (switched != null) currentId = switched.id
                    }

                    if (SystemClock.elapsedRealtime() >= nextRetestAt) {
                        nextRetestAt = SystemClock.elapsedRealtime() + retestIntervalMs()
                        val switched = retest(proxy, groupId, currentId)
                        if (switched != null) {
                            currentId = switched.id
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w("AutoSelector monitor stopped: ${e.message}", e)
            }
        }
}
