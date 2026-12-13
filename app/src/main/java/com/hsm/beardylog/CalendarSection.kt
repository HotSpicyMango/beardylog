package com.hsm.beardylog

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hsm.beardylog.data.CalendarEntryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/**
 * MainActivity의 "달력" 섹션(월 달력 + 날짜 상세 편집) 전용 뷰 빌드와 상태를 담당한다.
 * MainActivity가 소유하며, 화면 전환/뒤로가기 같은 액티비티 공통 동작은 [activity]에 위임한다.
 */
internal class CalendarSection(private val activity: MainActivity) {

    private lateinit var calendarEntryStore: CalendarEntryStore
    private lateinit var holidayRepository: KoreanHolidayRepository

    private val calendarState = CalendarSectionState()
    private var currentCalendarMonth by calendarState::currentMonth
    private var calendarSelectedDate by calendarState::selectedDate
    private var calendarDetailDate by calendarState::detailDate
    private var calendarScrollY by calendarState::scrollY

    private var koreanHolidays: Map<LocalDate, String> = emptyMap()
    private val holidayFetchMonths = mutableSetOf<YearMonth>()
    private val calendarDateCells = mutableMapOf<LocalDate, LinearLayout>()
    private var calendarMonthEntries: Map<LocalDate, CalendarEntryStore.MonthEntry> = emptyMap()
    private var calendarSummaryDateText: TextView? = null
    private var calendarSummaryBodyContainer: LinearLayout? = null
    private var calendarMemoDateText: TextView? = null
    private var calendarMemoHolidayText: TextView? = null
    private var calendarMemoBodyText: TextView? = null
    private var calendarTodayButton: TextView? = null
    private var calendarSavedFeedbackView: TextView? = null
    private var calendarMonthGridHost: FrameLayout? = null
    private var calendarMonthTitleText: TextView? = null
    private var calendarDetailDateTitleText: TextView? = null
    private var calendarDetailEditor: CalendarDetailEditor? = null
    private var calendarMonthRenderGeneration = 0
    private val calendarDayLabels = listOf("일", "월", "화", "수", "목", "금", "토")

    private data class CalendarSummaryItem(val icon: Int?, val text: String)
    private data class CalendarDetailEditor(
        val date: LocalDate,
        val taskChecks: Map<String, CheckBox>,
        val hospitalInput: EditText,
        val medicineInput: EditText,
        val memoInput: EditText
    )

    // ---- MainActivity가 호출하는 진입점 ----

    fun setup() {
        calendarEntryStore = CalendarEntryStore(activity)
        holidayRepository = KoreanHolidayRepository(activity)
    }

    fun restore(savedInstanceState: Bundle?) {
        calendarState.restore(savedInstanceState)
    }

    fun save(outState: Bundle) {
        // 입력 칸은 코드로 만들어 뷰 상태 복원이 안 된다. 재생성(회전·테마 변경) 전에 저장해 둔다.
        saveOpenDetailChanges()
        calendarState.save(outState)
    }

    fun leave() {
        saveOpenDetailChanges()
        calendarState.leave()
        calendarDetailEditor = null
    }

    /** 탭 전환·화면 재생성처럼 저장 여부를 물을 수 없는 경로에서 입력 중인 내용을 잃지 않게 한다. */
    private fun saveOpenDetailChanges() {
        val e = calendarDetailEditor ?: return
        if (hasUnsavedCalendarDetailChanges(e.date, e.taskChecks, e.hospitalInput, e.medicineInput, e.memoInput)) {
            saveCalendarDetail(e.date, e.taskChecks, e.hospitalInput, e.medicineInput, e.memoInput)
        }
    }

    /** 앱을 켜 둔 채 자정을 넘기면 '오늘' 강조와 오늘 버튼이 어제에 머문다. 날짜가 바뀐 뒤 돌아왔을 때만 다시 그린다.
     *  상세 화면이 열려 있으면 입력 중인 내용이 날아가므로 건드리지 않는다 — 목록으로 돌아갈 때 어차피 새로 그려진다. */
    fun refreshForNewDay() {
        if (calendarDetailDate != null) return
        activity.replaceTopContent(createCalendarContentView())
    }

    /** true를 반환하면 뒤로가기를 이 섹션이 처리했다는 뜻이다. */
    fun handleBackPressed(): Boolean {
        calendarDetailEditor?.let { editor ->
            handleCalendarDetailBack(editor.date, editor.taskChecks, editor.hospitalInput, editor.medicineInput, editor.memoInput)
            return true
        }
        calendarDetailDate?.let { date ->
            returnToCalendarFromDetail(date, resetScroll = true)
            return true
        }
        return false
    }

    /** 예측 뒤로가기 동안 하루 상세 뒤에 깔 달력 화면. 저장 안 한 변경이 있으면 저장 여부를 물어야 하므로 밀지 않는다. */
    fun createBackPreview(): View? {
        if (activity.isWide) return null // 넓은 화면은 다른 탭 상세처럼 밀지 않고 닫는다
        val date = calendarDetailDate ?: return null
        calendarDetailEditor?.let { e ->
            if (hasUnsavedCalendarDetailChanges(e.date, e.taskChecks, e.hospitalInput, e.medicineInput, e.memoInput)) return null
        }
        val savedScrollY = calendarState.scrollY
        // 실제 닫기(returnToCalendarFromDetail(resetScroll = true))와 같은 모습으로 만든다
        calendarDetailDate = null
        calendarState.scrollY = 0
        return try { createCalendarContentView() } finally {
            calendarDetailDate = date
            calendarState.scrollY = savedScrollY
        }
    }

    fun createCalendarContentView(): View {
        calendarDetailDate?.let { date ->
            val detailMonth = YearMonth.from(date)
            loadKoreanHolidays(detailMonth)
            fetchKoreanHolidaysIfNeeded(detailMonth)
            return createCalendarDayContentView(date)
        }
        val calendarSidePaddingDp = when {
            activity.resources.configuration.screenWidthDp <= 360 -> 8
            activity.resources.configuration.screenWidthDp <= 420 -> 12
            else -> 20
        }
        val alignedContentMargin = dp(20 - calendarSidePaddingDp)
        loadKoreanHolidays(currentCalendarMonth)
        fetchKoreanHolidaysIfNeeded(currentCalendarMonth)
        calendarMonthEntries = calendarEntryStore.monthEntries(currentCalendarMonth, CalendarEntryStore.CHECKLIST_LABELS)
        val wide = activity.isWide
        val side = dp(calendarSidePaddingDp)
        // 달력 칸 스크롤. 좁은 화면에서는 이것 하나가 화면 전체이고, 위치는 calendarScrollY로 기억한다
        val monthScroll = calendarScrollView().apply { restoreScrollY(calendarScrollY) }
        val monthColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, dp(20), if (wide) 0 else side, dp(24))
        }
        monthScroll.addView(monthColumn, ViewGroup.LayoutParams(match, wrap))
        calendarMonthScroll = monthScroll
        val previewColumn: LinearLayout
        val root: View
        if (wide) {
            // 넓은 화면: 왼쪽 달력과 오른쪽 요약·메모가 각자 따로 스크롤된다
            previewColumn = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(20), side, dp(24))
            }
            val previewScroll = calendarScrollView().apply {
                addView(previewColumn, ViewGroup.LayoutParams(match, wrap))
            }
            calendarPreviewScroll = previewScroll
            root = LinearLayout(activity).apply {
                setBackgroundColor(resColor(R.color.surface_alt))
                setTag(R.id.wide_two_pane, true)
                addView(monthScroll, LinearLayout.LayoutParams(0, match, 1.2f))
                addView(previewScroll, LinearLayout.LayoutParams(0, match, 1f).apply { leftMargin = dp(28) })
            }
        } else {
            previewColumn = monthColumn
            calendarPreviewScroll = null
            root = monthScroll
        }
        monthColumn.addView(calendarMonthHeader(), LinearLayout.LayoutParams(match, wrap).apply {
            leftMargin = alignedContentMargin
            rightMargin = alignedContentMargin
        })
        val monthGrid = calendarMonthGrid()
        monthColumn.addView(FrameLayout(activity).apply {
            calendarMonthGridHost = this
            addView(monthGrid, FrameLayout.LayoutParams(match, wrap))
        }, LinearLayout.LayoutParams(match, wrap))
        previewColumn.addView(calendarSummaryPreview(), LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = if (wide) 0 else dp(28)
            leftMargin = alignedContentMargin
            rightMargin = alignedContentMargin
        })
        previewColumn.addView(calendarMemoPreview(), LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(12)
            leftMargin = alignedContentMargin
            rightMargin = alignedContentMargin
        })
        return root
    }

    /** 달력 월 화면의 스크롤 칸. 넓은 화면에서는 왼쪽(달력)과 오른쪽(요약·메모) 두 개가 생긴다. */
    private var calendarMonthScroll: ScrollView? = null
    private var calendarPreviewScroll: ScrollView? = null

    private fun calendarScrollView(): ScrollView = ScrollView(activity).apply {
        isFillViewport = true
        setBackgroundColor(resColor(R.color.surface_alt))
    }

    private fun calendarMonthHeader(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = "달력"
                textSize = 28f
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.text_primary))
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            val showTodayButton = shouldShowTodayButton()
            addView(TextView(context).apply {
                text = LocalDate.now().dayOfMonth.toString()
                textSize = 16f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.button_on_primary))
                setBackgroundResource(R.drawable.bg_today_button)
                // 고정 크기 대신 최소 크기로 두어, 시스템 글꼴을 키워도 숫자가 잘리지 않고 버튼이 커지게 한다
                minWidth = dp(58)
                minHeight = dp(38)
                visibility = if (showTodayButton) View.VISIBLE else View.INVISIBLE
                isClickable = showTodayButton
                isFocusable = showTodayButton
                calendarTodayButton = this
                setOnClickListener { view ->
                    view.selectionHaptic()
                    calendarMonthRenderGeneration += 1
                    calendarState.showToday()
                    activity.replaceTopContent(createCalendarContentView())
                }
            }, LinearLayout.LayoutParams(wrap, wrap))
            post { updateCalendarTodayButton() }
        })
        addView(TextView(context).apply {
            text = "날짜를 선택해 확인하고, 길게 눌러 기록하세요"
            textSize = 14f
            setTextColor(resColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        }, LinearLayout.LayoutParams(match, wrap))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(TextView(context).apply {
                id = R.id.calendar_previous_month_button
                text = "‹"
                contentDescription = "이전 달"
                textSize = 34f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.forest))
                setBackgroundResource(R.drawable.bg_week_day)
                isClickable = true
                isFocusable = true
                setOnClickListener { view ->
                    view.selectionHaptic()
                    changeCalendarMonth(-1)
                }
            }, LinearLayout.LayoutParams(dp(48), dp(44)))
            addView(TextView(context).apply {
                id = R.id.calendar_month_title
                text = currentCalendarMonth.format(DateTimeFormatter.ofPattern("yyyy년 M월"))
                textSize = 22f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.text_primary))
                calendarMonthTitleText = this
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(TextView(context).apply {
                id = R.id.calendar_next_month_button
                text = "›"
                contentDescription = "다음 달"
                textSize = 34f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.forest))
                setBackgroundResource(R.drawable.bg_week_day)
                isClickable = true
                isFocusable = true
                setOnClickListener { view ->
                    view.selectionHaptic()
                    changeCalendarMonth(1)
                }
            }, LinearLayout.LayoutParams(dp(48), dp(44)))
        })
    }

    private fun changeCalendarMonth(offset: Long) {
        calendarState.moveMonth(offset)
        loadKoreanHolidays(currentCalendarMonth)
        fetchKoreanHolidaysIfNeeded(currentCalendarMonth)
        calendarMonthTitleText?.text = currentCalendarMonth.format(DateTimeFormatter.ofPattern("yyyy년 M월"))
        updateCalendarPreviewTexts()
        calendarMonthScroll?.scrollTo(0, 0)
        calendarPreviewScroll?.scrollTo(0, 0)

        val renderGeneration = ++calendarMonthRenderGeneration
        val gridHost = calendarMonthGridHost ?: run {
            activity.replaceTopContent(createCalendarContentView())
            return
        }
        gridHost.postOnAnimation {
            if (renderGeneration != calendarMonthRenderGeneration || activity.currentSection != MainActivity.MainSection.CALENDAR) return@postOnAnimation
            calendarMonthEntries = calendarEntryStore.monthEntries(currentCalendarMonth, CalendarEntryStore.CHECKLIST_LABELS)
            val monthGrid = calendarMonthGrid()
            gridHost.removeAllViews()
            gridHost.addView(monthGrid, FrameLayout.LayoutParams(match, wrap))
        }
    }

    private fun calendarMonthGrid(): View = MaterialCardView(activity).apply {
        calendarDateCells.clear()
        radius = resources.getDimension(R.dimen.card_corner_radius)
        cardElevation = 0f
        setCardBackgroundColor(resColor(R.color.surface_card))
        layoutParams = LinearLayout.LayoutParams(match, wrap)
        addView(android.widget.GridLayout(context).apply {
            columnCount = 7
            setPadding(dp(8), dp(10), dp(8), dp(10))
            calendarDayLabels.forEachIndexed { index, label ->
                addView(TextView(context).apply {
                    text = label
                    gravity = Gravity.CENTER
                    textSize = 13f
                    typeface = resources.pretendardBold()
                    setTextColor(resColor(when (index) { 0 -> R.color.danger; 6 -> R.color.saturday; else -> R.color.text_secondary }))
                }, calendarCell(0, index, dp(34)))
            }
            val firstDay = currentCalendarMonth.atDay(1)
            val startOffset = firstDay.dayOfWeek.value % 7
            val daysInMonth = currentCalendarMonth.lengthOfMonth()
            val visibleWeeks = ((startOffset + daysInMonth + 6) / 7).coerceAtLeast(1)
            rowCount = visibleWeeks + 1
            val dayCellHeight = calendarDayCellHeight(visibleWeeks)
            repeat(visibleWeeks * 7) { index ->
                val dayNumber = index - startOffset + 1
                val row = index / 7 + 1
                val column = index % 7
                if (dayNumber in 1..daysInMonth) {
                    val date = currentCalendarMonth.atDay(dayNumber)
                    addView(calendarDateCell(date), calendarCell(row, column, dayCellHeight))
                } else {
                    addView(View(context).apply {
                        setBackgroundResource(R.drawable.bg_calendar_day_cell)
                        alpha = 0.45f
                    }, calendarCell(row, column, dayCellHeight))
                }
            }
        }, android.widget.FrameLayout.LayoutParams(match, wrap))
    }

    private fun calendarDateCell(date: LocalDate): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isClickable = true
        isFocusable = true
        setPadding(dp(2), dp(5), dp(2), dp(4))
            setOnClickListener { view ->
                view.selectionHaptic()
                val previousDate = calendarSelectedDate
                calendarState.select(date)
            previousDate?.let(::refreshCalendarDateCellStyle)
            refreshCalendarDateCellStyle(date)
            updateCalendarPreviewTexts()
        }
        setOnLongClickListener { view ->
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            openCalendarDetail(date)
            true
        }
        addView(TextView(context).apply {
            text = date.dayOfMonth.toString()
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = resources.pretendardBold()
        })
        val monthEntry = calendarMonthEntries[date]
        val cellIcons = calendarCellIcons(monthEntry)
        if (cellIcons.isNotEmpty()) {
            val iconSize = when {
                cellIcons.size <= 2 -> dp(17)
                cellIcons.size <= 4 -> dp(14)
                else -> dp(12)
            }
            addView(android.widget.GridLayout(context).apply {
                columnCount = cellIcons.size.coerceAtMost(3)
                rowCount = ((cellIcons.size + columnCount - 1) / columnCount).coerceAtLeast(1)
                cellIcons.forEach { iconRes ->
                    addView(ImageView(context).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(if (date == LocalDate.now()) resColor(R.color.button_on_primary) else resColor(R.color.forest))
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        contentDescription = null
                    }, android.widget.GridLayout.LayoutParams().apply {
                        width = iconSize
                        height = iconSize
                        setMargins(dp(1), dp(1), dp(1), dp(1))
                    })
                }
            }, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(4) })
        } else if (calendarHasRecordMarker(date, monthEntry)) {
            addView(View(context).apply {
                tag = CALENDAR_RECORD_DOT_TAG
            }, LinearLayout.LayoutParams(dp(6), dp(6)).apply { topMargin = dp(6) })
        }
        updateCalendarDateCellStyle(this, date)
        calendarDateCells[date] = this
    }

    private fun refreshCalendarDateCellStyle(date: LocalDate) {
        calendarDateCells[date]?.let { updateCalendarDateCellStyle(it, date) }
    }

    private fun updateCalendarDateCellStyle(cell: LinearLayout, date: LocalDate) {
        val isToday = date == LocalDate.now()
        val isSelected = date == calendarSelectedDate
        cell.setBackgroundResource(when {
            isSelected -> R.drawable.bg_week_day_selected
            isToday -> R.drawable.bg_calendar_today_cell
            else -> R.drawable.bg_calendar_day_cell
        })
        (cell.getChildAt(0) as? TextView)?.setTextColor(when {
            isSelected -> resColor(R.color.button_on_primary)
            else -> calendarDateTextColor(date)
        })
        updateCalendarCellIndicators(cell, if (isSelected) resColor(R.color.button_on_primary) else resColor(R.color.forest))
    }

    private fun calendarDateTextColor(date: LocalDate): Int = when {
        isHolidayDate(date) || date.dayOfWeek == DayOfWeek.SUNDAY -> resColor(R.color.danger)
        date.dayOfWeek == DayOfWeek.SATURDAY -> resColor(R.color.saturday)
        date == LocalDate.now() -> resColor(R.color.forest)
        else -> resColor(R.color.text_primary)
    }

    private fun updateCalendarCellIndicators(view: View, color: Int) {
        when (view) {
            is ImageView -> view.imageTintList = ColorStateList.valueOf(color)
            is ViewGroup -> {
                repeat(view.childCount) { index ->
                    updateCalendarCellIndicators(view.getChildAt(index), color)
                }
            }
            else -> if (view.tag == CALENDAR_RECORD_DOT_TAG) {
                view.setBackgroundResource(R.drawable.bg_record_dot)
                view.backgroundTintList = ColorStateList.valueOf(color)
            }
        }
    }

    /**
     * 날짜 칸 높이. 한 달이 스크롤 없이 한 화면에 들어오도록 창 높이에 맞춘다.
     * 폴드 커버·펼친 화면처럼 짧은 창에서는 줄이고, 태블릿처럼 긴 창에서는 늘린다.
     * 아래로는 아이콘 두 줄이 들어갈 높이, 위로는 칸이 길쭉해 보이지 않을 높이에서 멈춘다.
     */
    private fun calendarDayCellHeight(weeks: Int): Int {
        val wide = activity.isWide
        // 칸 밖에 고정으로 드는 높이: 위(상태 바·제목·월 이동·요일 줄)와 아래(좁은 화면은 떠 있는 하단바, 넓은 화면은 제스처 바와 여백)
        val chromeDp = if (wide) 280 else 330
        val fitDp = (activity.resources.configuration.screenHeightDp - chromeDp) / weeks
        return dp(fitDp.coerceIn(DAY_CELL_MIN_HEIGHT_DP, if (wide) DAY_CELL_MAX_HEIGHT_WIDE_DP else DAY_CELL_MAX_HEIGHT_DP))
    }

    private fun calendarCell(row: Int, column: Int, height: Int): android.widget.GridLayout.LayoutParams =
        android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(row), android.widget.GridLayout.spec(column, 1f)).apply {
            width = 0
            this.height = height
            setMargins(dp(2), dp(2), dp(2), dp(2))
        }

    private fun calendarSummaryPreview(): View = settingsCard {
        val selectedDate = calendarSelectedDate?.takeIf { YearMonth.from(it) == currentCalendarMonth }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = "일정 요약"
                textSize = 17f
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.text_primary))
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(TextView(context).apply {
                text = selectedDate?.format(DateTimeFormatter.ofPattern("M월 d일")) ?: "날짜 선택"
                textSize = 14f
                gravity = Gravity.END
                setTextColor(selectedDate?.let(::calendarDateTextColor) ?: resColor(R.color.forest))
                calendarSummaryDateText = this
            })
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
            calendarSummaryBodyContainer = this
            updateCalendarSummaryBody(this, selectedDate)
        })
    }

    private fun calendarMemoPreview(): View = settingsCard {
        val selectedDate = calendarSelectedDate?.takeIf { YearMonth.from(it) == currentCalendarMonth }
        addView(LinearLayout(context).apply {
            gravity = Gravity.TOP
            addView(TextView(context).apply {
                text = "메모"
                textSize = 17f
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.text_primary))
            }, LinearLayout.LayoutParams(wrap, wrap))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                addView(TextView(context).apply {
                    text = selectedDate?.format(DateTimeFormatter.ofPattern("M월 d일")) ?: "날짜 선택"
                    textSize = 14f
                    gravity = Gravity.END
                    isSingleLine = true
                    setTextColor(selectedDate?.let(::calendarDateTextColor) ?: resColor(R.color.forest))
                    calendarMemoDateText = this
                }, LinearLayout.LayoutParams(match, wrap))
                addView(TextView(context).apply {
                    textSize = 12f
                    gravity = Gravity.END
                    maxLines = 2
                    setTextColor(resColor(R.color.danger))
                    calendarMemoHolidayText = this
                    updateCalendarMemoHolidayText(selectedDate)
                }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(2) })
            }, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = dp(12) })
        })
        addView(TextView(context).apply {
            text = selectedDate
                ?.let { calendarTextValue(it, "memo").trim().takeIf(String::isNotBlank) }
                ?: "메모가 없어요"
            textSize = 14f
            setTextColor(resColor(R.color.text_secondary))
            setPadding(0, dp(10), 0, 0)
            calendarMemoBodyText = this
        })
    }

    private fun updateCalendarPreviewTexts() {
        val selectedDate = calendarSelectedDate?.takeIf { YearMonth.from(it) == currentCalendarMonth }
        val dateText = selectedDate?.format(DateTimeFormatter.ofPattern("M월 d일")) ?: "날짜 선택"
        calendarSummaryDateText?.text = dateText
        calendarSummaryDateText?.setTextColor(selectedDate?.let(::calendarDateTextColor) ?: resColor(R.color.forest))
        calendarSummaryBodyContainer?.let { updateCalendarSummaryBody(it, selectedDate) }
        calendarMemoDateText?.text = dateText
        calendarMemoDateText?.setTextColor(selectedDate?.let(::calendarDateTextColor) ?: resColor(R.color.forest))
        updateCalendarMemoHolidayText(selectedDate)
        calendarMemoBodyText?.text = selectedDate
            ?.let { calendarTextValue(it, "memo").trim().takeIf(String::isNotBlank) }
            ?: "메모가 없어요"
        updateCalendarTodayButton()
    }

    private fun updateCalendarSummaryBody(container: LinearLayout, selectedDate: LocalDate?) {
        container.removeAllViews()
        if (selectedDate == null) {
            container.addView(calendarSummaryMessage("날짜를 누르면 이곳에 일정 요약이 표시됩니다"))
            return
        }
        val items = calendarSummaryItems(selectedDate)
        if (items.isEmpty()) {
            container.addView(calendarSummaryMessage("기록이 없어요"))
            return
        }
        items.forEachIndexed { index, item ->
            container.addView(calendarSummaryRow(item), LinearLayout.LayoutParams(match, wrap).apply {
                if (index > 0) topMargin = dp(8)
            })
        }
    }

    private fun calendarSummaryMessage(message: String): TextView = TextView(activity).apply {
        text = message
        textSize = 14f
        setTextColor(resColor(R.color.text_secondary))
    }

    private fun calendarSummaryRow(item: CalendarSummaryItem): View = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        item.icon?.let { icon ->
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(resColor(R.color.forest))
            }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
        } ?: addView(TextView(context).apply {
            text = "•"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(resColor(R.color.forest))
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
        addView(TextView(context).apply {
            text = item.text
            textSize = 14f
            setTextColor(resColor(R.color.text_primary))
        }, LinearLayout.LayoutParams(0, wrap, 1f))
    }

    private fun updateCalendarTodayButton() {
        val showTodayButton = shouldShowTodayButton()
        calendarTodayButton?.apply {
            text = LocalDate.now().dayOfMonth.toString()
            visibility = if (showTodayButton) View.VISIBLE else View.INVISIBLE
            isClickable = showTodayButton
            isFocusable = showTodayButton
        }
    }

    private fun shouldShowTodayButton(): Boolean =
        currentCalendarMonth != YearMonth.now() || calendarSelectedDate != LocalDate.now()

    private fun createCalendarDayContentView(date: LocalDate): View {
        val scrollView = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(resColor(R.color.surface_alt))
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        scrollView.addView(content, ViewGroup.LayoutParams(match, wrap))
        val taskChecks = mutableMapOf<String, CheckBox>()
        val hospitalInput = calendarEditText(calendarTextValue(date, "hospital"), "병원 기록")
        val medicineInput = calendarEditText(calendarTextValue(date, "medicine"), "약 기록")
        val memoInput = calendarEditText(calendarTextValue(date, "memo"), "메모").apply {
            minLines = 4
            gravity = Gravity.TOP
        }
        calendarDetailEditor = CalendarDetailEditor(date, taskChecks, hospitalInput, medicineInput, memoInput)
        content.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_back)
                imageTintList = ColorStateList.valueOf(resColor(R.color.text_primary))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = "뒤로가기"
                isClickable = true
                isFocusable = true
                setOnClickListener { view ->
                    view.clickHaptic()
                    handleCalendarDetailBack(date, taskChecks, hospitalInput, medicineInput, memoInput)
                }
            }, LinearLayout.LayoutParams(dp(48), dp(44)))
            addView(TextView(context).apply {
                text = "달력"
                textSize = 24f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.text_primary))
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(View(context), LinearLayout.LayoutParams(dp(48), dp(44)))
        })
        content.addView(TextView(activity).apply {
            text = calendarDetailTitle(date)
            textSize = 26f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(18))
            calendarDetailDateTitleText = this
        })

        content.addView(settingsCard {
            CalendarEntryStore.CHECKLIST_LABELS.forEach { label ->
                val checkBox = CheckBox(context).apply {
                    text = label
                    textSize = 16f
                    isChecked = calendarCheckedValue(date, label)
                    setTextColor(resColor(R.color.text_primary))
                    // 누르기는 감싼 행이 받아 눌림 배경이 카드 끝까지 차게 한다
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                taskChecks[label] = checkBox
                addView(FrameLayout(context).apply {
                    isClickable = true
                    isFocusable = true
                    contentDescription = label
                    accessibilityDelegate = checkableAccessibility(checkBox)
                    setOnClickListener { checkBox.toggle() }
                    addView(checkBox, FrameLayout.LayoutParams(match, dp(44)))
                })
            }
            addSettingsDivider()
            addView(calendarInputRow("병원", hospitalInput, "병원 기록 지우기"))
            addView(calendarInputRow("약", medicineInput, "약 기록 지우기"))
            bleedPressableRows(dp(16), dp(16))
        })
        content.addView(settingsCard {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = "메모"
                    textSize = 17f
                    typeface = resources.pretendardBold()
                    setTextColor(resColor(R.color.text_primary))
                }, LinearLayout.LayoutParams(0, wrap, 1f))
                addView(
                    calendarClearButton(memoInput, "메모 지우기"),
                    LinearLayout.LayoutParams(dp(40), dp(40))
                )
            })
            addView(memoInput, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(10) })
        }.apply {
            layoutParams = LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(14) }
        })
        content.addView(MaterialButton(activity).apply {
            text = "저장"
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            setTextColor(resColor(R.color.button_on_primary))
            backgroundTintList = ColorStateList.valueOf(resColor(R.color.button_primary))
            setOnClickListener { view ->
                view.confirmHaptic()
                saveCalendarDetail(date, taskChecks, hospitalInput, medicineInput, memoInput)
                returnToCalendarFromDetail(date, resetScroll = false)
                showCalendarSavedSnackbar()
            }
            layoutParams = LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(18) }
        })
        val deleteButton = MaterialButton(activity).apply {
            text = "이 날짜 기록 전체 삭제"
            setTextColor(resColor(R.color.danger))
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            strokeColor = ColorStateList.valueOf(resColor(R.color.danger))
            strokeWidth = dp(1)
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            setIconResource(R.drawable.ic_delete)
            iconTint = ColorStateList.valueOf(resColor(R.color.danger))
            setOnClickListener { view ->
                view.clickHaptic()
                showDeleteCalendarDateDialog(date)
            }
        }
        content.addView(deleteButton, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(10) })
        val updateDeleteButtonState = {
            val hasContent = taskChecks.values.any(CheckBox::isChecked) ||
                hospitalInput.text.isNotBlank() ||
                medicineInput.text.isNotBlank() ||
                memoInput.text.isNotBlank()
            deleteButton.isEnabled = hasContent
            deleteButton.alpha = if (hasContent) 1f else 0.45f
        }
        taskChecks.values.forEach { checkBox ->
            checkBox.setOnCheckedChangeListener { button, _ ->
                button.selectionHaptic()
                updateDeleteButtonState()
            }
        }
        hospitalInput.doAfterTextChanged { updateDeleteButtonState() }
        medicineInput.doAfterTextChanged { updateDeleteButtonState() }
        memoInput.doAfterTextChanged { updateDeleteButtonState() }
        updateDeleteButtonState()
        return scrollView
    }

    private fun openCalendarDetail(date: LocalDate) {
        calendarState.openDetail(date, calendarMonthScroll?.scrollY ?: calendarScrollY)
        activity.replaceTopContent(createCalendarDayContentView(date))
    }

    private fun handleCalendarDetailBack(
        date: LocalDate,
        taskChecks: Map<String, CheckBox>,
        hospitalInput: EditText,
        medicineInput: EditText,
        memoInput: EditText
    ) {
        // CareScheduleActivity/ReptileEditActivity와 동일하게, 바꾼 게 없으면 묻지 않고 닫는다.
        if (!hasUnsavedCalendarDetailChanges(date, taskChecks, hospitalInput, medicineInput, memoInput)) {
            returnToCalendarFromDetail(date, resetScroll = true)
            return
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("변경 사항 저장")
            .setMessage("저장하지 않은 변경 사항이 있어요. 저장할까요?")
            .setPositiveButton("저장") { _, _ ->
                saveCalendarDetail(date, taskChecks, hospitalInput, medicineInput, memoInput)
                returnToCalendarFromDetail(date, resetScroll = false)
                showCalendarSavedSnackbar()
            }
            .setNegativeButton("저장 안 함") { _, _ ->
                returnToCalendarFromDetail(date, resetScroll = true)
            }
            .setNeutralButton("취소", null)
            .show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_dialog_rounded)
    }

    private fun hasUnsavedCalendarDetailChanges(
        date: LocalDate,
        taskChecks: Map<String, CheckBox>,
        hospitalInput: EditText,
        medicineInput: EditText,
        memoInput: EditText
    ): Boolean =
        taskChecks.any { (label, checkBox) -> calendarCheckedValue(date, label) != checkBox.isChecked } ||
            calendarTextValue(date, "hospital") != hospitalInput.text.toString().trim() ||
            calendarTextValue(date, "medicine") != medicineInput.text.toString().trim() ||
            calendarTextValue(date, "memo") != memoInput.text.toString().trim()

    private fun saveCalendarDetail(
        date: LocalDate,
        taskChecks: Map<String, CheckBox>,
        hospitalInput: EditText,
        medicineInput: EditText,
        memoInput: EditText
    ) {
        taskChecks.forEach { (label, checkBox) -> saveCalendarCheckedValue(date, label, checkBox.isChecked) }
        saveCalendarTextValue(date, "hospital", hospitalInput.text.toString())
        saveCalendarTextValue(date, "medicine", medicineInput.text.toString())
        saveCalendarTextValue(date, "memo", memoInput.text.toString())
    }

    private fun showDeleteCalendarDateDialog(date: LocalDate) {
        val dateText = date.format(DateTimeFormatter.ofPattern("M월 d일"))
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("이 날짜 기록 전체 삭제")
            .setMessage("${dateText}의 체크 항목과 병원·약·메모 기록을 모두 삭제할까요? 현재 편집 중인 내용도 사라집니다.")
            .setPositiveButton("전체 삭제") { _, _ ->
                calendarEntryStore.deleteDate(date, CalendarEntryStore.CHECKLIST_LABELS)
                returnToCalendarFromDetail(date, resetScroll = false)
                showCalendarFeedback("기록을 삭제했어요")
            }
            .setNegativeButton("취소", null)
            .show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_dialog_rounded)
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            .setTextColor(resColor(R.color.danger))
    }

    private fun returnToCalendarFromDetail(date: LocalDate, resetScroll: Boolean) {
        calendarState.returnFromDetail(date, resetScroll)
        calendarDetailDateTitleText = null
        calendarDetailEditor = null
        activity.replaceTopContent(createCalendarContentView())
    }

    private fun showCalendarSavedSnackbar() = showCalendarFeedback("저장했어요")

    private fun showCalendarFeedback(message: String) {
        activity.binding.root.post {
            calendarSavedFeedbackView?.let(activity.binding.root::removeView)
            val feedback = TextView(activity).apply {
                text = message
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.surface_card))
                setBackgroundResource(R.drawable.bg_calendar_feedback)
                setPadding(dp(24), dp(12), dp(24), dp(12))
                alpha = 0f
            }
            // 넓은 화면은 하단바가 없으니 화면 아래 가장자리 위에 띄운다
            val bottomNavHeight = activity.binding.bottomNavWrapper?.let { it.height.takeIf { h -> h > 0 } ?: dp(86) } ?: 0
            activity.binding.root.addView(
                feedback,
                androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(wrap, wrap).apply {
                    // 하단바와 같은 알약형으로, 바 위 가운데에 띄운다
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = bottomNavHeight + dp(12)
                }
            )
            // 스크롤로 하단바가 내려가 있으면 알림도 그만큼 내려 바 자리 위에 띄운다
            feedback.translationY = activity.binding.bottomNavWrapper?.translationY ?: 0f
            calendarSavedFeedbackView = feedback
            feedback.bringToFront()
            feedback.animate().alpha(1f).setDuration(120L).start()
            feedback.postDelayed({
                if (calendarSavedFeedbackView === feedback) {
                    feedback.animate().alpha(0f).setDuration(160L).withEndAction {
                        if (calendarSavedFeedbackView === feedback) {
                            activity.binding.root.removeView(feedback)
                            calendarSavedFeedbackView = null
                        }
                    }.start()
                }
            }, 1700L)
        }
    }

    private fun calendarInputRow(label: String, input: EditText, clearDescription: String): View = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(6), 0, dp(6))
        addView(TextView(context).apply {
            text = label
            textSize = 15f
            setTextColor(resColor(R.color.text_secondary))
        }, LinearLayout.LayoutParams(dp(58), wrap))
        addView(input, LinearLayout.LayoutParams(0, wrap, 1f))
        addView(calendarClearButton(input, clearDescription), LinearLayout.LayoutParams(dp(40), dp(40)))
    }

    private fun calendarClearButton(input: EditText, description: String): ImageView = ImageView(activity).apply {
        setImageResource(R.drawable.ic_clear)
        imageTintList = ColorStateList.valueOf(resColor(R.color.text_secondary))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = description
        setPadding(dp(10), dp(10), dp(10), dp(10))
        isClickable = true
        isFocusable = true
        visibility = if (input.text.isNullOrBlank()) View.GONE else View.VISIBLE
        input.doAfterTextChanged { text ->
            visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        setOnClickListener { view ->
            view.clickHaptic()
            input.text?.clear()
        }
    }

    private fun calendarEditText(value: String, hint: String): EditText = EditText(activity).apply {
        setText(value)
        this.hint = hint
        textSize = 14f
        setSingleLine(false)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setTextColor(resColor(R.color.text_primary))
        setHintTextColor(resColor(R.color.text_secondary))
        backgroundTintList = ColorStateList.valueOf(resColor(R.color.forest_light))
    }

    private fun calendarTaskIcon(label: String): Int? = when (label) {
        "수분 급여" -> R.drawable.ic_calendar_water
        "배변" -> R.drawable.ic_calendar_poop
        "온욕" -> R.drawable.ic_calendar_bath
        "구충제" -> R.drawable.ic_calendar_deworm
        "사육장 청소" -> R.drawable.ic_calendar_clean
        "UVB 교체" -> R.drawable.ic_calendar_lamp
        else -> null
    }

    private fun calendarCellIcons(entry: CalendarEntryStore.MonthEntry?): List<Int> = buildList {
        addAll(entry?.checkedTasks.orEmpty().mapNotNull(::calendarTaskIcon))
        if (!entry?.hospital.isNullOrBlank()) add(R.drawable.ic_calendar_hospital)
        if (!entry?.medicine.isNullOrBlank()) add(R.drawable.ic_calendar_medicine_bottle)
    }

    private fun calendarHasRecordMarker(date: LocalDate, entry: CalendarEntryStore.MonthEntry?): Boolean {
        return !entry?.memo.isNullOrBlank()
    }

    private fun calendarDetailTitle(date: LocalDate): SpannableString {
        val dayOfWeek = when (date.dayOfWeek) {
            DayOfWeek.MONDAY -> "월"
            DayOfWeek.TUESDAY -> "화"
            DayOfWeek.WEDNESDAY -> "수"
            DayOfWeek.THURSDAY -> "목"
            DayOfWeek.FRIDAY -> "금"
            DayOfWeek.SATURDAY -> "토"
            DayOfWeek.SUNDAY -> "일"
        }
        val weekdayText = "${dayOfWeek}요일"
        val title = "${date.format(DateTimeFormatter.ofPattern("M월 d일"))} $weekdayText"
        return SpannableString(title).apply {
            val start = title.lastIndexOf(weekdayText)
            val color = when {
                isHolidayDate(date) || date.dayOfWeek == DayOfWeek.SUNDAY -> resColor(R.color.danger)
                date.dayOfWeek == DayOfWeek.SATURDAY -> resColor(R.color.saturday)
                else -> resColor(R.color.text_primary)
            }
            setSpan(ForegroundColorSpan(color), start, start + weekdayText.length, 0)
        }
    }

    private fun isHolidayDate(date: LocalDate): Boolean = koreanHolidays.containsKey(date)

    private fun calendarSummaryItems(date: LocalDate): List<CalendarSummaryItem> {
        val checked = CalendarEntryStore.CHECKLIST_LABELS.filter { calendarCheckedValue(date, it) }
        val hospital = calendarTextValue(date, "hospital").trim()
        val medicine = calendarTextValue(date, "medicine").trim()
        return buildList {
            checked.forEach { label ->
                add(CalendarSummaryItem(calendarTaskIcon(label), label))
            }
            if (hospital.isNotBlank()) add(CalendarSummaryItem(R.drawable.ic_calendar_hospital, "병원: $hospital"))
            if (medicine.isNotBlank()) add(CalendarSummaryItem(R.drawable.ic_calendar_medicine_bottle, "약: $medicine"))
        }
    }

    private fun loadKoreanHolidays(month: YearMonth) {
        koreanHolidays = holidayRepository.cached(month)
    }

    private fun updateCalendarMemoHolidayText(date: LocalDate?) {
        calendarMemoHolidayText?.apply {
            val holidayName = date?.let(koreanHolidays::get)
            text = holidayName.orEmpty()
            visibility = if (holidayName == null) View.GONE else View.VISIBLE
        }
    }

    private fun fetchKoreanHolidaysIfNeeded(month: YearMonth) {
        if (!holidayRepository.isConfigured || !holidayFetchMonths.add(month)) return
        activity.lifecycleScope.launch {
            val fetched = withContext(Dispatchers.IO) { holidayRepository.fetch(month) }
            if (fetched.isEmpty()) {
                // fetch는 실패를 빈 결과로 삼킨다. 표시를 지워두지 않으면 지하철에서 한 번 실패한 달은
                // 앱을 껐다 켤 때까지 공휴일이 영영 안 나온다.
                holidayFetchMonths.remove(month)
            } else {
                if (activity.currentSection == MainActivity.MainSection.CALENDAR && calendarDetailDate == null && currentCalendarMonth == month) {
                    koreanHolidays = fetched
                    calendarDateCells.forEach { (date, cell) -> updateCalendarDateCellStyle(cell, date) }
                    updateCalendarPreviewTexts()
                }
                calendarDetailDate?.takeIf {
                    activity.currentSection == MainActivity.MainSection.CALENDAR && YearMonth.from(it) == month
                }?.let { detailDate ->
                    koreanHolidays = fetched
                    calendarDetailDateTitleText?.text = calendarDetailTitle(detailDate)
                }
            }
        }
    }

    private fun calendarCheckedValue(date: LocalDate, label: String): Boolean =
        calendarEntryStore.checkedValue(date, label)
    private fun saveCalendarCheckedValue(date: LocalDate, label: String, checked: Boolean) {
        calendarEntryStore.saveCheckedValue(date, label, checked)
    }
    private fun calendarTextValue(date: LocalDate, field: String): String =
        calendarEntryStore.textValue(date, field)
    private fun saveCalendarTextValue(date: LocalDate, field: String, value: String) {
        calendarEntryStore.saveTextValue(date, field, value)
    }

    // ---- 이 섹션 전용 소품 헬퍼 (MainActivity의 것과 동일한 구현을 그대로 둔다) ----

    private fun dp(value: Int): Int = activity.dp(value)
    private fun resColor(resId: Int): Int = activity.appColor(resId)
    private val match: Int get() = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap: Int get() = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun settingsCard(verticalPaddingDp: Int = 16, content: LinearLayout.() -> Unit): View =
        activity.settingsCard(verticalPaddingDp, content)

    private fun LinearLayout.addSettingsDivider() {
        addView(View(context).apply {
            setBackgroundColor(resColor(R.color.forest_light))
            layoutParams = LinearLayout.LayoutParams(match, dp(1)).apply {
                topMargin = dp(14)
                bottomMargin = dp(14)
            }
        })
    }

    private companion object {
        const val CALENDAR_RECORD_DOT_TAG = "calendar_record_dot"
        /** 날짜 숫자 + 아이콘 두 줄(최대 6개)이 잘리지 않는 높이 */
        const val DAY_CELL_MIN_HEIGHT_DP = 64
        /** 일반 폰에서 쓰던 높이. 좁은 화면은 아래 요약 카드가 보이도록 이보다 키우지 않는다 */
        const val DAY_CELL_MAX_HEIGHT_DP = 92
        const val DAY_CELL_MAX_HEIGHT_WIDE_DP = 112
    }
}
