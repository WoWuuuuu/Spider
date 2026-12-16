package io.nekohasekai.sagernet.ui.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/**
 * 拼贴式磁贴网格（Windows Phone 风格）。
 *
 * 每个子 View 可以占 spanWidth × spanHeight 个格子；按加入顺序自动排布，
 * 格子之间留 gap。外面再包一层 NestedScrollView 就能正常滚动。
 */
class MosaicLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    var columns = 3
        set(value) {
            field = value.coerceAtLeast(1)
            requestLayout()
        }

    var gap = dp(6)
        set(value) {
            field = value
            requestLayout()
        }

    var horizontalPadding = dp(12)
        set(value) {
            field = value
            requestLayout()
        }

    var verticalPadding = dp(10)
        set(value) {
            field = value
            requestLayout()
        }

    // 注意：不能用 ViewGroup.LayoutParams(context, attrs)——attrs 里没有
    // layout_width/layout_height 时它会直接抛 "You must supply a layout_width attribute"。
    class LayoutParams : ViewGroup.MarginLayoutParams {
        var spanWidth = 1
        var spanHeight = 1

        constructor(width: Int, height: Int) : super(width, height)

        constructor(context: Context, attrs: AttributeSet?) : super(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    override fun generateDefaultLayoutParams() =
        LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    override fun generateLayoutParams(attrs: AttributeSet) = LayoutParams(context, attrs)

    override fun generateLayoutParams(p: ViewGroup.LayoutParams) = LayoutParams(p.width, p.height)

    override fun checkLayoutParams(p: ViewGroup.LayoutParams) = p is LayoutParams

    /** 加一块磁贴：spanW 跨几列、spanH 跨几行。 */
    fun addTile(view: View, spanW: Int = 1, spanH: Int = 1) {
        val lp = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lp.spanWidth = spanW.coerceIn(1, columns)
        lp.spanHeight = spanH.coerceIn(1, 2)
        view.layoutParams = lp
        addView(view)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private data class Pos(val row: Int, val col: Int)

    /** 按顺序把磁贴塞进网格：第一块找得到空位就放，放不下就往下开新行。 */
    private fun layoutPositions(): List<Pos> {
        val result = ArrayList<Pos>(childCount)
        val occupancy = ArrayList<MutableList<Boolean>>()
        fun ensureRows(count: Int) {
            while (occupancy.size < count) occupancy.add(MutableList(columns) { false })
        }
        for (i in 0 until childCount) {
            val lp = getChildAt(i).layoutParams as LayoutParams
            val w = lp.spanWidth.coerceIn(1, columns)
            val h = lp.spanHeight.coerceIn(1, 2)
            var placed = false
            var row = 0
            while (!placed) {
                ensureRows(row + h)
                for (col in 0..columns - w) {
                    var free = true
                    for (rr in row until row + h) {
                        for (cc in col until col + w) {
                            if (occupancy[rr][cc]) {
                                free = false
                                break
                            }
                        }
                        if (!free) break
                    }
                    if (free) {
                        for (rr in row until row + h) {
                            for (cc in col until col + w) occupancy[rr][cc] = true
                        }
                        result.add(Pos(row, col))
                        placed = true
                        break
                    }
                }
                if (!placed) row++
            }
        }
        return result
    }

    private fun cellSize(): Int {
        val available = (measuredWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) -
                horizontalPadding * 2
        return ((available - gap * (columns - 1)) / columns).coerceAtLeast(1)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, MeasureSpec.getSize(widthMeasureSpec))
        val cell = cellSize()
        val positions = layoutPositions()
        var rows = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as LayoutParams
            val w = cell * lp.spanWidth + gap * (lp.spanWidth - 1)
            val h = cell * lp.spanHeight + gap * (lp.spanHeight - 1)
            child.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
            )
            val pos = positions.getOrNull(i) ?: continue
            rows = maxOf(rows, pos.row + lp.spanHeight)
        }
        val height = verticalPadding * 2 + rows * cell + (rows - 1).coerceAtLeast(0) * gap
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cell = cellSize()
        val positions = layoutPositions()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as LayoutParams
            val pos = positions.getOrNull(i) ?: continue
            val x = horizontalPadding + pos.col * (cell + gap)
            val y = verticalPadding + pos.row * (cell + gap)
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }
}
