package com.hsm.beardylog.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import com.hsm.beardylog.appColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class WeightChartView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val numberTypeface = resources.getFont(com.hsm.beardylog.R.font.d2)
    private val regularTypeface = resources.getFont(com.hsm.beardylog.R.font.pretendard)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.appColor(com.hsm.beardylog.R.color.forest_light); strokeWidth = density }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.appColor(com.hsm.beardylog.R.color.forest); strokeWidth = 3f * density; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.appColor(com.hsm.beardylog.R.color.forest) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val selectedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.appColor(com.hsm.beardylog.R.color.surface_card) }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.appColor(com.hsm.beardylog.R.color.forest)
        alpha = 90
        strokeWidth = density
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.appColor(com.hsm.beardylog.R.color.text_secondary)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
        typeface = regularTypeface
    }
    private val tooltipBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.appColor(com.hsm.beardylog.R.color.button_primary) }
    private val tooltipWeightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.appColor(com.hsm.beardylog.R.color.button_on_primary)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.LEFT
        typeface = numberTypeface
    }
    private val latestValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.appColor(com.hsm.beardylog.R.color.forest)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
        typeface = numberTypeface
    }
    // 날짜는 살짝 흐리게 해서 무게가 먼저 읽히게 한다.
    private val tooltipDatePaint = Paint(tooltipWeightPaint).apply { alpha = 190 }
    // onDraw는 스크롤/터치마다 매 프레임 호출될 수 있어서, 그때마다 새로 만들지 않고 재사용한다.
    private val linePath = Path()
    private val fillPath = Path()
    private val tooltipBounds = RectF()
    private var values: List<Float> = emptyList()
    private var xLabels: List<String> = emptyList()
    private var epochDays: List<Long> = emptyList()
    private var selectedIndex: Int? = null
    private var pulse = 0f
    private var pulseAnimator: ValueAnimator? = null
    /** 선·점이 그려진 정도(0~1). 1이면 다 그려진 평소 상태 */
    private var reveal = 1f
    private var revealAnimator: ValueAnimator? = null

    /**
     * 선·면·점이 왼쪽에서 오른쪽으로 사르륵 그려진다. 부르는 즉시 숨기고 [startDelay] 뒤에 그리기 시작한다.
     * 가로 스크롤 중 보이는 구간을 기준으로 쓸어서, 기록이 많은 긴 그래프도 같은 시간에 끝난다.
     */
    fun playDrawIn(startDelay: Long) {
        revealAnimator?.cancel()
        reveal = 0f
        invalidate()
        revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.startDelay = startDelay
            duration = DRAW_IN_MS
            interpolator = android.view.animation.DecelerateInterpolator(1.5f)
            addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** [days]는 각 값의 기록일(epochDay). 주면 x 간격이 실제 날짜 간격을 따른다. */
    fun setValues(next: List<Float>, labels: List<String> = emptyList(), days: List<Long> = emptyList()) {
        // 처음 그릴 때나 화면 복귀로 같은 값을 다시 넣을 때는 조용히, 최신 기록이 바뀐 때만 최신 점을 한 번 튀게 한다.
        if (values.isNotEmpty() && next.isNotEmpty() && (next.last() != values.last() || days.lastOrNull() != epochDays.lastOrNull())) {
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 450L
                addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        values = next
        xLabels = labels
        epochDays = days
        selectedIndex = null
        contentDescription = next.lastOrNull()?.let { "최근 무게 ${formatWeight(it)}" } ?: "무게 기록 없음"
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 폭이 GPU 최대 텍스처 크기를 넘으면 하드웨어 가속 캔버스가 렌더링을 통째로 포기해
        // 그래프가 빈 화면이 된다. 기록이 많아지면 포인트 간격을 좁혀서 상한 안에 담는다.
        val slots = values.size.coerceAtLeast(5)
        val available = (MAX_CHART_WIDTH_PX - paddingLeft - paddingRight).toFloat()
        val pointWidth = (56f * density).coerceAtMost(available / slots)
        val desiredWidth = (paddingLeft + paddingRight + pointWidth * slots).roundToInt()
        val measuredWidth = resolveSize(desiredWidth, widthMeasureSpec)
        val measuredHeight = resolveSize((170f * density).roundToInt(), heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val forest = context.appColor(com.hsm.beardylog.R.color.forest)
        val bottom = h - paddingBottom.toFloat() - 20f * density
        fillPaint.shader = LinearGradient(
            0f, paddingTop.toFloat(), 0f, bottom,
            ColorUtils.setAlphaComponent(forest, 56), ColorUtils.setAlphaComponent(forest, 0),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val top = paddingTop.toFloat()
        val right = width - paddingRight.toFloat()
        val bottom = height - paddingBottom.toFloat() - 20f * resources.displayMetrics.density
        val scale = WeightChartScaleCalculator.from(values)
        scale.ticks.forEach { value ->
            val y = scale.yFor(value, top, bottom)
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        if (values.isEmpty()) return
        val drawingIn = reveal < 1f
        if (drawingIn) {
            val scroller = parent as? View
            val visibleLeft = (scroller?.scrollX ?: 0).toFloat()
            val visibleWidth = (scroller?.width ?: width).toFloat()
            canvas.save()
            canvas.clipRect(0f, 0f, visibleLeft + visibleWidth * reveal, height.toFloat())
        }
        linePath.reset()
        values.forEachIndexed { index, value ->
            val x = pointX(index, left, right)
            val y = scale.yFor(value, top, bottom)
            if (index == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
        }
        if (values.size > 1) {
            fillPath.set(linePath)
            fillPath.lineTo(pointX(values.lastIndex, left, right), bottom)
            fillPath.lineTo(pointX(0, left, right), bottom)
            fillPath.close()
            canvas.drawPath(fillPath, fillPaint)
            canvas.drawPath(linePath, linePaint)
        }
        val selected = selectedIndex?.takeIf { it in values.indices }
        selected?.let { canvas.drawLine(pointX(it, left, right), top, pointX(it, left, right), bottom, guidePaint) }
        // 점이 촘촘하면 점끼리 뭉쳐 보여서 선만 남긴다. 선택한 점과 최신 점은 항상 그린다.
        val crowded = (1..values.lastIndex).any { pointX(it, left, right) - pointX(it - 1, left, right) < 12f * density }
        // 선 위에 점을 그려야 점이 선에 묻히지 않는다.
        values.forEachIndexed { index, value ->
            val x = pointX(index, left, right)
            val y = scale.yFor(value, top, bottom)
            when {
                index == selected || index == values.lastIndex -> {
                    val bump = if (index == values.lastIndex) 1f + 0.6f * sin(PI.toFloat() * pulse) else 1f
                    canvas.drawCircle(x, y, 8f * density * bump, selectedRingPaint)
                    canvas.drawCircle(x, y, 6f * density * bump, pointPaint)
                }
                !crowded -> canvas.drawCircle(x, y, 4.5f * density, pointPaint)
            }
        }
        if (selected != values.lastIndex) {
            // 탭하지 않아도 현재 무게가 보이도록 최신 점 위에 값을 띄운다.
            val text = formatWeight(values.last())
            val half = latestValuePaint.measureText(text) / 2f
            val x = pointX(values.lastIndex, left, right).coerceIn(half, width - half)
            val y = scale.yFor(values.last(), top, bottom)
            val above = y - 12f * density
            val baseline = if (above + latestValuePaint.ascent() >= 0f) above else y + 12f * density - latestValuePaint.ascent()
            canvas.drawText(text, x, baseline, latestValuePaint)
        }
        if (drawingIn) canvas.restore() // 날짜 라벨은 처음부터 보인다
        if (xLabels.isNotEmpty()) {
            labelPaint.textAlign = Paint.Align.CENTER
            // 날짜 간격이 고르지 않아 라벨이 몰릴 수 있으니, 최신 라벨부터 그리고 겹치는 라벨은 건너뛴다.
            val gap = 8f * density
            var nextLabelLeft = Float.MAX_VALUE
            for (index in minOf(xLabels.lastIndex, values.lastIndex) downTo 0) {
                val half = labelPaint.measureText(xLabels[index]) / 2f
                // 양 끝 점의 라벨이 뷰 밖으로 반쯤 나가 잘리지 않도록 안쪽으로 당긴다.
                val x = pointX(index, left, right).coerceIn(half, (width - half).coerceAtLeast(half))
                if (x + half + gap > nextLabelLeft) continue
                canvas.drawText(xLabels[index], x, height - paddingBottom.toFloat() - 2f * density, labelPaint)
                nextLabelLeft = x - half
            }
        }
        selectedIndex?.takeIf { it in values.indices }?.let { index ->
            drawTooltip(canvas, index, left, right, scale)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (values.isEmpty()) return false
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> true
            MotionEvent.ACTION_UP -> {
                val left = paddingLeft.toFloat()
                val right = width - paddingRight.toFloat()
                val tappedIndex = values.indices.minBy { abs(pointX(it, left, right) - event.x) }
                selectedIndex = if (selectedIndex == tappedIndex) null else tappedIndex
                invalidate()
                performClick()
                true
            }
            MotionEvent.ACTION_CANCEL -> false
            else -> true
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun drawTooltip(canvas: Canvas, index: Int, left: Float, right: Float, scale: WeightChartScale) {
        val x = pointX(index, left, right)
        val chartTop = paddingTop.toFloat()
        val chartBottom = height - paddingBottom.toFloat() - 20f * resources.displayMetrics.density
        val y = scale.yFor(values[index], chartTop, chartBottom)
        val dateLabel = xLabels.getOrNull(index).orEmpty()
        val separator = if (dateLabel.isEmpty()) "" else " · "
        val delta = values.getOrNull(index - 1)?.let { values[index] - it }
        val deltaLabel = when {
            delta == null -> ""
            delta > 0f -> " (+${formatWeight(delta)})"
            delta < 0f -> " (-${formatWeight(-delta)})"
            else -> " (±0g)"
        }
        val weightLabel = formatWeight(values[index]) + deltaLabel
        val horizontalPadding = 10f * density
        val tooltipWidth = tooltipDatePaint.measureText(dateLabel + separator) + tooltipWeightPaint.measureText(weightLabel) + horizontalPadding * 2
        val tooltipHeight = 30f * density
        val centerX = x.coerceIn(tooltipWidth / 2f, width - tooltipWidth / 2f)
        val tooltipTop = if (y - tooltipHeight - 8f * density >= 0f) y - tooltipHeight - 8f * density else y + 8f * density
        tooltipBounds.set(centerX - tooltipWidth / 2f, tooltipTop, centerX + tooltipWidth / 2f, tooltipTop + tooltipHeight)
        canvas.drawRoundRect(tooltipBounds, 8f * density, 8f * density, tooltipBackgroundPaint)
        val baseline = tooltipBounds.centerY() - (tooltipWeightPaint.descent() + tooltipWeightPaint.ascent()) / 2f
        var textX = tooltipBounds.left + horizontalPadding
        if (dateLabel.isNotEmpty()) {
            canvas.drawText(dateLabel + separator, textX, baseline, tooltipDatePaint)
            textX += tooltipDatePaint.measureText(dateLabel + separator)
        }
        canvas.drawText(weightLabel, textX, baseline, tooltipWeightPaint)
    }

    private fun pointX(index: Int, left: Float, right: Float): Float {
        if (values.size <= 1) return (left + right) / 2f
        val firstDay = epochDays.firstOrNull()
        val lastDay = epochDays.lastOrNull()
        // 날짜가 없거나 모두 같은 날이면 기록 순서대로 고르게 놓는다.
        if (epochDays.size != values.size || firstDay == null || lastDay == null || lastDay <= firstDay) {
            return left + (right - left) * index / values.lastIndex.toFloat()
        }
        return left + (right - left) * (epochDays[index] - firstDay) / (lastDay - firstDay).toFloat()
    }

    private fun formatWeight(value: Float): String = "${formatGrams(value)}g"

    private companion object {
        // 실기기 GL_MAX_TEXTURE_SIZE는 보통 8192 이상이지만, 넉넉히 아래로 잡아둔다.
        const val MAX_CHART_WIDTH_PX = 6000
        const val DRAW_IN_MS = 520L
    }
}

/** 기간이 여러 해에 걸치면 첫 기록과 해가 바뀌는 기록에만 연도를 붙인다 (예: 26/1/3). */
fun weightChartLabels(epochDays: List<Long>): List<String> {
    val dates = epochDays.map { java.time.LocalDate.ofEpochDay(it) }
    val multiYear = dates.map { it.year }.distinct().size > 1
    return dates.mapIndexed { index, date ->
        val showYear = multiYear && (index == 0 || dates[index - 1].year != date.year)
        if (showYear) "${date.year % 100}/${date.monthValue}/${date.dayOfMonth}" else "${date.monthValue}/${date.dayOfMonth}"
    }
}
