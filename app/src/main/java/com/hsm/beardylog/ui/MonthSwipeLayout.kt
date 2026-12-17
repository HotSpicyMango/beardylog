package com.hsm.beardylog.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.hsm.beardylog.pageOpenInterpolator
import kotlin.math.abs

/**
 * 가로로 끌어 달을 넘기는 달력 칸. [current]가 지금 달이고, 이전·다음 달은 멈춰 있을 때 미리 만들어
 * 양옆에 숨겨 둔다. 끌면 세 장이 한 줄로 손가락을 따라 움직이고, 충분히 끌거나 튕기면 옆 달이 그대로
 * 지금 달이 되며 [onSwipe]로 방향을 알린다. 밀려 난 달은 버리지 않고 반대편 옆 달로 다시 쓴다.
 * 세로 움직임이 먼저면 가로채지 않아 부모 ScrollView가 그대로 스크롤한다.
 */
class MonthSwipeLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /** 1이면 다음 달(왼쪽으로 밂), -1이면 이전 달. 불릴 때 옆 달 달력은 이미 지금 달로 자리 잡는 중이다. */
    var onSwipe: ((direction: Int) -> Unit)? = null

    /** 지금 달을 기준으로 옆 달 달력을 만들어 준다. -1은 이전 달, 1은 다음 달. */
    var pageProvider: ((direction: Int) -> View)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingVelocity = 400 * resources.displayMetrics.density
    private val pageGap = 16 * resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var baseTranslation = 0f
    private var velocityTracker: VelocityTracker? = null

    private var current: View? = null
    private var previous: View? = null
    private var next: View? = null
    /** 넘김 애니메이션이 끝나면 치울, 반대편 끝으로 밀려 나가는 달 */
    private var discarding: View? = null

    private var heightAnimator: ValueAnimator? = null
    private var animatedHeight = -1

    private val pageDistance: Float get() = width + pageGap

    /** 처음 보여 줄 달력. 옆 달은 그려진 뒤 한가할 때 미리 만든다. */
    fun setPage(page: View) {
        removeAllViews()
        previous = null
        next = null
        discarding = null
        current = page
        addView(page, pageParams())
        // 탭 전환 직후엔 화면 만들기와 하단바 애니메이션이 겹쳐 있으니, 그게 끝난 뒤에 옆 달을 만든다
        schedulePrepare(PREPARE_DELAY_MS)
    }

    /** 버튼으로 넘길 때. 끌어서 넘길 때와 같은 애니메이션과 [onSwipe] 호출을 거친다. */
    fun flip(direction: Int) {
        if (dragging) return
        settleAll()
        commit(direction)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 폭이 바뀌면(회전·창 크기) 옆 달 간격을 다시 맞춘다
        if (w != oldw && !dragging) post { placePages(current?.translationX ?: 0f) }
    }

    /** 높이는 지금 달 기준. 달이 바뀌면 [animateHeightTo]가 그 사이를 부드럽게 잇는다. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val pageHeight = current?.measuredHeight ?: return
        val height = if (animatedHeight >= 0) animatedHeight else pageHeight
        setMeasuredDimension(measuredWidth, height + paddingTop + paddingBottom)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (!dragging && isHorizontalDrag(event)) startDrag(event)
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    if (!isHorizontalDrag(event)) return true
                    startDrag(event)
                }
                velocityTracker?.addMovement(event)
                placePages(baseTranslation + event.x - downX)
            }
            MotionEvent.ACTION_UP -> if (dragging) finishDrag(cancelled = false)
            MotionEvent.ACTION_CANCEL -> if (dragging) finishDrag(cancelled = true)
        }
        return true
    }

    private fun isHorizontalDrag(event: MotionEvent): Boolean {
        val dx = abs(event.x - downX)
        return dx > touchSlop && dx > abs(event.y - downY)
    }

    private fun pageParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    /** 돌던 애니메이션을 멈추고 밀려 나가던 달을 치운다. 나머지는 지금 위치에서 이어 잡는다. */
    private fun settleAll() {
        discarding?.let { it.animate().cancel(); removeView(it) }
        discarding = null
        listOfNotNull(previous, current, next).forEach { it.animate().cancel() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(prepareRunnable)
        super.onDetachedFromWindow()
    }

    private val prepareRunnable = Runnable { prepareNeighbors() }

    private fun schedulePrepare(delayMs: Long) {
        removeCallbacks(prepareRunnable)
        postDelayed(prepareRunnable, delayMs)
    }

    /**
     * 멈춰 있을 때 비어 있는 옆 달을 만들어 숨겨 둔다. 끌기 시작할 때 만들면 첫 움직임이 걸린다.
     * 한 번에 한 장만 만들고 나머지는 다음 차례로 넘겨, 한 프레임에 일이 몰리지 않게 한다.
     */
    private fun prepareNeighbors() {
        if (dragging || current == null) return
        if (width == 0) return schedulePrepare(PREPARE_DELAY_MS)
        when {
            next == null -> next = buildNeighbor(1)
            previous == null -> previous = buildNeighbor(-1)
            else -> return
        }
        placePages(current?.translationX ?: 0f)
        if (next == null || previous == null) schedulePrepare(0)
    }

    private fun buildNeighbor(direction: Int): View? =
        pageProvider?.invoke(direction)?.also {
            it.visibility = View.INVISIBLE // 화면 밖이라도 그리기·접근성 탐색에서 빼 둔다
            addView(it, 0, pageParams())
        }

    private fun startDrag(event: MotionEvent) {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        settleAll()
        // 미리 못 만든 경우(넘김 직후 바로 끌기)에만 여기서 만든다
        if (previous == null) previous = buildNeighbor(-1)
        if (next == null) next = buildNeighbor(1)
        previous?.visibility = View.VISIBLE
        next?.visibility = View.VISIBLE
        baseTranslation = current?.translationX ?: 0f
        placePages(baseTranslation)
        downX = event.x
        velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
    }

    private fun placePages(translation: Float) {
        current?.translationX = translation
        previous?.translationX = translation - pageDistance
        next?.translationX = translation + pageDistance
    }

    private fun finishDrag(cancelled: Boolean) {
        dragging = false
        val tracker = velocityTracker
        velocityTracker = null
        tracker?.computeCurrentVelocity(1000)
        val velocityX = tracker?.xVelocity ?: 0f
        tracker?.recycle()
        val dx = current?.translationX ?: return
        val direction = when {
            cancelled -> 0
            velocityX < -flingVelocity -> 1
            velocityX > flingVelocity -> -1
            dx < -width / 5f -> 1
            dx > width / 5f -> -1
            else -> 0
        }
        if (direction == 0) {
            val shift = -dx
            listOfNotNull(previous, next).forEach { neighbor ->
                slide(neighbor, neighbor.translationX + shift) { neighbor.visibility = View.INVISIBLE }
            }
            current?.let { slide(it, 0f) }
        } else {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            commit(direction)
        }
    }

    /** 옆 달을 지금 달로 밀어 넣는다. 세 장이 같은 거리만큼 함께 움직여 한 줄로 이어진 채 자리 잡는다. */
    private fun commit(direction: Int) {
        val outgoing = current ?: return
        if (direction > 0 && next == null) next = buildNeighbor(1)
        if (direction < 0 && previous == null) previous = buildNeighbor(-1)
        val incoming = (if (direction > 0) next else previous) ?: return
        val far = if (direction > 0) previous else next
        if (incoming.translationX == 0f) incoming.translationX = outgoing.translationX + pageDistance * direction
        incoming.visibility = View.VISIBLE
        val shift = -incoming.translationX

        current = incoming
        if (direction > 0) { previous = outgoing; next = null } else { next = outgoing; previous = null }
        discarding = far
        animateHeightTo(incoming)

        far?.let { view -> slide(view, view.translationX + shift) { removeView(view); if (discarding === view) discarding = null } }
        slide(outgoing, outgoing.translationX + shift) { outgoing.visibility = View.INVISIBLE }
        slide(incoming, 0f) { prepareNeighbors() }
        // 지금 달 정보(제목·요약)를 바꾸는 일은 애니메이션 첫 프레임 뒤로 미뤄 놓는 순간이 걸리지 않게 한다
        post { onSwipe?.invoke(direction) }
    }

    private fun slide(view: View, target: Float, end: (() -> Unit)? = null) {
        view.animate().translationX(target).setDuration(SLIDE_MS).setInterpolator(pageOpenInterpolator())
            .apply { if (end != null) withEndAction(end) }
            .start()
    }

    /** 칸 높이를 [page] 높이로 부드럽게 바꿔, 아래 화면이 한 번에 들썩이지 않게 한다. */
    private fun animateHeightTo(page: View) {
        val from = height - paddingTop - paddingBottom
        page.measure(
            MeasureSpec.makeMeasureSpec(width - paddingLeft - paddingRight, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val to = page.measuredHeight
        heightAnimator?.cancel()
        if (from <= 0 || from == to) {
            animatedHeight = -1
            requestLayout()
            return
        }
        animatedHeight = from
        heightAnimator = ValueAnimator.ofInt(from, to).apply {
            duration = SLIDE_MS
            interpolator = pageOpenInterpolator()
            addUpdateListener {
                animatedHeight = it.animatedValue as Int
                requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (heightAnimator !== animation) return
                    heightAnimator = null
                    animatedHeight = -1
                    requestLayout()
                }
            })
            start()
        }
    }

    private companion object {
        const val SLIDE_MS = 280L
        /** 하단바 선택 표시 애니메이션(260ms)이 끝난 뒤 */
        const val PREPARE_DELAY_MS = 320L
    }
}
