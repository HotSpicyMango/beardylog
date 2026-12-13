package com.hsm.beardylog.ui

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.google.android.material.navigation.NavigationBarView
import kotlin.math.abs

/**
 * 하단바(폰)·레일(넓은 화면)을 누른 채 밀면 선택 배경(알약)만 손가락을 따라 움직이고, 손을 뗀 위치의 탭으로 한 번만 바뀐다.
 * 미는 동안 손가락 아래 항목의 아이콘·글자 색만 선택된 것처럼 바꾸고(리스너를 거치지 않아 진동·화면 전환 없음),
 * 손을 떼면 원래 선택으로 되돌린 뒤 정식으로 한 번만 바꾼다.
 * 항목 뷰가 터치를 먼저 가져가므로 Activity.dispatchTouchEvent에서 먼저 받아 처리한다.
 */
class NavBarScrubber(
    private val nav: NavigationBarView,
    private val vertical: Boolean,
    private val currentId: () -> Int,
    private val onCommit: (Int) -> Unit,
    /** 바 안 좌표(가로 바는 x, 레일은 y)로 알약을 옮긴다. null이면 끌기 끝. */
    private val onDrag: (Float?) -> Unit,
    /** 바가 눌려 커져 있는 배율. 화면 좌표를 바 안 좌표로 되돌릴 때 나눈다. */
    private val scale: () -> Float = { 1f },
) {
    private val slop = ViewConfiguration.get(nav.context).scaledTouchSlop
    private val location = IntArray(2)
    private var tracking = false
    private var scrubbing = false
    private var downX = 0f
    private var downY = 0f
    private var hoverId = View.NO_ID
    private var startId = View.NO_ID

    /** true면 이 이벤트는 밀어서 고르기가 소비했다. 시작하는 순간 cancelOthers로 항목의 눌림 상태를 취소한다. */
    fun onTouch(event: MotionEvent, cancelOthers: (MotionEvent) -> Unit): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = nav.isShown && isInside(nav, event.rawX, event.rawY)
                if (tracking) clearTooltips()
                scrubbing = false
                downX = event.rawX
                downY = event.rawY
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                if (!scrubbing) {
                    val along = abs(if (vertical) event.rawY - downY else event.rawX - downX)
                    val across = abs(if (vertical) event.rawX - downX else event.rawY - downY)
                    // 바를 따라 움직일 때만 시작한다. 바를 벗어나는 방향(위로 쓸기 등)은 원래 동작에 맡긴다
                    if (along < slop || along <= across) return false
                    scrubbing = true
                    hoverId = currentId()
                    startId = hoverId
                    MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }.also {
                        cancelOthers(it)
                        it.recycle()
                    }
                }
                itemAt(event.rawX, event.rawY).takeIf { it != View.NO_ID && it != hoverId }?.let {
                    hoverId = it
                    showChecked(it)
                }
                nav.getLocationOnScreen(location)
                onDrag((if (vertical) event.rawY - location[1] else event.rawX - location[0]) / scale())
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                if (!scrubbing) return false
                scrubbing = false
                val commit = event.actionMasked == MotionEvent.ACTION_UP && hoverId != startId
                // 보이기만 바꾼 선택을 되돌려야 selectedItemId가 재선택이 아닌 새 선택으로 처리된다
                showChecked(startId)
                // 알약은 놓은 자리에서 최종 탭(또는 원래 탭) 자리로 미끄러져 들어간다
                onDrag(null)
                if (commit) onCommit(hoverId) // 진동은 탭 선택 리스너가 한 번 울린다
                return true
            }
            else -> return scrubbing
        }
    }

    /** 길게 누르면 뜨는 항목 이름 말풍선을 끈다. 항목 뷰는 선택이 바뀔 때마다 말풍선을 다시 켜므로,
     *  항목이 길게 누르기를 재기 시작하기 전(누르는 순간)마다 지운다. 말풍선이 없으면 길게 눌렀다 떼도 그 탭이 선택된다. */
    private fun clearTooltips() {
        for (i in 0 until nav.menu.size()) {
            nav.findViewById<View>(nav.menu.getItem(i).itemId)?.let { androidx.appcompat.widget.TooltipCompat.setTooltipText(it, null) }
        }
    }

    /** 메뉴 항목 체크만 바꿔 색을 옮긴다. 선택 리스너는 부르지 않는다. */
    private fun showChecked(id: Int) {
        nav.menu.findItem(id)?.isChecked = true
    }

    /** 손가락 위치에 있는 항목. 바 끝을 넘어가면 가장 가까운 항목을 고른다. */
    private fun itemAt(rawX: Float, rawY: Float): Int {
        val pos = if (vertical) rawY else rawX
        var nearest = View.NO_ID
        var nearestDistance = Float.MAX_VALUE
        for (i in 0 until nav.menu.size()) {
            val id = nav.menu.getItem(i).itemId
            val item = nav.findViewById<View>(id) ?: continue
            item.getLocationOnScreen(location)
            val start = (if (vertical) location[1] else location[0]).toFloat()
            val end = start + (if (vertical) item.height else item.width) * scale()
            if (pos in start..end) return id
            val distance = abs(pos - (start + end) / 2)
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearest = id
            }
        }
        return nearest
    }

    private fun isInside(view: View, rawX: Float, rawY: Float): Boolean {
        view.getLocationOnScreen(location)
        return rawX >= location[0] && rawX <= location[0] + view.width &&
            rawY >= location[1] && rawY <= location[1] + view.height
    }
}
