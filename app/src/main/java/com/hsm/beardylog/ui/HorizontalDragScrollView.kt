package com.hsm.beardylog.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import kotlin.math.abs

/**
 * 세로 ScrollView 안에 들어간 가로 스크롤.
 * 기본 동작은 세로로 터치 슬롭만 움직여도 부모가 가로채서 살짝 대각선이어도 세로로 넘어간다.
 * 처음 움직임에서 세로가 더 클 때만 부모에게 넘긴다.
 */
class HorizontalDragScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : HorizontalScrollView(context, attrs) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var decided = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                val canScroll = canScrollHorizontally(1) || canScrollHorizontally(-1)
                decided = !canScroll
                if (canScroll) parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (!decided) {
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (dy > touchSlop && dy > dx) {
                    decided = true
                    parent?.requestDisallowInterceptTouchEvent(false)
                } else if (dx > touchSlop) {
                    decided = true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }
}
