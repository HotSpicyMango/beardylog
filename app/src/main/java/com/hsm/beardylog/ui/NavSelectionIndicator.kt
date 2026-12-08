package com.hsm.beardylog.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.PathInterpolator
import com.google.android.material.navigation.NavigationBarView

/**
 * 하단바·레일의 선택 배경을 항목마다 따로 칠하지 않고, 바 배경에 알약 하나를 그려 선택이 바뀔 때 미끄러지듯 옮긴다.
 * 선택은 탭, 밀어서 고르기(NavBarScrubber), 코드(selectedItemId) 어디서 바뀌든 그리기 직전에 확인해 따라간다.
 */
class NavSelectionIndicator(
    private val nav: NavigationBarView,
    color: Int,
    private val radius: Float,
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val current = RectF()
    private val from = RectF()
    private val to = RectF()
    private val itemBounds = Rect()
    private var targetId = View.NO_ID
    private var animator: ValueAnimator? = null
    /** 밀어서 고르는 중 손가락 위치(바 안 좌표). null이면 선택된 항목을 따라간다. */
    private var dragPos: Float? = null
    /** 끌기를 막 끝냄: 선택이 그대로여도 놓은 자리에서 제자리로 미끄러져 돌아간다 */
    private var settleFromDrag = false

    /** 손가락 위치에 알약 중심을 둔다(첫·마지막 항목 밖으로는 안 나간다). null이면 끌기를 끝낸다. */
    fun dragTo(pos: Float?) {
        if (pos == null) {
            if (dragPos != null) settleFromDrag = true
            dragPos = null
        } else {
            animator?.cancel()
            dragPos = pos
        }
        nav.invalidate()
    }

    fun attach() {
        nav.itemBackground = null // 항목별 선택 배경은 끄고 이 알약만 쓴다
        nav.background = this
        nav.viewTreeObserver.addOnPreDrawListener {
            sync()
            true
        }
    }

    private fun sync() {
        dragPos?.let { pos ->
            if (followFinger(pos)) invalidateSelf()
            return
        }
        val id = checkedId()
        if (!itemRect(id, to)) return
        val fromDrag = settleFromDrag
        settleFromDrag = false
        if (id != targetId || (fromDrag && current != to)) {
            val first = targetId == View.NO_ID || current.isEmpty
            targetId = id
            animator?.cancel()
            if (first) {
                current.set(to)
                invalidateSelf()
                return
            }
            from.set(current)
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = SLIDE_DURATION_MS
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f) // 빠르게 출발해 부드럽게 멈춤
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    // 목적지는 매 프레임 다시 읽은 to를 쓴다(바 크기가 바뀌어도 어긋나지 않게)
                    current.set(
                        from.left + (to.left - from.left) * f,
                        from.top + (to.top - from.top) * f,
                        from.right + (to.right - from.right) * f,
                        from.bottom + (to.bottom - from.bottom) * f,
                    )
                    invalidateSelf()
                }
                start()
            }
        } else if (animator?.isRunning != true && current != to) {
            current.set(to) // 회전·크기 변경 등으로 항목 위치만 바뀐 경우
            invalidateSelf()
        }
    }

    /** 항목 크기의 알약을 손가락 위치에 둔다. 세로 레일이면 y축을 따른다. */
    private fun followFinger(pos: Float): Boolean {
        val firstId = nav.menu.getItem(0).itemId
        val lastId = nav.menu.getItem(nav.menu.size() - 1).itemId
        val first = RectF()
        val last = RectF()
        if (!itemRect(firstId, first) || !itemRect(lastId, last)) return false
        val vertical = last.top > first.bottom - 1
        if (vertical) {
            val half = first.height() / 2
            val center = pos.coerceIn(first.centerY(), last.centerY())
            current.set(first.left, center - half, first.right, center + half)
        } else {
            val half = first.width() / 2
            val center = pos.coerceIn(first.centerX(), last.centerX())
            current.set(center - half, first.top, center + half, first.bottom)
        }
        return true
    }

    private fun checkedId(): Int {
        for (i in 0 until nav.menu.size()) {
            val item = nav.menu.getItem(i)
            if (item.isChecked) return item.itemId
        }
        return View.NO_ID
    }

    private fun itemRect(id: Int, out: RectF): Boolean {
        if (id == View.NO_ID) return false
        val item = nav.findViewById<View>(id) ?: return false
        if (item.width == 0 || item.height == 0) return false
        itemBounds.set(0, 0, item.width, item.height)
        nav.offsetDescendantRectToMyCoords(item, itemBounds)
        out.set(itemBounds)
        return true
    }

    override fun draw(canvas: Canvas) {
        if (!current.isEmpty) canvas.drawRoundRect(current, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val SLIDE_DURATION_MS = 260L
    }
}
