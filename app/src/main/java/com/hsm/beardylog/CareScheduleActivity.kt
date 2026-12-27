package com.hsm.beardylog

import android.app.DatePickerDialog
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hsm.beardylog.data.AppDatabase
import com.hsm.beardylog.data.CareLog
import com.hsm.beardylog.data.CareSchedule
import com.hsm.beardylog.databinding.ActivityCareScheduleBinding
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class CareScheduleActivity : AppBaseActivity() {
    override val swipeBackEnabled get() = true
    override fun canSwipeBack() = !hasUnsavedChanges()
    override fun onSwipeBackRefused() = requestClose()
    private lateinit var binding: ActivityCareScheduleBinding
    private lateinit var database: AppDatabase
    private var selectedDate = LocalDate.now()
    private var schedules: List<CareSchedule> = emptyList()
    private var logs: List<CareLog> = emptyList()
    private var editingScheduleId: Long? = null
    private var initialFormState: FormState? = null
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy년 M월 d일")
    private val dayLabels = listOf("월", "화", "수", "목", "금", "토", "일")
    private val careTypes: List<String> get() = resources.getStringArray(R.array.care_types).toList()
    private val weekDays: List<String> get() = resources.getStringArray(R.array.week_days).toList()
    private fun careTypePosition() = careTypes.indexOf(binding.typeInput.text.toString()).coerceAtLeast(0)
    private fun repeatDayPosition() = weekDays.indexOf(binding.dayInput.text.toString()).coerceAtLeast(0)
    private fun mealTimeChips() = listOf(binding.morningChip, binding.eveningChip)
    private fun memoFromForm(): String = CareSchedule.memoWithMealTime(
        mealTimeChips().firstOrNull { it.isChecked }?.text?.toString(),
        binding.memoInput.text?.toString()?.trim().orEmpty()
    )
    private data class FormState(
        val editingScheduleId: Long?,
        val selectedDate: LocalDate,
        val repeating: Boolean,
        val repeatDayPosition: Int,
        val careTypePosition: Int,
        val memo: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCareScheduleBinding.inflate(layoutInflater)
        setContentView(binding.root)
        database = AppDatabase.getInstance(applicationContext)
        val reptileId = intent.getLongExtra(EXTRA_REPTILE_ID, -1L)
        // 다른 화면들과 동일하게, 개체를 특정하지 못하면 들어오지 않는다. 그냥 두면 reptileId=-1로
        // 저장이 시도되고 FK 위반으로 "저장하지 못했어요"만 반복돼 원인을 알 수 없다.
        if (reptileId <= 0L) {
            finish()
            return
        }
        binding.toolbar.setNavigationIcon(R.drawable.ic_back)
        binding.toolbar.navigationIcon?.let { DrawableCompat.setTint(it, appColor(R.color.text_primary)) }
        binding.toolbar.setNavigationOnClickListener { view ->
            view.clickHaptic()
            closeLikeBackGesture()
        }
        savedInstanceState?.let { saved ->
            selectedDate = LocalDate.ofEpochDay(saved.getLong(KEY_SELECTED_DATE, selectedDate.toEpochDay()))
            editingScheduleId = saved.getLong(KEY_EDITING_ID, -1L).takeIf { it > 0L }
            if (editingScheduleId != null) binding.saveButton.text = "일정 수정"
        }
        binding.typeInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, careTypes))
        binding.typeInput.setText(careTypes.first(), false)
        binding.dayInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, weekDays))
        binding.dayInput.setText(weekDays.first(), false)
        updateDateButton()
        initialFormState = currentFormState()
        binding.modeGroup.setOnCheckedChangeListener { _, checkedId ->
            if (binding.oneTimeRadio.isPressed || binding.repeatRadio.isPressed) {
                binding.modeGroup.selectionHaptic()
            }
            updateMode(checkedId == R.id.repeatRadio)
        }
        mealTimeChips().forEach { chip -> chip.setOnClickListener { it.selectionHaptic() } }
        binding.dateButton.setOnClickListener { view ->
            view.clickHaptic()
            pickDate()
        }
        binding.saveButton.setOnClickListener { view ->
            view.clickHaptic()
            saveSchedule(reptileId)
        }
        database.careScheduleDao().observeForReptile(reptileId).observe(this) {
            schedules = it
            renderSchedules()
        }
        database.careLogDao().observeForReptile(reptileId).observe(this) {
            logs = it
            renderSchedules()
        }
    }

    /** 회전이나 프로세스 종료로 화면이 다시 만들어져도 고른 날짜와 '수정 중'인 일정은 살아 있어야 한다.
     *  이게 없으면 수정하던 일정이 새 일정으로 저장돼 중복이 생긴다. 입력 필드 자체는 뷰가 알아서 복원한다.
     *  ponytail: 미저장 경고의 기준점(initialFormState)은 복원 후 현재 상태로 다시 잡는다 —
     *  회전 직전까지 친 내용은 경고 대상에서 빠지지만, 그 이후 수정은 정상적으로 잡힌다. */
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(KEY_SELECTED_DATE, selectedDate.toEpochDay())
        outState.putLong(KEY_EDITING_ID, editingScheduleId ?: -1L)
        super.onSaveInstanceState(outState)
    }

    private fun pickDate() {
        DatePickerDialog(this, { _, year, month, day ->
            selectedDate = LocalDate.of(year, month + 1, day)
            updateDateButton()
        }, selectedDate.year, selectedDate.monthValue - 1, selectedDate.dayOfMonth).show()
    }

    private fun updateDateButton() {
        binding.dateButton.text = "날짜: ${selectedDate.format(dateFormatter)}"
    }

    private fun saveSchedule(reptileId: Long) {
        val repeating = binding.repeatRadio.isChecked
        val schedule = CareSchedule().apply {
            this.reptileId = reptileId
            scheduledDate = selectedDate.toEpochDay()
            careType = careTypes[careTypePosition()]
            memo = memoFromForm()
            repeatDayOfWeek = if (repeating) repeatDayPosition() + 1 else null
        }
        val updateId = editingScheduleId
        binding.saveButton.isEnabled = false
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (updateId == null) database.careScheduleDao().insert(schedule)
                    else {
                        schedule.id = updateId
                        database.careScheduleDao().update(schedule)
                    }
                }
            }.onSuccess {
                editingScheduleId = null
                binding.memoInput.text?.clear()
                binding.mealTimeGroup.clearCheck()
                binding.saveButton.text = "일정 저장"
                binding.saveButton.isEnabled = true
                initialFormState = currentFormState()
                binding.saveButton.confirmHaptic()
                showBriefToast("저장했어요")
            }.onFailure {
                binding.saveButton.isEnabled = true
                binding.saveButton.rejectHaptic()
                showBriefToast("저장하지 못했어요")
            }
        }
    }

    private fun renderSchedules() {
        if (!::binding.isInitialized) return
        binding.scheduleList.removeAllViews()
        if (schedules.isEmpty()) {
            binding.scheduleList.addView(TextView(this).apply {
                text = "등록된 일정이 없어요"
                setTextColor(context.appColor(R.color.text_secondary))
                setPadding(0, dp(8), 0, dp(8))
            })
            return
        }
        val today = LocalDate.now()
        val grouped = linkedMapOf<String, MutableList<Pair<CareSchedule, Long?>>>()
        schedules.sortedWith(compareBy<CareSchedule> { it.scheduledDate }.thenBy { it.id }).forEach { schedule ->
            val effectiveDate = when {
                schedule.repeatDayOfWeek == null -> schedule.scheduledDate
                schedule.repeatDayOfWeek == today.dayOfWeek.value -> today.toEpochDay()
                else -> null
            }
            val key = effectiveDate?.let { "date:$it" } ?: "repeat:${schedule.repeatDayOfWeek}"
            grouped.getOrPut(key) { mutableListOf() }.add(schedule to effectiveDate)
        }
        grouped.forEach { (key, entries) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setBackgroundResource(R.drawable.bg_photo_placeholder)
                // 넓힌 체크 행의 눌림 배경이 둥근 모서리 밖으로 나가지 않게 한다
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
            }
            row.addView(TextView(this).apply {
                text = if (key.startsWith("date:")) {
                    LocalDate.ofEpochDay(key.removePrefix("date:").toLong()).format(dateFormatter)
                } else {
                    "매주 ${dayLabels.getOrNull((entries.first().first.repeatDayOfWeek ?: 0) - 1) ?: "?"}요일"
                }
                setTextColor(context.appColor(R.color.text_primary))
                textSize = 17f
                typeface = resources.pretendardBold()
            })
            entries.forEach { (schedule, effectiveDate) ->
                val currentLog = effectiveDate?.let { date -> logs.firstOrNull { it.scheduleId == schedule.id && it.completedDate == date } }
                val status = currentLog?.status ?: if (effectiveDate == null) "다음 반복일" else "미실시"
                val check = CheckBox(this).apply {
                    text = buildString {
                        append(schedule.careType)
                        if (!schedule.memo.isNullOrBlank()) append(" · ${schedule.memo}")
                        append("  [$status]")
                    }
                    isChecked = status == "완료"
                    isEnabled = effectiveDate != null
                    setTextColor(context.appColor(if (status == "미실시") R.color.danger else R.color.text_secondary))
                    setOnClickListener { view ->
                        view.selectionHaptic()
                        effectiveDate?.let { setStatus(schedule, it, if (isChecked) "완료" else "미실시") }
                    }
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    // 누르기는 감싼 행이 받아 눌림 배경이 칸 좌우 끝까지 차게 한다
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val actions = LinearLayout(this).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    if (effectiveDate != null) {
                        isClickable = true
                        isFocusable = true
                        contentDescription = check.text
                        accessibilityDelegate = checkableAccessibility(check)
                        setOnClickListener { check.performClick() }
                    }
                }
                actions.addView(check)
                actions.addView(MaterialButton(this@CareScheduleActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "수정"
                    applyScheduleActionButtonStyle(R.color.forest)
                    applyEditButtonStyle()
                    setOnClickListener { view ->
                        view.clickHaptic()
                        beginEdit(schedule)
                    }
                })
                actions.addView(MaterialButton(this@CareScheduleActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "삭제"
                    applyScheduleActionButtonStyle(R.color.danger)
                    applyDeleteButtonStyle()
                    setOnClickListener { view ->
                        view.clickHaptic()
                        confirmDelete(schedule)
                    }
                })
                row.addView(actions)
            }
            row.bleedPressableRows(dp(14), dp(12))
            binding.scheduleList.addView(row)
        }
    }

    private fun MaterialButton.applyScheduleActionButtonStyle(colorRes: Int) {
        val actionColor = ColorStateList.valueOf(this@CareScheduleActivity.appColor(colorRes))
        minWidth = 0
        minimumWidth = 0
        // 보이는 높이는 36dp로 두고 터치 영역만 48dp로 넓혀, 위아래 줄 버튼이 붙어 보이지 않게 한다
        applyButtonHeight(48)
        insetTop = dp(6)
        insetBottom = dp(6)
        strokeWidth = dp(1)
        strokeColor = actionColor
        setTextColor(actionColor)
        backgroundTintList = ColorStateList.valueOf(this@CareScheduleActivity.appColor(R.color.surface_card))
        setPadding(dp(10), 0, dp(10), 0)
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(6)
        }
    }

    private fun setStatus(schedule: CareSchedule, date: Long, status: String) {
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    database.careLogDao().setStatus(schedule.id, date, status)
                }
            }.onFailure {
                showBriefToast("상태를 저장하지 못했어요")
            }
        }
    }

    private fun updateMode(repeating: Boolean) {
        binding.dayInputLayout.visibility = if (repeating) View.VISIBLE else View.GONE
        binding.dateButton.visibility = if (repeating) View.GONE else View.VISIBLE
    }

    private fun beginEdit(schedule: CareSchedule) {
        // 다른 일정을 새로 작성하던 중에 목록에서 "수정"을 누르면, 확인 없이 그대로 폼을
        // 덮어써서 작성 중이던 내용을 잃게 된다. requestClose()와 동일한 기준으로 한 번 확인한다.
        if (hasUnsavedChanges()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("변경 사항 취소")
                .setMessage("작성 중인 내용이 있어요. 취소하고 이 일정을 수정할까요?")
                .setNegativeButton("계속 작성", null)
                .setPositiveButton("수정하기") { _, _ -> applyEdit(schedule) }
                .show()
            return
        }
        applyEdit(schedule)
    }

    private fun applyEdit(schedule: CareSchedule) {
        editingScheduleId = schedule.id
        binding.saveButton.text = "일정 수정"
        val memo = schedule.memo.orEmpty()
        val mealTime = CareSchedule.mealTimeOf(memo)
        mealTimeChips().forEach { it.isChecked = it.text.toString() == mealTime }
        binding.memoInput.setText(CareSchedule.memoWithoutMealTime(memo))
        binding.typeInput.setText(careTypes.getOrElse(careTypes.indexOf(schedule.careType)) { careTypes.first() }, false)
        selectedDate = LocalDate.ofEpochDay(schedule.scheduledDate)
        val repeatDay = schedule.repeatDayOfWeek
        if (repeatDay != null) {
            binding.modeGroup.check(R.id.repeatRadio)
            binding.dayInput.setText(weekDays[(repeatDay - 1).coerceIn(weekDays.indices)], false)
        } else {
            binding.modeGroup.check(R.id.oneTimeRadio)
            updateDateButton()
        }
        binding.memoInput.requestFocus()
        initialFormState = currentFormState()
    }

    private fun confirmDelete(schedule: CareSchedule) {
        MaterialAlertDialogBuilder(this)
            .setTitle("일정 삭제")
            .setMessage("이 일정과 실행 기록을 삭제할까요?")
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ ->
                lifecycleScope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) { database.careScheduleDao().delete(schedule) }
                    }.onSuccess {
                        showBriefToast("삭제했어요")
                    }.onFailure {
                        showBriefToast("삭제하지 못했어요")
                    }
                }
            }
            .show()
            .tintPositiveAsDanger()
    }

    private fun requestClose() {
        if (!hasUnsavedChanges()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("변경 사항 취소")
            .setMessage("저장하지 않은 변경 사항이 있어요. 나갈까요?")
            .setNegativeButton("계속 작성", null)
            .setPositiveButton("나가기") { _, _ -> finish() }
            .show()
    }

    private fun hasUnsavedChanges(): Boolean = currentFormState() != initialFormState

    private fun currentFormState(): FormState = FormState(
        editingScheduleId = editingScheduleId,
        selectedDate = selectedDate,
        repeating = binding.repeatRadio.isChecked,
        repeatDayPosition = repeatDayPosition(),
        careTypePosition = careTypePosition(),
        memo = memoFromForm()
    )


    companion object {
        const val EXTRA_REPTILE_ID = "reptile_id"
        private const val KEY_SELECTED_DATE = "selected_date"
        private const val KEY_EDITING_ID = "editing_schedule_id"
    }
}
