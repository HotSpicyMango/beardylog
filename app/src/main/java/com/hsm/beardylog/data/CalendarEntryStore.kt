package com.hsm.beardylog.data

import android.content.Context
import java.time.LocalDate
import java.time.YearMonth

class CalendarEntryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class MonthEntry(
        val checkedTasks: Set<String>,
        val hospital: String,
        val medicine: String,
        val memo: String
    )

    fun checkedValue(date: LocalDate, label: String): Boolean =
        prefs.getBoolean(key(date, "task_$label"), false)

    fun saveCheckedValue(date: LocalDate, label: String, checked: Boolean) {
        // 해제는 키를 지운다. false를 남기면 체크했다 푼 날짜마다 값이 영영 쌓인다.
        val taskKey = key(date, "task_$label")
        prefs.edit().apply { if (checked) putBoolean(taskKey, true) else remove(taskKey) }.apply()
    }

    fun textValue(date: LocalDate, field: String): String =
        prefs.getString(key(date, field), "").orEmpty()

    fun saveTextValue(date: LocalDate, field: String, value: String) {
        prefs.edit().putString(key(date, field), value.trim()).apply()
    }

    /** 다른 곳(백업 복원 등)에서 기록이 바뀐 걸 알아야 할 때. 저장소는 리스너를 약하게 잡으므로 부르는 쪽이 붙들고 있어야 한다. */
    fun registerChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun deleteDate(date: LocalDate, taskLabels: Collection<String>) {
        prefs.edit().apply {
            taskLabels.forEach { label -> remove(key(date, "task_$label")) }
            listOf("hospital", "medicine", "memo").forEach { field -> remove(key(date, field)) }
        }.apply()
    }

    fun monthEntries(month: YearMonth, taskLabels: Collection<String>): Map<LocalDate, MonthEntry> {
        val values = prefs.all
        val entries = linkedMapOf<LocalDate, MonthEntry>()
        for (day in 1..month.lengthOfMonth()) {
            val date = month.atDay(day)
            val checkedTasks = taskLabels.filterTo(linkedSetOf()) { label ->
                values[key(date, "task_$label")] as? Boolean == true
            }
            val hospital = values[key(date, "hospital")] as? String ?: ""
            val medicine = values[key(date, "medicine")] as? String ?: ""
            val memo = values[key(date, "memo")] as? String ?: ""
            if (checkedTasks.isNotEmpty() || hospital.isNotBlank() || medicine.isNotBlank() || memo.isNotBlank()) {
                entries[date] = MonthEntry(checkedTasks, hospital, medicine, memo)
            }
        }
        return entries
    }

    /** Raw key/value snapshot of every stored entry, for backup. Values are always Boolean or String. */
    fun exportAll(): Map<String, Any> {
        val snapshot = LinkedHashMap<String, Any>()
        prefs.all.forEach { (key, value) ->
            when (value) {
                is Boolean -> snapshot[key] = value
                is String -> snapshot[key] = value
            }
        }
        return snapshot
    }

    /** Replaces all stored entries with [entries] (as returned by [exportAll]), for restore. */
    fun importAll(entries: Map<String, Any?>) {
        prefs.edit().apply {
            clear()
            entries.forEach { (key, value) ->
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is String -> putString(key, value)
                }
            }
        }.apply()
    }

    private fun key(date: LocalDate, field: String): String = "${date.toEpochDay()}_$field"

    companion object {
        /** 달력 날짜별 체크리스트 항목. 달력 화면과 오늘 일정 알림이 같은 목록을 쓴다. */
        val CHECKLIST_LABELS = listOf("수분 급여", "배변", "온욕", "구충제", "사육장 청소", "UVB 교체", "칼슘", "비타민")
        private const val PREFS_NAME = "calendar_entries"
    }
}
