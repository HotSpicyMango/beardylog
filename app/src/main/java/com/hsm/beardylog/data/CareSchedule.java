package com.hsm.beardylog.data;

import androidx.annotation.Nullable;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

@Entity(tableName = "care_schedules", foreignKeys = @ForeignKey(entity = Reptile.class, parentColumns = "id", childColumns = "reptileId", onDelete = ForeignKey.CASCADE), indices = @Index("reptileId"))
public class CareSchedule {
    @PrimaryKey(autoGenerate = true) public long id;
    public long reptileId;
    public long scheduledDate;
    public String careType;
    public String memo;
    @Nullable public Integer repeatDayOfWeek;

    /** 식단으로 치는 관리 종류. 홈 주간표와 식단 알림이 같은 기준을 쓴다. (스피너 목록은 res/values/arrays.xml의 care_types) */
    public static final List<String> DIET_TYPES = Arrays.asList("충식", "채식", "사료", "금식");

    public boolean isDiet() { return DIET_TYPES.contains(careType); }

    /** 메모 앞에 붙이는 급여 시간대. 별도 컬럼 없이 "아침 · 귀뚜라미 5마리"처럼 메모에 함께 저장한다. */
    public static final List<String> MEAL_TIMES = Arrays.asList("아침", "저녁");
    private static final String MEAL_TIME_SEPARATOR = " · ";

    /** 메모 앞에 붙은 시간대. 없으면 null. */
    @Nullable public static String mealTimeOf(String memo) {
        for (String time : MEAL_TIMES) {
            if (memo.equals(time) || memo.startsWith(time + MEAL_TIME_SEPARATOR)) return time;
        }
        return null;
    }

    public static String memoWithoutMealTime(String memo) {
        String time = mealTimeOf(memo);
        if (time == null) return memo;
        return memo.equals(time) ? "" : memo.substring(time.length() + MEAL_TIME_SEPARATOR.length());
    }

    /** 고른 시간대를 메모 앞에 붙인다. 직접 적어 둔 시간대가 있으면 겹치지 않게 바꿔 끼운다. */
    public static String memoWithMealTime(@Nullable String time, String memo) {
        if (time == null) return memo;
        String rest = memoWithoutMealTime(memo);
        return rest.isEmpty() ? time : time + MEAL_TIME_SEPARATOR + rest;
    }

    /** 요일 반복이면 그 요일마다, 아니면 지정한 날짜 하루만 해당한다. */
    public boolean isScheduledOn(LocalDate date) {
        return repeatDayOfWeek != null
                ? repeatDayOfWeek == date.getDayOfWeek().getValue()
                : scheduledDate == date.toEpochDay();
    }
}
