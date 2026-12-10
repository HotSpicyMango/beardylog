package com.hsm.beardylog

import android.content.Context
import android.os.Build
import android.util.TypedValue
import androidx.appcompat.app.AppCompatDelegate
import androidx.annotation.ColorRes
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat

enum class AppThemePalette(
    val preferenceKey: String,
    val displayName: String,
    val description: String,
    @param:StyleRes val styleRes: Int,
    @param:ColorRes val previewColorRes: Int,
    /** 배경화면 색(Material You)은 Android 12부터 있다. 그 아래 버전에서는 목록에서 숨기고 기본으로 대신한다. */
    val minSdk: Int = 0
) {
    OCEAN(
        preferenceKey = "ocean",
        displayName = "기본",
        description = "기본 색",
        styleRes = R.style.Theme_Beardylog,
        previewColorRes = R.color.palette_ocean_accent
    ),
    SYSTEM(
        preferenceKey = "system",
        displayName = "시스템 색상",
        description = "배경화면에 맞춘 색",
        styleRes = R.style.Theme_Beardylog_System,
        previewColorRes = R.color.palette_system_accent,
        minSdk = Build.VERSION_CODES.S
    ),
    /** 하늘색(#97B4D6). 저장된 설정 호환을 위해 키는 "aqua" 유지. */
    AQUA(
        preferenceKey = "aqua",
        displayName = "2027",
        description = "Sky Blue",
        styleRes = R.style.Theme_Beardylog_Aqua,
        previewColorRes = R.color.palette_aqua_accent
    ),
    LAVENDER(
        preferenceKey = "lavender",
        displayName = "퍼플",
        description = "Lavender",
        styleRes = R.style.Theme_Beardylog_Lavender,
        previewColorRes = R.color.palette_lavender_accent
    ),
    ROSE(
        preferenceKey = "rose",
        displayName = "핑크",
        description = "Cherry Blossom",
        styleRes = R.style.Theme_Beardylog_Rose,
        previewColorRes = R.color.palette_rose_accent
    ),
    CORAL(
        preferenceKey = "coral",
        displayName = "오렌지",
        description = "Coral",
        styleRes = R.style.Theme_Beardylog_Coral,
        previewColorRes = R.color.palette_coral_accent
    );

    val isAvailable: Boolean get() = Build.VERSION.SDK_INT >= minSdk

    companion object {
        /** 이 기기에서 고를 수 있는 팔레트(설정 목록용). */
        val available: List<AppThemePalette> get() = entries.filter { it.isAvailable }

        fun fromPreferenceKey(key: String?): AppThemePalette =
            entries.firstOrNull { it.preferenceKey == key && it.isAvailable } ?: OCEAN
    }
}

object AppThemePreferences {
    private const val PREFERENCES_NAME = "app_settings"
    private const val KEY_APP_THEME = "app_theme"
    private const val KEY_NIGHT_MODE = "night_mode"

    fun selected(context: Context): AppThemePalette = AppThemePalette.fromPreferenceKey(
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_THEME, null)
    )

    fun select(context: Context, palette: AppThemePalette) {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_THEME, palette.preferenceKey)
            .apply()
    }

    /** AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM / MODE_NIGHT_NO / MODE_NIGHT_YES 중 하나. */
    fun nightMode(context: Context): Int =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

    fun setNightMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_NIGHT_MODE, mode)
            .apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }
}

fun Context.appColor(@ColorRes colorRes: Int): Int {
    val themeAttribute = when (colorRes) {
        R.color.forest -> R.attr.beardyAccent
        R.color.button_primary -> R.attr.beardyButtonPrimary
        R.color.button_on_primary -> R.attr.beardyOnButtonPrimary
        R.color.forest_light -> R.attr.beardyAccentContainer
        R.color.surface_alt -> R.attr.beardyBackground
        R.color.surface_card -> R.attr.beardySurface
        R.color.text_primary -> R.attr.beardyTextPrimary
        R.color.text_secondary -> R.attr.beardyTextSecondary
        R.color.danger -> R.attr.beardyDanger
        else -> return ContextCompat.getColor(this, colorRes)
    }
    return themeColor(themeAttribute)
}

private fun Context.themeColor(@AttrRes attribute: Int): Int {
    val value = TypedValue()
    check(theme.resolveAttribute(attribute, value, true)) {
        "Theme attribute 0x${attribute.toString(16)} is not defined"
    }
    return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
}
