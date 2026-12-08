package com.hsm.beardylog

import com.hsm.beardylog.ui.formatGrams
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.hsm.beardylog.data.CareSchedule
import com.hsm.beardylog.data.Reptile
import com.hsm.beardylog.data.WeightChartPreferences
import com.hsm.beardylog.ui.setWeightNumberText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * MainActivity의 "홈" 대시보드(프로필 그리드, 이번 주 식단, 무게 추이) 전용 뷰 빌드와 상태를 담당한다.
 * 다른 Section과 동일한 패턴: MainActivity가 소유하며, SettingsSection 등 다른 곳에서 필요한 진입점은
 * MainActivity의 얇은 위임 함수(renderDashboard/renderProfiles/restoreLastSelectedProfile/loadWeightHistory)를 통해 호출된다.
 */
internal class HomeSection(private val activity: MainActivity) {

    private var schedules: List<CareSchedule> = emptyList()
    /** (scheduleId, epochDay) → 상태. 한 날짜에 기록은 하나뿐이다(CareLogDao.setStatus). */
    private var careLogStatus: Map<Pair<Long, Long>, String> = emptyMap()
    private var profileSortMode = 0
    private var initialProfileSelectionResolved = false
    /** 체중 그래프를 마지막으로 불러온 개체. 식단 체크처럼 체중과 무관한 갱신마다 DB를 다시 읽지 않게 한다. */
    private var weightLoadedReptileId: Long? = null
    private val dayLabels = listOf("월", "화", "수", "목", "금", "토", "일")

    // ---- MainActivity가 호출하는 진입점 ----

    internal fun setup() {
        profileSortMode = activity.appSettings.profileSortMode.coerceIn(profileSortLabels().indices)
        observeCareData()
        setupActions()
        loadNotice()
    }

    /** 저장소 master의 notice.txt 첫 줄을 홈 하단에 띄운다. 파일만 고쳐 푸시하면 앱 업데이트 없이 문구가 바뀐다.
     *  비어 있거나 실패(오프라인 등)하면 숨긴다. raw.githubusercontent.com은 약 5분 캐시된다. */
    private fun loadNotice() {
        activity.lifecycleScope.launch {
            val text = runCatching {
                withContext(Dispatchers.IO) {
                    java.net.URL(NOTICE_URL).openConnection().run {
                        connectTimeout = 10_000
                        readTimeout = 10_000
                        getInputStream().bufferedReader().use { it.readLine() }
                    }
                }
            }.getOrNull()?.trim().orEmpty()
            activity.binding.noticeBanner.apply {
                this.text = text
                visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                isSelected = true // 긴 문구는 marquee로 3회 흐른 뒤 멈춘다
            }
        }
    }

    internal fun resolveInitialProfileSelection() {
        if (initialProfileSelectionResolved) return
        initialProfileSelectionResolved = true
        if (!activity.isAutoSelectLastProfileEnabled()) {
            activity.selectedReptileId = null
            return
        }
        activity.selectedReptileId = activity.appSettings.lastSelectedProfileId?.takeIf { id -> activity.reptiles.any { it.id == id } }
    }

    /** 화면이 다시 만들어질 때(분할 화면 열고 닫기, 회전) 보던 프로필을 유지한다. */
    internal fun restoreSelection(reptileId: Long?) {
        activity.selectedReptileId = reptileId
        initialProfileSelectionResolved = true
    }

    internal fun restoreLastSelectedProfile() {
        activity.selectedReptileId = activity.appSettings.lastSelectedProfileId?.takeIf { id -> activity.reptiles.any { it.id == id } }
        renderProfiles()
        renderDashboard()
    }

    internal fun renderDashboard() {
        val selected = activity.reptiles.firstOrNull { it.id == activity.selectedReptileId }
        renderCurrentProfile(selected)
        refreshProfileSheet?.invoke()
        renderInlinePicker()
        if (selected == null) {
            weightLoadedReptileId = null
            activity.binding.plannedCareList.removeAllViews()
            activity.binding.plannedCareList.addView(TextView(activity).apply {
                text = "선택된 개체가 없어요"
                setTextColor(activity.appColor(R.color.text_secondary))
                setPadding(0, dp(8), 0, dp(8))
            })
            val today = LocalDate.now()
            val weekStart = today.with(DayOfWeek.MONDAY)
            activity.binding.weekRange.text = "${weekStart.format(DateTimeFormatter.ofPattern("M월 d일"))} - ${weekStart.plusDays(6).format(DateTimeFormatter.ofPattern("M월 d일"))}"
            activity.binding.weekDays.removeAllViews()
            val weekCellBottomSpace = dp(4)
            activity.binding.weekDays.layoutParams = activity.binding.weekDays.layoutParams.apply { height = dp(64) + weekCellBottomSpace }
            repeat(7) { index ->
                val date = weekStart.plusDays(index.toLong())
                activity.binding.weekDays.addView(TextView(activity).apply {
                    gravity = Gravity.CENTER
                    text = "${dayLabels[index]}\n-"
                    textSize = 11f
                    setPadding(0, 0, 0, dp(6))
                    setTextColor(if (date == today) activity.appColor(R.color.button_on_primary) else activity.appColor(R.color.text_secondary))
                    setBackgroundResource(if (date == today) R.drawable.bg_home_week_day_selected else R.drawable.bg_week_day)
                }, android.widget.LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                    setMargins(dp(2), 0, dp(2), weekCellBottomSpace)
                })
            }
            activity.binding.weightChart.setValues(emptyList())
            activity.binding.weightAxisLabels.setValues(emptyList())
            activity.binding.currentWeight.text = "기록 없음"
            activity.binding.weightPeriodLabel.text = WeightChartPreferences.homePeriod(activity).displayName
            activity.binding.homeWeightChartContent.visibility = View.INVISIBLE
            activity.binding.homeWeightChartEmpty.visibility = View.VISIBLE
            activity.binding.homeWeightChartEmpty.text = if (activity.reptiles.isEmpty()) "프로필을 추가해 주세요" else "프로필을 선택해 주세요"
            return
        }
        val weekStart = LocalDate.now().with(DayOfWeek.MONDAY)
        activity.binding.weekRange.text = "${weekStart.format(DateTimeFormatter.ofPattern("M월 d일"))} - ${weekStart.plusDays(6).format(DateTimeFormatter.ofPattern("M월 d일"))}"
        activity.binding.weekDays.removeAllViews()
        val weekScheduleEntries = (0..6).map { index ->
            val date = weekStart.plusDays(index.toLong())
            date to schedules.filter { schedule ->
                schedule.reptileId == selected.id && schedule.isDiet() && schedule.isScheduledOn(date)
            }
        }
        val maxDietCount = weekScheduleEntries.maxOfOrNull { it.second.size }?.coerceAtLeast(1) ?: 1
        val weekCellHeight = dp(64 + (maxDietCount - 1) * 16)
        val weekCellBottomSpace = dp(4)
        activity.binding.weekDays.layoutParams = activity.binding.weekDays.layoutParams.apply { height = weekCellHeight + weekCellBottomSpace }
        weekScheduleEntries.forEachIndexed { index, (date, daySchedules) ->
            activity.binding.weekDays.addView(TextView(activity).apply {
                gravity = Gravity.CENTER
                text = "${dayLabels[index]}\n${if (daySchedules.isEmpty()) "-" else daySchedules.joinToString("\n") { it.careType }}"
                textSize = 11f
                setPadding(0, 0, 0, dp(6))
                setTextColor(if (date == LocalDate.now()) activity.appColor(R.color.button_on_primary) else activity.appColor(R.color.text_secondary))
                setBackgroundResource(if (date == LocalDate.now()) R.drawable.bg_home_week_day_selected else R.drawable.bg_week_day)
            }, android.widget.LinearLayout.LayoutParams(0, weekCellHeight, 1f).apply {
                setMargins(dp(2), 0, dp(2), weekCellBottomSpace)
            })
        }
        renderPlannedCare(selected.id)
        activity.binding.weightPeriodLabel.text = WeightChartPreferences.homePeriod(activity).displayName
        if (weightLoadedReptileId != selected.id) loadWeightHistory(selected.id)
    }

    /** 개체 목록이나 정렬이 바뀌었을 때. 카드와(열려 있으면) 선택 시트를 다시 그린다. */
    internal fun renderProfiles() {
        renderCurrentProfile(activity.reptiles.firstOrNull { it.id == activity.selectedReptileId })
        refreshProfileSheet?.invoke()
        renderInlinePicker()
    }

    /** 홈 맨 위 "현재 개체" 카드. 누르면 개체 선택 시트가 열린다. */
    private fun renderCurrentProfile(selected: Reptile?) {
        val b = activity.binding
        val noProfiles = activity.reptiles.isEmpty()
        b.currentProfileName.text = when {
            noProfiles -> "프로필 추가"
            selected == null -> "개체 선택"
            else -> selected.name
        }
        b.currentProfileMeta.text = when {
            noProfiles -> "개체 프로필을 추가해 관리를 시작해 보세요"
            selected == null -> "눌러서 관리할 개체를 골라 주세요"
            else -> profileMeta(selected)
        }
        // 개체가 없으면 시트 대신 바로 추가 화면으로 가므로 펼침 표시를 뺀다
        b.currentProfileName.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (noProfiles) 0 else R.drawable.ic_expand_more, 0)
        b.currentProfileSwitcher.contentDescription = when {
            noProfiles -> "프로필 추가"
            selected == null -> "선택된 개체 없음, 눌러서 개체 고르기"
            else -> "현재 개체 ${selected.name}, 눌러서 다른 개체 고르기"
        }
        b.selectedProfileDetailButton.visibility = if (selected == null) View.GONE else View.VISIBLE
        bindProfilePhoto(b.currentProfilePhoto, selected, showAddIcon = noProfiles)
    }

    private fun profileMeta(reptile: Reptile): String = buildList {
        addAll(listOf(reptile.species, reptile.morph).filter { it.isNotBlank() })
        add(reptile.gender?.ifBlank { "미구분" } ?: "미구분")
    }.joinToString(" · ")

    /** 같은 사진을 다시 불러오면 깜빡이므로, 표시 중인 사진이 바뀔 때만 새로 그린다. */
    private fun bindProfilePhoto(image: ImageView, reptile: Reptile?, showAddIcon: Boolean = false) {
        val key = if (showAddIcon) "add" else "${reptile?.id}:${reptile?.photoUri}"
        if (image.tag == key) return
        image.tag = key
        Glide.with(activity).clear(image)
        image.clipToOutline = true
        if (showAddIcon) {
            image.background = activity.getDrawable(R.drawable.bg_profile_add_circle)
            image.scaleType = ImageView.ScaleType.CENTER_INSIDE
            image.setImageResource(R.drawable.ic_input_add)
            image.imageTintList = android.content.res.ColorStateList.valueOf(activity.appColor(R.color.forest))
            return
        }
        image.background = activity.getDrawable(R.drawable.bg_profile_circle)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.imageTintList = null
        image.setImageResource(R.drawable.ic_lizard_placeholder)
        reptile?.photoUri?.let { uri ->
            Glide.with(activity)
                .load(android.net.Uri.parse(uri))
                .override(dp(56), dp(56))
                .centerCrop()
                .placeholder(R.drawable.ic_lizard_placeholder)
                .error(R.drawable.ic_lizard_placeholder)
                .into(image)
        }
    }

    /** 열려 있는 개체 선택 시트를 현재 데이터로 다시 그린다. 시트가 닫혀 있으면 null. */
    private var refreshProfileSheet: (() -> Unit)? = null

    /** 오늘 예정된 식단 중 아직 완료하지 않은 것이 있는지. 시트의 빨간 점에 쓴다. */
    private fun hasPendingDietToday(reptileId: Long): Boolean {
        val today = LocalDate.now()
        return schedules.any { schedule ->
            schedule.reptileId == reptileId && schedule.isDiet() && schedule.isScheduledOn(today) &&
                careLogStatus[schedule.id to today.toEpochDay()] != "완료"
        }
    }

    private fun showProfileSheet() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(activity)
        var query = ""
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        val sortButton = TextView(activity).apply {
            textSize = 13f
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            val ripple = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) setBackgroundResource(ripple.resourceId)
        }
        root.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, 0, 0)
            addView(TextView(activity).apply {
                text = "개체 선택"
                textSize = 21f
                setTextColor(activity.appColor(R.color.text_primary))
                typeface = activity.resources.pretendardBold()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(sortButton)
        })
        val legend = TextView(activity).apply {
            text = "빨간 점은 오늘 식단을 아직 안 한 개체예요"
            textSize = 13f
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(dp(4), dp(2), 0, 0)
        }
        root.addView(legend)
        // 개체가 많을 때만 검색창을 둔다. 몇 마리일 때는 한눈에 보여서 오히려 방해가 된다.
        val searchInput = if (activity.reptiles.size > PROFILE_SEARCH_THRESHOLD) {
            val layout = com.google.android.material.textfield.TextInputLayout(activity).apply { hint = "이름, 종, 모프로 찾기" }
            val input = com.google.android.material.textfield.TextInputEditText(layout.context).apply {
                maxLines = 1
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            }
            layout.addView(input)
            root.addView(layout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            input
        } else null
        val emptyText = TextView(activity).apply {
            text = "찾는 개체가 없어요"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(0, dp(24), 0, dp(24))
            visibility = View.GONE
        }
        root.addView(emptyText)
        val sheetWidth = minOf(activity.resources.displayMetrics.widthPixels, dp(PROFILE_SHEET_MAX_WIDTH_DP))
        val columns = ((sheetWidth - dp(40)) / dp(PROFILE_CELL_MIN_WIDTH_DP)).coerceAtLeast(3)
        val cellWidth = (sheetWidth - dp(40)) / columns
        val grid = android.widget.GridLayout(activity).apply { columnCount = columns }
        root.addView(grid, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })

        fun render() {
            sortButton.text = "${profileSortLabels()[profileSortMode]} ▾"
            sortButton.contentDescription = "정렬: ${profileSortLabels()[profileSortMode]}, 눌러 변경"
            val words = query.trim()
            val reptiles = sortedProfiles().filter { reptile ->
                words.isEmpty() || listOf(reptile.name, reptile.species, reptile.morph).any { it.contains(words, ignoreCase = true) }
            }
            val pending = reptiles.map { hasPendingDietToday(it.id) }
            legend.visibility = if (pending.any { it }) View.VISIBLE else View.GONE
            emptyText.visibility = if (reptiles.isEmpty() && words.isNotEmpty()) View.VISIBLE else View.GONE
            fillProfileGrid(grid, cellWidth, reptiles, pending, showAddCell = words.isEmpty(), beforeAction = dialog::dismiss)
        }

        sortButton.setOnClickListener { view ->
            view.clickHaptic()
            android.widget.PopupMenu(activity, view).apply {
                profileSortLabels().forEachIndexed { index, label -> menu.add(0, index, index, label) }
                menu.setGroupCheckable(0, true, true)
                menu.findItem(profileSortMode)?.isChecked = true
                setOnMenuItemClickListener { item ->
                    if (profileSortMode != item.itemId) {
                        profileSortMode = item.itemId
                        activity.appSettings.profileSortMode = item.itemId
                        render()
                        renderInlinePicker()
                    }
                    true
                }
            }.show()
        }
        searchInput?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                query = s?.toString().orEmpty()
                render()
            }
        })
        searchInput?.let { root.dismissKeyboardOnOutsideTouch(it) }

        render()
        refreshProfileSheet = ::render
        dialog.setOnDismissListener { refreshProfileSheet = null }
        dialog.setContentView(androidx.core.widget.NestedScrollView(activity).apply { addView(root) })
        dialog.openFullyExpanded()
        dialog.show()
    }

    private fun selectProfile(reptile: Reptile) {
        if (activity.selectedReptileId == reptile.id) return
        activity.selectedReptileId = reptile.id
        activity.appSettings.lastSelectedProfileId = reptile.id
        renderDashboard()
    }

    /** 시트와 넓은 화면의 펼침 목록이 함께 쓰는 개체 격자. beforeAction은 칸을 누를 때 먼저 실행된다(시트 닫기). */
    private fun fillProfileGrid(
        grid: android.widget.GridLayout,
        cellWidth: Int,
        reptiles: List<Reptile>,
        pending: List<Boolean>,
        showAddCell: Boolean,
        beforeAction: () -> Unit = {},
    ) {
        grid.removeAllViews()
        if (showAddCell) {
            grid.addView(profileCell(cellWidth, label = "프로필 추가", reptile = null, selected = false, pending = false,
                onClick = { beforeAction(); openEditor(null) }))
        }
        reptiles.forEachIndexed { index, reptile ->
            grid.addView(profileCell(cellWidth, label = reptile.name, reptile = reptile,
                selected = reptile.id == activity.selectedReptileId, pending = pending[index],
                onClick = { beforeAction(); selectProfile(reptile) },
                onLongClick = { beforeAction(); openDetail(reptile.id) }))
        }
    }

    /** 마지막으로 그린 펼침 목록의 내용. 같으면 다시 만들지 않는다(식단 기록이 바뀔 때마다 사진이 깜빡이지 않게). */
    private var inlinePickerKey: List<Any?>? = null

    /** 넓은 화면(layout-w600dp)에서만 있는 펼침 목록. 카드 아래 빈 공간에 개체 격자를 바로 보여 준다.
     *  너무 길어지지 않게 몇 줄까지만 보여 주고, 나머지는 "전체 보기"로 시트를 연다. */
    private fun renderInlinePicker() {
        val container = activity.binding.inlineProfilePicker ?: return
        if (activity.reptiles.isEmpty()) {
            container.visibility = View.GONE
            inlinePickerKey = null
            return
        }
        container.visibility = View.VISIBLE
        val width = container.width - container.paddingStart - container.paddingEnd
        if (width <= 0) {
            // 첫 레이아웃 전에는 폭을 모르므로 레이아웃이 끝난 뒤 다시 그린다
            // 그 사이 화면이 다시 만들어졌으면(크기·테마 변경) 닫힌 옛 화면에서 그리지 않는다
            container.post { if (!activity.isDestroyed && container.width > 0) renderInlinePicker() }
            return
        }
        val columns = (width / dp(PROFILE_CELL_MIN_WIDTH_DP)).coerceAtLeast(3)
        val cellWidth = width / columns
        val all = sortedProfiles()
        val capacity = columns * INLINE_PICKER_MAX_ROWS - 1 // 맨 앞 "프로필 추가" 칸
        // 선택한 개체가 보이는 줄 밖에 있으면 마지막 칸을 그 개체로 채워 늘 보이게 한다
        val selected = all.firstOrNull { it.id == activity.selectedReptileId }
        val shown = all.take(capacity).let { head ->
            if (selected == null || selected in head) head else head.dropLast(1) + selected
        }
        val pending = shown.map { hasPendingDietToday(it.id) }
        val key = listOf(columns, cellWidth, activity.selectedReptileId, all.size) +
            shown.mapIndexed { i, r -> listOf(r.id, r.name, r.photoUri, pending[i]) }
        if (key == inlinePickerKey) return
        inlinePickerKey = key

        container.removeAllViews()
        val grid = android.widget.GridLayout(activity).apply { columnCount = columns }
        fillProfileGrid(grid, cellWidth, shown, pending, showAddCell = true)
        container.addView(grid)
        if (pending.any { it }) container.addView(TextView(activity).apply {
            text = "빨간 점은 오늘 식단을 아직 안 한 개체예요"
            textSize = 12f
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(dp(6), dp(6), 0, 0)
        })
        if (all.size > shown.size) container.addView(TextView(activity).apply {
            text = "전체 ${all.size}마리 보기"
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setTextColor(activity.appColor(R.color.forest))
            typeface = activity.resources.pretendardBold()
            val ripple = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) setBackgroundResource(ripple.resourceId)
            setOnClickListener { view -> view.clickHaptic(); showProfileSheet() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        // "전체 보기" 눌림 배경을 카드 좌우·아래 끝까지 채운다(피커 안쪽 여백: 좌우 10dp, 아래 12dp)
        container.bleedPressableRows(dp(10), dp(12))
    }

    /** 시트의 개체 칸: 동그란 사진(오늘 식단 미실시면 빨간 점) + 이름. reptile이 null이면 "프로필 추가" 칸. */
    private fun profileCell(
        width: Int,
        label: String,
        reptile: Reptile?,
        selected: Boolean,
        pending: Boolean,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null,
    ): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(8), dp(4), dp(6))
        if (selected) setBackgroundResource(R.drawable.bg_profile_selected) else {
            val ripple = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) setBackgroundResource(ripple.resourceId)
        }
        layoutParams = android.widget.GridLayout.LayoutParams().apply {
            this.width = width
            height = android.widget.GridLayout.LayoutParams.WRAP_CONTENT
        }
        contentDescription = when {
            reptile == null -> "프로필 추가"
            else -> listOfNotNull(
                label,
                "오늘 식단 미실시".takeIf { pending },
                "선택됨".takeIf { selected },
                "눌러 선택, 길게 눌러 상세 보기",
            ).joinToString(", ")
        }
        setOnClickListener { view ->
            if (reptile == null) view.clickHaptic() else view.selectionHaptic()
            onClick()
        }
        onLongClick?.let { action ->
            setOnLongClickListener { view ->
                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                action()
                true
            }
        }
        addView(android.widget.FrameLayout(context).apply {
            addView(ImageView(context).also { bindProfilePhoto(it, reptile, showAddIcon = reptile == null) },
                android.widget.FrameLayout.LayoutParams(dp(56), dp(56)))
            if (pending) addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(activity.appColor(R.color.danger))
                    setStroke(dp(2), activity.appColor(R.color.surface_card))
                }
            }, android.widget.FrameLayout.LayoutParams(dp(14), dp(14), Gravity.TOP or Gravity.END))
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        addView(TextView(context).apply {
            text = label
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            fitProfileLabel()
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
            setTextColor(activity.appColor(if (reptile == null || selected) R.color.forest else R.color.text_secondary))
            // 테마 폰트에 스타일을 합성하면 시스템 폰트로 대체되어 굵기별 패밀리를 직접 지정한다
            typeface = if (reptile == null || selected) activity.resources.pretendardBold() else activity.resources.getFont(R.font.pretendard)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(22)))
    }

    internal fun loadWeightHistory(reptileId: Long) {
        weightLoadedReptileId = reptileId
        activity.lifecycleScope.launch {
            val records = withContext(Dispatchers.IO) { activity.database.weightRecordDao().allForReptile(reptileId) }
            if (activity.selectedReptileId != reptileId) return@launch
            val period = WeightChartPreferences.homePeriod(activity)
            val cutoff = period.cutoffEpochDay()
            val visibleRecords = records.filter { it.recordedAt >= cutoff }
            val values = visibleRecords.map { it.grams }
            val labels = visibleRecords.map { record ->
                LocalDate.ofEpochDay(record.recordedAt).format(DateTimeFormatter.ofPattern("M/d"))
            }
            val hasVisibleRecords = visibleRecords.isNotEmpty()
            activity.binding.weightPeriodLabel.text = period.displayName
            activity.binding.homeWeightChartContent.visibility = if (hasVisibleRecords) View.VISIBLE else View.INVISIBLE
            activity.binding.homeWeightChartEmpty.visibility = if (hasVisibleRecords) View.GONE else View.VISIBLE
            activity.binding.homeWeightChartEmpty.setWeightNumberText("${period.displayName} 기록 없음")
            activity.binding.weightChart.setValues(values, labels)
            activity.binding.weightAxisLabels.setValues(values)
            activity.binding.currentWeight.setWeightNumberText(records.lastOrNull()?.grams?.let { "최근 ${formatGrams(it)}g" } ?: "기록 없음")
        }
    }

    // ---- 내부 구현 ----

    /** 프로필 칸 아래 이름표는 칸 크기가 고정이라, 시스템 글꼴을 키우면 글자가 잘린다("프로필 추가" → "프로필", 이름 아랫부분).
     *  평소 크기(12sp, 글꼴 배율 반영)에서 시작해 칸에 들어갈 때까지 줄이되, 배율과 상관없이 8dp 밑으로는 줄이지 않는다. */
    private fun TextView.fitProfileLabel() {
        val metrics = resources.displayMetrics
        val maxPx = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, metrics).toInt()
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            this, dp(8).coerceAtMost(maxPx), maxPx, 1, android.util.TypedValue.COMPLEX_UNIT_PX
        )
    }

    private fun observeCareData() {
        activity.database.careScheduleDao().observeAll().observe(activity) {
            schedules = it
            renderDashboard()
        }
        // 홈은 오늘 기록만 본다. 시작일 이후로 묶으면 앱이 며칠 살아 있어도 '오늘'은 늘 범위 안이다.
        activity.database.careLogDao().observeSince(LocalDate.now().toEpochDay()).observe(activity) { logs ->
            careLogStatus = logs.associate { (it.scheduleId to it.completedDate) to it.status }
            renderDashboard()
        }
    }

    /** 앱이 백그라운드에서 며칠 살아 있어도 홈이 오늘 기준으로 다시 그려지도록, 돌아올 때마다 갱신한다. */
    internal fun onResume() {
        activity.binding.currentDate.text = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy년 MM월 dd일"))
        renderDashboard()
    }

    private fun setupActions() {
        activity.binding.currentDate.text = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy년 MM월 dd일"))
        activity.binding.selectedProfileDetailButton.setOnClickListener { view ->
            view.confirmHaptic()
            activity.selectedReptileId?.let(::openDetail)
        }
        activity.binding.currentProfileSwitcher.setOnClickListener { view ->
            view.clickHaptic()
            if (activity.reptiles.isEmpty()) openEditor(null) else showProfileSheet()
        }
        activity.binding.weightDetailButton.setOnClickListener { view ->
            view.clickHaptic()
            openWeightHistory()
        }
    }



    private fun renderPlannedCare(reptileId: Long) {
        activity.binding.plannedCareList.removeAllViews()
        val today = LocalDate.now()
        val occurrences = schedules
            .filter { it.reptileId == reptileId && it.isDiet() && it.isScheduledOn(today) }
            .map { it to today }
        if (occurrences.isEmpty()) {
            activity.binding.plannedCareList.addView(TextView(activity).apply {
                text = "오늘 예정된 식단이 없어요"
                setTextColor(activity.appColor(R.color.text_secondary))
                setPadding(0, dp(8), 0, dp(8))
            })
            return
        }
        activity.binding.plannedCareList.addView(activity.settingsCard(verticalPaddingDp = 6) {
            occurrences.forEachIndexed { index, (schedule, date) ->
                val status = careLogStatus[schedule.id to date.toEpochDay()] ?: "미실시"
                if (index > 0) addView(View(context).apply {
                    tag = CARD_DIVIDER_TAG
                    setBackgroundColor(activity.appColor(R.color.forest_light))
                    layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(40) }
                })
                addView(reminderRow(schedule, date, status))
            }
            // 눌림 배경이 카드 끝까지 차도록(공용 카드 안쪽 여백: 좌우 16dp, 위아래 6dp)
            bleedPressableRows(dp(16), dp(6))
        })
    }

    /** 체크 · 식단 이름/날짜 · 상태 배지. 행 전체가 체크 영역이다. */
    private fun reminderRow(schedule: CareSchedule, date: LocalDate, status: String): View {
        val done = status == "완료"
        val dateText = date.format(DateTimeFormatter.ofPattern("M/d (E)"))
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            val ripple = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                setBackgroundResource(ripple.resourceId)
            }
            contentDescription = "$dateText ${schedule.careType}, $status"
            addView(com.google.android.material.checkbox.MaterialCheckBox(context).apply {
                isChecked = done
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                buttonTintList = android.content.res.ColorStateList.valueOf(
                    activity.appColor(if (done) R.color.forest else R.color.text_secondary)
                )
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = -dp(6) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = schedule.careType
                    textSize = 17f
                    setTextColor(activity.appColor(R.color.text_primary))
                })
                addView(TextView(context).apply {
                    text = listOfNotNull(dateText, schedule.memo?.takeIf { it.isNotBlank() }).joinToString(" · ")
                    textSize = 14f
                    setTextColor(activity.appColor(R.color.text_secondary))
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            addView(TextView(context).apply {
                text = status
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                val accent = activity.appColor(if (done) R.color.forest else R.color.danger)
                setTextColor(accent)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(99).toFloat()
                    setColor(if (done) activity.appColor(R.color.forest_light) else androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 0x24))
                }
            })
            setOnClickListener { view ->
                view.selectionHaptic()
                setCareStatus(schedule, date.toEpochDay(), if (done) "미실시" else "완료")
            }
        }
    }

    private fun setCareStatus(schedule: CareSchedule, date: Long, status: String) {
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    activity.database.careLogDao().setStatus(schedule.id, date, status)
                }
            }.onFailure {
                activity.showBriefToast("상태를 저장하지 못했어요")
            }
        }
    }


    private fun profileSortLabels(): Array<String> = activity.resources.getStringArray(R.array.profile_sort_types)

    private fun sortedProfiles(): List<Reptile> {
        return ProfileSorter.sortedProfiles(activity.reptiles, profileSortMode)
    }

    private fun openEditor(id: Long?) = activity.startActivity(Intent(activity, ReptileEditActivity::class.java).apply { id?.let { putExtra(ReptileEditActivity.EXTRA_ID, it) } })
    private fun openDetail(id: Long) = activity.startActivity(Intent(activity, ReptileDetailActivity::class.java).putExtra(ReptileDetailActivity.EXTRA_ID, id))
    private fun openWeightHistory() {
        val reptileId = activity.selectedReptileId
        if (reptileId == null) {
            activity.showBriefToast(if (activity.reptiles.isEmpty()) "먼저 개체를 등록해 주세요" else "먼저 개체를 선택해 주세요")
            return
        }
        activity.startActivity(Intent(activity, WeightHistoryActivity::class.java).putExtra(WeightHistoryActivity.EXTRA_REPTILE_ID, reptileId))
    }

    private fun dp(value: Int): Int = activity.dp(value)

    companion object {
        private const val NOTICE_URL = "https://raw.githubusercontent.com/HotSpicyMango/beardylog/master/notice.txt"
        private const val PROFILE_CELL_MIN_WIDTH_DP = 82
        /** M3 바텀시트 최대 폭(640dp). 태블릿에서 칸 수를 이 폭 기준으로 센다. */
        private const val PROFILE_SHEET_MAX_WIDTH_DP = 640
        private const val PROFILE_SEARCH_THRESHOLD = 8
        private const val INLINE_PICKER_MAX_ROWS = 3
    }
}
