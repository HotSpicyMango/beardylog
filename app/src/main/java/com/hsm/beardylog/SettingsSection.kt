package com.hsm.beardylog

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import com.google.android.material.card.MaterialCardView
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.Formatter
import android.util.TypedValue
import android.view.PixelCopy
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.noties.markwon.Markwon
import com.bumptech.glide.Glide
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.hsm.beardylog.databinding.DialogUpdateBinding
import com.hsm.beardylog.data.GitHubUpdateChecker
import com.hsm.beardylog.data.ProfileBackupManager
import com.hsm.beardylog.data.WeightChartPeriod
import com.hsm.beardylog.data.WeightChartPreferences
import com.hsm.beardylog.notification.NotificationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import java.net.HttpURLConnection
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * MainActivity의 "설정" 섹션(테마/홈/프로필 설정 + Google Drive 백업·복원 + 앱 업데이트 체크 + 앱 정보) 전용
 * 뷰 빌드와 상태를 담당한다. MainActivity가 소유하며, 화면 전환 같은 액티비티 공통 동작은 [activity]에 위임한다.
 */
internal class SettingsSection(private val activity: MainActivity) {

    private lateinit var profileBackupManager: ProfileBackupManager
    private var pendingDriveAction: DriveAction? = null
    private var driveActionInProgress = false
    private var driveBackupButton: MaterialButton? = null
    private var driveRestoreButton: MaterialButton? = null
    private var fileBackupButton: MaterialButton? = null
    private var fileRestoreButton: MaterialButton? = null
    private var driveBackupStatusText: TextView? = null
    private var driveEmptyStateHintText: TextView? = null
    private var themeTransitionInProgress = false

    private val gitHubUpdateChecker = GitHubUpdateChecker()
    /** 진행 중인 앱 내 APK 다운로드. 화면이 죽으면 lifecycleScope와 함께 취소된다. */
    private var apkDownloadJob: Job? = null
    /** 설치 권한 설정 화면으로 보낸 동안 미뤄 둔 작업(다운로드 시작 또는 설치). 돌아왔을 때([onResume])
     *  권한이 켜졌으면 바로 이어서 실행한다. */
    private var actionAwaitingInstallPermission: (() -> Unit)? = null
    /** 복원 확인 다이얼로그가 떠 있는 동안 백업 임시 파일과 ZipFile 핸들을 들고 있는 미리보기.
     *  다이얼로그로 결론이 나면 그 자리에서 닫지만, 화면이 죽어 다이얼로그가 사라지는 경로는
     *  어느 콜백도 타지 않으므로 여기에 붙잡아 두고 release에서 정리한다. */
    private var pendingRestorePreview: ProfileBackupManager.RestorePreview? = null
    private var restoreInProgress = false
    /** MainActivity.onDestroy에서 호출. */
    fun release() {
        // 복원 중에 닫으면 사진을 꺼내 쓰던 ZIP이 사라져 복원이 조용히 실패한다. 복원이 끝나면 아래 also 블록이 닫는다.
        if (!restoreInProgress) closePendingRestorePreview()
    }

    private fun closePendingRestorePreview() {
        pendingRestorePreview?.close()
        pendingRestorePreview = null
    }

    private enum class DriveAction {
        BACKUP,
        RESTORE
    }

    // ---- MainActivity가 호출하는 진입점 ----

    fun setup() {
        profileBackupManager = ProfileBackupManager(activity, activity.database)
    }

    /** MainActivity의 driveAuthorizationLauncher 콜백에서 위임 호출된다. registerForActivityResult는
     * ComponentActivity에서만 등록할 수 있어 런처 자체는 MainActivity에 남겨두고, 결과 처리만 이곳에서 한다. */
    fun handleDriveAuthorizationResult(result: ActivityResult) {
        val action = pendingDriveAction ?: return
        val data = result.data
        if (result.resultCode != android.app.Activity.RESULT_OK || data == null) {
            // 동의 화면이 오류(서명 불일치 등)로 닫혀도 RESULT_CANCELED로 온다. data에 상태가 있으면 실제 오류를 보여준다.
            val error = data?.let {
                runCatching { Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(it) }
                    .exceptionOrNull() as? ApiException
            }
            if (error != null && error.statusCode != CommonStatusCodes.CANCELED) {
                failDriveAction(error)
            } else {
                finishDriveAction("Google Drive 연결을 취소했어요")
            }
            return
        }
        try {
            val authorizationResult = Identity.getAuthorizationClient(activity)
                .getAuthorizationResultFromIntent(data)
            val accessToken = authorizationResult.accessToken
            if (accessToken == null) {
                failDriveAction(IllegalStateException("Google Drive 접근 토큰을 받지 못했어요"))
                return
            }
            runDriveAction(action, accessToken)
        } catch (error: ApiException) {
            failDriveAction(error)
        }
    }

    /** 설정 메뉴에서 들어가는 하위 화면. 좁은 화면에서는 null이면 메뉴 목록을 보여준다. */
    private enum class SettingsPage(val title: String, val summary: String, val iconRes: Int) {
        GENERAL("일반", "프로필 자동 선택, 홈 그래프 기간", R.drawable.ic_settings),
        THEME("테마", "화면 모드, 앱 테마색", R.drawable.ic_settings_theme),
        NOTIFICATION("알림", "일정, 식단, 부화 알림", R.drawable.ic_settings_notification),
        BACKUP("백업 및 복원", "Google Drive 백업과 복원", R.drawable.ic_settings_backup),
        APP_INFO("앱 정보", "업데이트, 문의, 버전", R.drawable.ic_settings_info)
    }

    private var openPage: SettingsPage? = null

    fun save(outState: Bundle) {
        openPage?.let { outState.putString(KEY_SETTINGS_PAGE, it.name) }
        outState.putInt(KEY_SETTINGS_MENU_SCROLL_Y, menuScrollY)
    }

    /** 테마 변경은 recreate()를 거치므로, 보던 하위 화면으로 돌아오려면 상태를 저장해 두어야 한다. */
    fun restore(savedInstanceState: Bundle?) {
        openPage = savedInstanceState?.getString(KEY_SETTINGS_PAGE)
            ?.let { name -> runCatching { SettingsPage.valueOf(name) }.getOrNull() }
        menuScrollY = savedInstanceState?.getInt(KEY_SETTINGS_MENU_SCROLL_Y, 0) ?: 0
    }

    fun leave() {
        openPage = null
        activity.settingsScrollY = 0
        menuScrollY = 0
    }

    /** 메뉴의 스크롤 위치. 넓은 화면은 왼쪽 메뉴 칸, 폰은 하위 화면을 열기 직전 메인 메뉴 위치(돌아올 때 그대로 보여 준다). */
    private var menuScrollY = 0

    /** 하위 화면에서 돌아갈 메인 메뉴를 떠나기 전 스크롤 위치 그대로 만든다. */
    private fun createMenuAtSavedScroll(): View {
        openPage = null
        activity.settingsScrollY = menuScrollY
        return createContentView()
    }

    /** 넓은 화면은 메뉴와 하위 화면이 함께 보이므로 뒤로가기로 닫을 하위 화면이 없다. */
    fun closeDetail(): Boolean {
        if (activity.isWide || openPage == null) return false
        val menu = backPreview
        val page = activity.currentTopContent
        if (menu == null || page == null) {
            activity.replaceTopContent(createMenuAtSavedScroll())
            return true
        }
        // 예측 뒤로가기 제스처를 끝까지 한 경우: 남은 이동을 마저 보여준 뒤, 뒤에 깔아 둔 메뉴를 그대로 본 화면으로 쓴다
        backPreview = null
        page.animate().translationX(page.width.toFloat()).setDuration(BACK_FINISH_DURATION_MS).setInterpolator(gestureSettleInterpolator()).start()
        menu.animate().translationX(0f).setDuration(BACK_FINISH_DURATION_MS).setInterpolator(gestureSettleInterpolator()).withEndAction {
            (menu.parent as? ViewGroup)?.removeView(menu)
            page.translationX = 0f
            // 애니메이션 사이에 다른 탭으로 옮겼거나 이미 닫혔으면 손대지 않는다
            if (activity.currentTopContent !== page || openPage == null) return@withEndAction
            openPage = null
            activity.settingsScrollY = (menu as? ScrollView)?.scrollY ?: 0
            activity.replaceTopContent(menu)
        }.start()
        return true
    }

    /** 예측 뒤로가기 제스처 동안 하위 화면 뒤에 깔아 두는 메뉴 화면. 제스처가 끝나거나 취소되면 null. */
    private var backPreview: View? = null

    fun onBackStarted() {
        if (activity.isWide || openPage == null || backPreview != null) return
        val page = activity.currentTopContent ?: return
        val host = activity.binding.blurTarget ?: return
        if (page.width == 0) return
        val savedPage = openPage
        val pageScrollY = activity.settingsScrollY
        val menu = createMenuAtSavedScroll()
        openPage = savedPage
        activity.settingsScrollY = pageScrollY
        // 메뉴가 하위 화면과 정확히 같은 자리에 오도록, 하위 화면의 위치를 host 기준 좌표로 옮겨 쓴다
        // 좌표 변환이 하위 화면 자신의 스크롤 양을 빼므로 미리 더해 둔다(접힌 채 열린 화면에서 메인이 위로 밀리던 원인)
        val bounds = Rect(page.scrollX, page.scrollY, page.scrollX + page.width, page.scrollY + page.height)
        host.offsetDescendantRectToMyCoords(page, bounds)
        host.addView(menu, 0, FrameLayout.LayoutParams(page.width, page.height).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        })
        backPreview = menu
        onBackProgressed(0f)
    }

    fun onBackProgressed(progress: Float) {
        val menu = backPreview ?: return
        val page = activity.currentTopContent ?: return
        val width = page.width.toFloat()
        page.translationX = width * progress
        menu.translationX = -width * BACK_PARALLAX * (1f - progress)
    }

    fun onBackCancelled() {
        val menu = backPreview ?: return
        backPreview = null
        val page = activity.currentTopContent
        val width = (page?.width ?: menu.width).toFloat()
        page?.animate()?.translationX(0f)?.setDuration(BACK_FINISH_DURATION_MS)?.setInterpolator(gestureSettleInterpolator())?.start()
        menu.animate().translationX(-width * BACK_PARALLAX).setDuration(BACK_FINISH_DURATION_MS).setInterpolator(gestureSettleInterpolator()).withEndAction {
            (menu.parent as? ViewGroup)?.removeView(menu)
        }.start()
    }

    private fun openSettingsPage(page: SettingsPage) {
        if (!activity.isWide) menuScrollY = activity.settingsScrollY
        openPage = page
        activity.settingsScrollY = 0
        activity.replaceTopContentSlidingIn(createContentView())
    }

    fun createContentView(): View {
        if (activity.isWide) return createWideContentView()
        val scrollView = settingsScrollView(activity.settingsScrollY) { activity.settingsScrollY = it }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            // One UI처럼 카드가 화면 끝에 가깝게(좌우 10dp) 붙고, 위쪽은 큰 제목 영역이 채운다
            setPadding(dp(10), 0, dp(10), dp(24))
        }
        scrollView.addView(content, ViewGroup.LayoutParams(match, wrap))
        val page = openPage
        if (page == null) {
            val bar = CollapsingBar("설정", showBack = false)
            content.addView(settingsHeader())
            content.addView(bar.view)
            content.addView(settingsMenuCard(selected = null))
            bindCollapsingHeader(scrollView, header = content.getChildAt(0), bar = bar)
        } else {
            scrollView.setTag(R.id.hides_bottom_bar, true)
            val bar = CollapsingBar(page.title)
            content.addPageContent(page, showBack = true, bar = bar)
            bindCollapsingHeader(scrollView, header = content.getChildAt(0), bar = bar)
        }
        return scrollView
    }

    /** 넓은 화면: 위에 고정된 헤더 줄, 아래 왼쪽 메뉴와 오른쪽 하위 화면이 각자 따로 스크롤된다. */
    private fun createWideContentView(): View {
        val page = openPage ?: SettingsPage.GENERAL
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(resColor(R.color.surface_alt))
            setTag(R.id.wide_two_pane, true)
            setPadding(dp(20), dp(20), dp(20), 0)
            // 두 헤더를 한 줄에 두어, 한쪽 설명이 두 줄로 넘어가도 아래 카드들의 윗선이 맞게 한다
            addView(LinearLayout(context).apply {
                addView(settingsHeader(), LinearLayout.LayoutParams(0, wrap, 1f))
                addView(settingsHeader(page.title, page.summary),
                    LinearLayout.LayoutParams(0, wrap, 1.4f).apply { leftMargin = dp(28) })
            })
            addView(LinearLayout(context).apply {
                addView(paneScroll(menuScrollY, { menuScrollY = it }) { addView(settingsMenuCard(selected = page)) },
                    LinearLayout.LayoutParams(0, match, 1f))
                // 두 칸의 위치를 각각 기억해, 메뉴를 고르거나 테마를 바꿔 다시 그려도 보던 곳에 머문다
                addView(paneScroll(activity.settingsScrollY, { activity.settingsScrollY = it }) { addPageContent(page, showBack = false, showHeader = false) },
                    LinearLayout.LayoutParams(0, match, 1.4f).apply { leftMargin = dp(28) })
            }, LinearLayout.LayoutParams(match, 0, 1f))
        }
    }

    private fun paneScroll(scrollY: Int, onScroll: (Int) -> Unit, content: LinearLayout.() -> Unit): ScrollView =
        settingsScrollView(scrollY, onScroll).apply {
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, dp(24))
                content()
            }, ViewGroup.LayoutParams(match, wrap))
        }

    /** 손을 뗀 순간을 알기 위한 ScrollView. setOnTouchListener는 restoreScrollY가 끝나며 지우므로 쓰지 않는다. */
    private class SettingsScrollView(context: Context) : ScrollView(context) {
        var onTouchEventSeen: ((android.view.MotionEvent) -> Unit)? = null
        override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
            onTouchEventSeen?.invoke(ev)
            return super.dispatchTouchEvent(ev)
        }
    }

    private fun settingsScrollView(scrollY: Int, onScroll: (Int) -> Unit): SettingsScrollView = SettingsScrollView(activity).apply {
        isFillViewport = true
        setBackgroundColor(resColor(R.color.surface_alt))
        setOnScrollChangeListener { _, _, y, _, _ -> onScroll(y) }
        restoreScrollY(scrollY)
    }

    private fun LinearLayout.addPageContent(
        page: SettingsPage,
        showBack: Boolean,
        showHeader: Boolean = true,
        bar: CollapsingBar? = null,
    ) {
        if (showHeader) addView(settingsHeader(page.title, if (showBack) null else page.summary))
        if (bar != null) addView(bar.view)
        when (page) {
            SettingsPage.GENERAL -> {
                addView(settingsSectionTitle("앱 동작", first = true))
                addView(profileSettingsCard())
                addView(settingsSectionTitle("홈 화면"))
                addView(homeSettingsCard())
            }
            SettingsPage.THEME -> addView(themeSettingsCard())
            SettingsPage.NOTIFICATION -> addView(notificationSettingsCard())
            SettingsPage.BACKUP -> {
                addView(backupSettingsCard())
                addView(fileBackupCard(), LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(12) })
            }
            SettingsPage.APP_INFO -> {
                addView(settingsSectionTitle("업데이트", first = true))
                addView(updateSettingsCard())
                addView(settingsSectionTitle("문의"))
                addView(feedbackCard())
                addView(settingsSectionTitle("앱 정보"))
                addView(appInfoCard())
            }
        }
    }

    private fun settingsMenuCard(selected: SettingsPage?): View = settingsCard(verticalPaddingDp = 6) {
        SettingsPage.entries.forEachIndexed { index, page ->
            // 구분선은 아이콘(40dp)+간격(16dp)만큼 들여 글자 시작선에 맞춘다
            if (index > 0) addAppInfoDivider(marginDp = 0, startInsetDp = 56 + if (activity.isWide) 12 else 0)
            addView(settingsMenuRow(page, page == selected))
        }
    }

    private fun settingsMenuRow(page: SettingsPage, selected: Boolean): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        // 넓은 화면은 선택 강조 배경이 글자에 붙지 않도록 좌우 여백을 준다
        val sidePadding = if (activity.isWide) dp(12) else 0
        setPadding(sidePadding, dp(8), sidePadding, dp(8))
        isClickable = true
        isFocusable = true
        if (selected) {
            background = GradientDrawable().apply { setColor(resColor(R.color.forest_light)) }
        } else {
            val selectableBackground = TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)) {
                setBackgroundResource(selectableBackground.resourceId)
            }
        }
        // One UI 설정 목록처럼 왼쪽에 둥근 아이콘을 두고, 오른쪽 화살표는 없앤다
        addView(ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(page.iconRes)
            imageTintList = ColorStateList.valueOf(resColor(R.color.forest))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                // 선택 행 배경이 forest_light라 아이콘 원은 카드색으로 바꿔 묻히지 않게 한다
                setColor(resColor(if (selected) R.color.surface_card else R.color.forest_light))
            }
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(16) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = page.title
                textSize = 17f
                typeface = if (selected) resources.pretendardBold() else resources.getFont(R.font.pretendard)
                setTextColor(resColor(if (selected) R.color.forest else R.color.text_primary))
            })
            addView(TextView(context).apply {
                text = page.summary
                textSize = 13f
                setTextColor(resColor(R.color.text_secondary))
                setPadding(0, dp(2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        if (selected) contentDescription = "${page.title}, ${page.summary}, 선택됨"
        setOnClickListener { view ->
            if (selected) return@setOnClickListener
            view.clickHaptic()
            openSettingsPage(page)
        }
    }

    private fun settingsHeader(
        title: String = "설정",
        subtitle: String? = "테마, 알림, 백업"
    ): View = if (activity.isWide) activity.largeHeader(title, subtitle.orEmpty(), expanded = false)
    else oneUiHeader(title, subtitle)

    /** One UI 펼친 제목: 화면 위쪽 약 1/4을 비우고 그 가운데에 큰 제목을 둔다. */
    private fun oneUiHeader(title: String, subtitle: String?): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = (resources.displayMetrics.heightPixels * 0.26f).toInt()
        addView(TextView(context).apply {
            text = title
            textSize = 34f
            gravity = Gravity.CENTER
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
        })
        subtitle?.let {
            addView(TextView(context).apply {
                text = it
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(resColor(R.color.text_secondary))
                setPadding(0, dp(8), 0, 0)
            })
        }
    }

    /**
     * One UI 하위 화면 위쪽 '<' 줄. 위로 스크롤하면 내용과 함께 올라가다 맨 위에 붙고 옆에 작은 제목이 나타난다.
     * 더 올리면 작은 제목은 사라지고, '<'에 동그란 배경이 깔리며 줄 뒤가 배경색으로 덮인다.
     */
    private inner class CollapsingBar(title: String, showBack: Boolean = true) {
        val circle = View(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(resColor(R.color.surface_card))
            }
            alpha = 0f
        }
        val smallTitle = TextView(activity).apply {
            text = title
            textSize = 19f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
            isSingleLine = true
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        /** 붙은 줄 뒤를 덮는 배경: 위는 화면 배경색, 아래 끝은 투명으로 흐려진다. */
        val scrim = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(resColor(R.color.surface_alt), resColor(R.color.surface_alt), Color.TRANSPARENT)
        ).apply { alpha = 0 }
        val view = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
            background = scrim
            // 뒤에 오는 카드보다 위에 그려지고 먼저 눌리도록 한다(그림자는 없앤다)
            translationZ = dp(1).toFloat()
            outlineProvider = null
            // 메인 화면은 돌아갈 곳이 없어 '<' 없이 작은 제목만 카드 글자 시작선에 둔다
            if (showBack) addView(FrameLayout(context).apply {
                addView(circle, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_back)
                    imageTintList = ColorStateList.valueOf(resColor(R.color.text_primary))
                    scaleType = ImageView.ScaleType.CENTER
                    contentDescription = "뒤로가기"
                    val borderless = TypedValue()
                    if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, borderless, true)) {
                        setBackgroundResource(borderless.resourceId)
                    }
                    setOnClickListener { view ->
                        view.clickHaptic()
                        // 시스템 뒤로가기처럼 메뉴를 먼저 뒤에 깔아, 목록이 왼쪽에서 따라 들어오며 닫히게 한다
                        onBackStarted()
                        closeDetail()
                    }
                }, FrameLayout.LayoutParams(dp(48), dp(48)))
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            minimumHeight = dp(48)
            addView(smallTitle, LinearLayout.LayoutParams(0, wrap, 1f).apply {
                leftMargin = dp(if (showBack) 2 else CARD_SIDE_PADDING_DP)
            })
        }
    }

    /**
     * One UI 펼친 제목 스크롤: 큰 제목은 내용보다 천천히 올라가며 흐려지고, '<' 줄은 맨 위에 닿으면 붙는다.
     * 펼침과 접힘 사이에서 손을 떼면 가까운 쪽으로 붙는다. 메인·하위 화면 모두 펼친 채 열리고,
     * 내용이 짧아도 제목 높이만큼 당겨 펼칠 수 있다.
     */
    private fun bindCollapsingHeader(scroll: SettingsScrollView, header: View, bar: CollapsingBar) {
        val bigTitle = header
        val content = header.parent as LinearLayout
        val fadeDistance = dp(24).toFloat()
        fun collapseDistance() = bar.view.top
        fun update() {
            val h = collapseDistance().takeIf { it > 0 } ?: return
            val y = scroll.scrollY
            bigTitle.alpha = 1f - (y / (h * 0.6f)).coerceIn(0f, 1f)
            bigTitle.translationY = y * 0.5f
            val extra = (y - h).coerceAtLeast(0)
            bar.view.translationY = extra.toFloat()
            val collapsed = ((y - h * 0.5f) / (h * 0.5f)).coerceIn(0f, 1f)
            val under = (extra / fadeDistance).coerceIn(0f, 1f)
            bar.smallTitle.alpha = collapsed * (1f - under)
            bar.circle.alpha = under
            bar.scrim.alpha = (under * 255).toInt()
        }
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            // 뒤로가기 제스처 중 뒤에 깔린 메인 화면이 하위 화면의 위치를 덮어쓰지 않게, 보이는 화면만 기억한다
            if (activity.currentTopContent === scroll) activity.settingsScrollY = y
            update()
        }
        fun ensureRoom(): Boolean {
            // 내용이 짧아도 접힌 채로 있다가 당겨 펼칠 수 있게, 제목 높이만큼만 여유를 둔다
            val h = collapseDistance()
            if (h <= 0 || scroll.height <= 0) return false
            val target = scroll.height + h
            if (content.minimumHeight != target) content.minimumHeight = target
            return content.height >= target
        }
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            ensureRoom()
            update()
        }
        // 메인·하위 화면 모두 큰 제목이 펼쳐진 채로 연다. 저장된 위치로 다시 그리는 경우(테마 변경 등)는 restoreScrollY가 맡는다
        // 손을 뗀 뒤 스크롤(관성 포함)이 멈추면, 반쯤 접힌 상태를 가까운 쪽으로 붙인다
        var lastY = -1
        val settle = object : Runnable {
            override fun run() {
                val y = scroll.scrollY
                if (y != lastY) {
                    lastY = y
                    scroll.postDelayed(this, SNAP_CHECK_MS)
                    return
                }
                val maxY = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                val h = collapseDistance().coerceAtMost(maxY)
                if (y in 1 until h) scroll.smoothScrollTo(0, if (y < h / 2) 0 else h)
            }
        }
        scroll.onTouchEventSeen = { event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> scroll.removeCallbacks(settle)
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    lastY = -1
                    scroll.removeCallbacks(settle)
                    scroll.postDelayed(settle, SNAP_CHECK_MS)
                }
            }
        }
    }

    /** One UI 소제목: 작고 흐린 글씨를 카드 안 글자 시작선에 맞춘다. first: 헤더 바로 아래 첫 묶음은 위 여백을 줄인다. */
    private fun settingsSectionTitle(title: String, first: Boolean = false): View = TextView(activity).apply {
        text = title
        textSize = 14f
        typeface = resources.pretendardBold()
        setTextColor(resColor(R.color.text_secondary))
        setPadding(dp(CARD_SIDE_PADDING_DP), dp(if (first) 4 else 22), dp(CARD_SIDE_PADDING_DP), dp(8))
    }

    private fun themeSettingsCard(): View = settingsCard(verticalPaddingDp = 12) {
        addView(TextView(context).apply {
            text = "화면 모드"
            textSize = 17f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
        })
        addView(displayModeToggle(), LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(8)
            bottomMargin = dp(18)
        })
        addView(TextView(context).apply {
            text = "앱 테마색"
            textSize = 17f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
        })
        addView(TextView(context).apply {
            text = "앱 전체에 쓰이는 색"
            textSize = 13f
            setTextColor(resColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(8))
        })

        val selectedPalette = AppThemePreferences.selected(context)
        AppThemePalette.entries.forEachIndexed { index, palette ->
            if (index > 0) addView(themeOptionDivider())
            addView(themeOptionRow(palette, palette == selectedPalette))
        }
    }

    private fun displayModeToggle(): View {
        val modes = listOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM to "시스템",
            AppCompatDelegate.MODE_NIGHT_NO to "라이트",
            AppCompatDelegate.MODE_NIGHT_YES to "다크",
        )
        val currentMode = AppThemePreferences.nightMode(activity)
        val buttons = modes.map { (mode, label) ->
            MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = mode == currentMode
                // 묶음의 바깥 모서리는 각 버튼 모양을 따른다. 높이의 절반으로 둬서 양 끝이 반원인 알약 모양으로 만든다
                // (카드 반경 26dp를 그대로 주면 높이 절반을 넘어 테두리가 깨진다)
                shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                    .setAllCornerSizes(com.google.android.material.shape.RelativeCornerSize(0.5f))
                    .build()
            }
        }
        return MaterialButtonToggleGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            buttons.forEach { addView(it, LinearLayout.LayoutParams(0, wrap, 1f)) }
            addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked || themeTransitionInProgress) return@addOnButtonCheckedListener
                val picked = buttons.indexOfFirst { it.id == checkedId }.takeIf { it >= 0 } ?: return@addOnButtonCheckedListener
                val mode = modes[picked].first
                beginThemeTransition {
                    val nightNow = activity.resources.configuration.isNight()
                    val nightNext = when (mode) {
                        AppCompatDelegate.MODE_NIGHT_YES -> true
                        AppCompatDelegate.MODE_NIGHT_NO -> false
                        else -> Resources.getSystem().configuration.isNight()
                    }
                    AppThemePreferences.setNightMode(activity, mode)
                    // setDefaultNightMode는 실제 명암(uiMode)이 바뀔 때만 스스로 recreate()한다. 그때 또 부르면 두 번 다시 만들어져
                    // 크로스페이드가 끊기고, 명암이 그대로면(예: 시스템 다크 → 다크) recreate가 없어 진행 플래그·비트맵이 남으므로 그 경우만 직접 부른다.
                    if (nightNow == nightNext) activity.recreate()
                }
            }
        }
    }

    private fun themeOptionRow(palette: AppThemePalette, selected: Boolean): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            isClickable = true
            isFocusable = true
            contentDescription = buildString {
                append("앱 테마색, ${palette.displayName}, ${palette.description}")
                if (selected) append(", 선택됨")
            }

            val selectableBackground = TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)) {
                setBackgroundResource(selectableBackground.resourceId)
            }

            addView(View(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(context, palette.previewColorRes))
                    setStroke(
                        dp(if (selected) 3 else 1),
                        resColor(if (selected) R.color.text_primary else R.color.surface_card)
                    )
                }
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(12) })

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = palette.displayName
                    textSize = 17f
                    typeface = if (selected) resources.pretendardBold() else resources.getFont(R.font.pretendard)
                    setTextColor(resColor(R.color.text_primary))
                })
                addView(TextView(context).apply {
                    text = palette.description
                    textSize = 12f
                    setTextColor(resColor(R.color.text_secondary))
                    setPadding(0, dp(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, wrap, 1f))

            addView(TextView(context).apply {
                text = if (selected) "✓" else ""
                textSize = 20f
                gravity = Gravity.CENTER
                typeface = resources.pretendardBold()
                setTextColor(resColor(R.color.forest))
            }, LinearLayout.LayoutParams(dp(32), dp(40)))

            setOnClickListener { view ->
                if (selected || themeTransitionInProgress) return@setOnClickListener
                view.selectionHaptic()
                beginThemeTransition {
                    AppThemePreferences.select(context, palette)
                    activity.recreate()
                }
            }
        }

    /** 테마색 전환과 화면 모드(라이트/다크/시스템) 전환 둘 다, 리크리에이트 직전 화면을 찍어뒀다가
     *  [showPendingThemeTransition]에서 새 테마 위로 페이드아웃시키는 데 쓴다. 캡처가 끝난 뒤 [applyTheme]으로 테마를 바꾼다. */
    private fun beginThemeTransition(applyTheme: () -> Unit) {
        activity.settingsScrollY = (activity.currentTopContent as? ScrollView)?.scrollY ?: activity.settingsScrollY
        themeTransitionInProgress = true
        pendingThemeTransitionBitmap?.recycle()
        pendingThemeTransitionBitmap = null
        val window = activity.window
        val decorView = window.decorView
        if (decorView.width <= 0 || decorView.height <= 0) {
            applyTheme()
            return
        }
        val bitmap = try {
            Bitmap.createBitmap(decorView.width, decorView.height, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            applyTheme()
            return
        }
        // decorView.draw()는 하단바 BlurView의 블러·그림자를 화면과 다르게 그려, 페이드 중 하단바가 번쩍인다.
        // PixelCopy는 실제로 화면에 나간 픽셀을 그대로 복사한다.
        PixelCopy.request(window, bitmap, { result ->
            if (activity.isFinishing || activity.isDestroyed) {
                bitmap.recycle()
                return@request
            }
            if (result == PixelCopy.SUCCESS) pendingThemeTransitionBitmap = bitmap else bitmap.recycle()
            applyTheme()
        }, Handler(Looper.getMainLooper()))
    }

    fun showPendingThemeTransition() {
        val bitmap = pendingThemeTransitionBitmap ?: return
        pendingThemeTransitionBitmap = null
        val decorView = activity.window.decorView as? ViewGroup ?: run {
            bitmap.recycle()
            return
        }
        val overlay = ImageView(activity).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        decorView.addView(overlay, ViewGroup.LayoutParams(match, match))
        // 새 화면의 첫 프레임이 그려진 뒤에 시작한다. 바로 시작하면 무거운 onCreate 동안 앞쪽 프레임이 건너뛰어져 뚝 끊겨 보인다.
        overlay.doOnPreDraw { overlay.post {
            overlay.animate()
                .alpha(0f)
                .setDuration(THEME_TRANSITION_DURATION_MS)
                // 처음과 끝을 모두 천천히 해 이전 화면이 갑자기 빠지거나 끝에서 툭 사라지지 않게 한다
                .setInterpolator(PathInterpolator(0.4f, 0f, 0.2f, 1f))
                .withLayer()
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        decorView.removeView(overlay)
                        bitmap.recycle()
                    }
                })
                .start()
        } }
    }

    private fun Configuration.isNight() =
        uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun themeOptionDivider(): View = View(activity).apply {
        tag = CARD_DIVIDER_TAG
        setBackgroundColor(resColor(R.color.forest_light))
        layoutParams = LinearLayout.LayoutParams(match, dp(1)).apply { leftMargin = dp(40) }
    }

    private fun homeSettingsCard(): View = settingsCard(verticalPaddingDp = 0) {
        val selectedPeriodText = TextView(context).apply {
            textSize = 14f
            gravity = Gravity.END
            setTextColor(resColor(R.color.forest))
            text = "${WeightChartPreferences.homePeriod(context).displayName}  ›"
        }
        addView(settingRow(
            title = "홈 무게 그래프 기간",
            subtitle = "전체 기록은 무게 상세 화면에서 볼 수 있어요",
            trailing = selectedPeriodText
        ).apply {
            isClickable = true
            isFocusable = true
            contentDescription = "홈 무게 그래프 기간, ${WeightChartPreferences.homePeriod(context).displayName}"
            setOnClickListener { view ->
                view.clickHaptic()
                showHomeWeightPeriodDialog(selectedPeriodText, this)
            }
        })
    }

    private fun showHomeWeightPeriodDialog(valueText: TextView, settingView: View) {
        val periods = arrayOf(
            WeightChartPeriod.ONE_WEEK,
            WeightChartPeriod.ONE_MONTH,
            WeightChartPeriod.THREE_MONTHS
        )
        val currentPeriod = WeightChartPreferences.homePeriod(activity)
        MaterialAlertDialogBuilder(activity)
            .setTitle("홈 무게 그래프 기간")
            .setSingleChoiceItems(
                periods.map(WeightChartPeriod::displayName).toTypedArray(),
                periods.indexOf(currentPeriod).coerceAtLeast(0)
            ) { dialog, index ->
                val selectedPeriod = periods[index]
                WeightChartPreferences.setHomePeriod(activity, selectedPeriod)
                valueText.text = "${selectedPeriod.displayName}  ›"
                settingView.contentDescription = "홈 무게 그래프 기간, ${selectedPeriod.displayName}"
                activity.binding.weightPeriodLabel.text = selectedPeriod.displayName
                activity.selectedReptileId?.let(activity::loadWeightHistory)
                activity.showBriefToast("홈 그래프를 ${selectedPeriod.displayName}로 표시합니다")
                dialog.dismiss()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun profileSettingsCard(): View = settingsCard(verticalPaddingDp = 0) {
        addView(settingRow(
            title = "마지막에 본 프로필로 시작",
            subtitle = "앱을 열면 지난번에 보던 개체가 선택돼요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = activity.isAutoSelectLastProfileEnabled()
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    activity.appSettings.autoSelectLastProfile = checked
                    if (checked) {
                        activity.restoreLastSelectedProfile()
                    } else {
                        activity.selectedReptileId = null
                        activity.renderProfiles()
                        activity.renderDashboard()
                    }
                    activity.showBriefToast(if (checked) "마지막 프로필 자동 표시를 켰어요" else "마지막 프로필 자동 표시를 껐어요")
                }
            }
        ))
    }

    private val notificationSettings: NotificationSettings
        get() = activity.notificationSettings

    private fun notificationSettingsCard(): View = settingsCard(verticalPaddingDp = 0) {
        addView(settingRow(
            title = "오늘의 일정 알림",
            subtitle = "달력에 적어 둔 오늘 일정을 하루 한 번 알려줘요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = notificationSettings.dailyScheduleEnabled
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    notificationSettings.dailyScheduleEnabled = checked
                    activity.showBriefToast(if (checked) "일정 알림을 켰어요" else "일정 알림을 껐어요")
                }
            }
        ))
        addAppInfoDivider(marginDp = 0)
        addView(settingRow(
            title = "오늘의 식단 알림",
            subtitle = "개체마다 오늘 먹일 식단을 알려줘요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = notificationSettings.dailyDietEnabled
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    notificationSettings.dailyDietEnabled = checked
                    activity.showBriefToast(if (checked) "식단 알림을 켰어요" else "식단 알림을 껐어요")
                }
            }
        ))
        addAppInfoDivider(marginDp = 0)
        addView(settingRow(
            title = "부화 임박 알림",
            subtitle = "알 부화 예정일이 가까워지면 알려줘요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = notificationSettings.breedingHatchDueEnabled
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    notificationSettings.breedingHatchDueEnabled = checked
                    activity.showBriefToast(if (checked) "부화 임박 알림을 켰어요" else "부화 임박 알림을 껐어요")
                }
            }
        ))
    }

    private fun backupSettingsCard(): View = settingsCard {
        addView(TextView(context).apply {
            text = "Google Drive"
            textSize = 17f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
        })
        addView(TextView(context).apply {
            text = "프로필, 사진, 무게, 관리 기록을 드라이브에 저장해요. " +
                "최근 ${ProfileBackupManager.MAX_BACKUPS}개까지 남고, 드라이브 파일 목록에는 보이지 않아요"
            textSize = 13f
            setTextColor(resColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        })
        driveBackupStatusText = TextView(context).apply {
            text = lastDriveBackupStatus()
            textSize = 12f
            setTextColor(resColor(R.color.forest))
            setPadding(0, dp(8), 0, dp(12))
        }
        addView(driveBackupStatusText)
        addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(match, dp(4))
        })
        addView(settingRow(
            title = "백업 알림",
            subtitle = "마지막 백업 후 한참 지나면 알려줘요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = notificationSettings.driveBackupOverdueEnabled
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    notificationSettings.driveBackupOverdueEnabled = checked
                    activity.showBriefToast(if (checked) "백업 경과 알림을 켰어요" else "백업 경과 알림을 껐어요")
                }
            }
        ))
        addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(match, dp(8))
        })
        driveEmptyStateHintText = TextView(context).apply {
            text = "앱을 다시 설치했다면 백업 말고 복원부터 해 주세요"
            textSize = 13f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.forest))
            setPadding(0, 0, 0, dp(12))
            visibility = if (activity.allReptiles.isEmpty()) View.VISIBLE else View.GONE
        }
        addView(driveEmptyStateHintText)

        driveBackupButton = MaterialButton(context).apply {
            text = "Google Drive에 백업"
            setTextColor(resColor(R.color.button_on_primary))
            backgroundTintList = ColorStateList.valueOf(resColor(R.color.button_primary))
            isEnabled = !driveActionInProgress && activity.allReptiles.isNotEmpty()
            setOnClickListener { view ->
                view.clickHaptic()
                requestDriveAuthorization(DriveAction.BACKUP)
            }
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            layoutParams = LinearLayout.LayoutParams(match, wrap)
        }
        addView(driveBackupButton)
        addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(match, dp(8))
        })
        driveRestoreButton = MaterialButton(context).apply {
            text = "Google Drive에서 복원"
            setTextColor(resColor(R.color.forest))
            backgroundTintList = ColorStateList.valueOf(resColor(R.color.forest_light))
            isEnabled = !driveActionInProgress
            setOnClickListener { view ->
                view.clickHaptic()
                requestDriveAuthorization(DriveAction.RESTORE)
            }
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            layoutParams = LinearLayout.LayoutParams(match, wrap)
        }
        addView(driveRestoreButton)
        updateDriveActionAvailability()
    }

    private fun fileBackupCard(): View = settingsCard {
        addView(TextView(context).apply {
            text = "파일로 백업·복원"
            textSize = 17f
            typeface = resources.pretendardBold()
            setTextColor(resColor(R.color.text_primary))
        })
        addView(TextView(context).apply {
            text = "모든 기록과 사진을 ZIP 파일로 저장하고 불러와요. " +
                "iPhone 앱에서 만든 백업 파일도 불러올 수 있고, 여기서 저장한 파일도 iPhone 앱에서 열려요"
            textSize = 13f
            setTextColor(resColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(12))
        })
        fileBackupButton = MaterialButton(context).apply {
            text = "ZIP 파일로 저장"
            setTextColor(resColor(R.color.forest))
            backgroundTintList = ColorStateList.valueOf(resColor(R.color.forest_light))
            setOnClickListener { view ->
                view.clickHaptic()
                runCatching { activity.backupFileLauncher.launch("BeardyLog_${LocalDate.now()}.zip") }
                    .onFailure { activity.showBriefToast("파일을 저장할 화면을 열지 못했어요") }
            }
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            layoutParams = LinearLayout.LayoutParams(match, wrap)
        }
        addView(fileBackupButton)
        fileRestoreButton = MaterialButton(context).apply {
            text = "ZIP 파일에서 복원"
            setTextColor(resColor(R.color.forest))
            backgroundTintList = ColorStateList.valueOf(resColor(R.color.forest_light))
            setOnClickListener { view ->
                view.clickHaptic()
                // 메신저 등으로 받은 ZIP은 종류가 다르게 표시되기도 한다
                val types = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                runCatching { activity.restoreFileLauncher.launch(types) }
                    .onFailure { activity.showBriefToast("파일을 고를 화면을 열지 못했어요") }
            }
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            layoutParams = LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(8) }
        }
        addView(fileRestoreButton)
        updateDriveActionAvailability()
    }

    /** MainActivity의 restoreFileLauncher 콜백에서 위임 호출된다. */
    fun openBackupFile(source: Uri) {
        if (driveActionInProgress) return
        setDriveActionInProgress(true)
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { profileBackupManager.openFile(source) }
            }.onSuccess { preview ->
                setDriveActionInProgress(false)
                showRestoreConfirmation(preview)
            }.onFailure(::failDriveAction)
        }
    }

    /** MainActivity의 backupFileLauncher 콜백에서 위임 호출된다. */
    fun saveBackupFile(target: Uri) {
        setDriveActionInProgress(true)
        fileBackupButton?.text = "저장 중…"
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { profileBackupManager.exportTo(target) }
            }.onSuccess { result ->
                fileBackupButton?.confirmHaptic()
                activity.showBriefToast("프로필 ${result.profileCount}개를 ZIP 파일로 저장했어요${photoCountMessage(result)}")
            }.onFailure { error ->
                if (error is CancellationException) return@launch
                fileBackupButton?.rejectHaptic()
                activity.showBriefToast(
                    (error as? ProfileBackupManager.NoProfilesToBackupException)?.message ?: "ZIP 파일을 저장하지 못했어요"
                )
            }
            fileBackupButton?.text = "ZIP 파일로 저장"
            setDriveActionInProgress(false)
        }
    }

    private fun photoCountMessage(result: ProfileBackupManager.BackupResult): String = when {
        result.skippedPhotoCount > 0 -> ", 사진 ${result.skippedPhotoCount}개 제외"
        result.photoCount > 0 -> ", 사진 ${result.photoCount}개"
        else -> ""
    }

    private fun requestDriveAuthorization(action: DriveAction) {
        if (driveActionInProgress) return
        if (action == DriveAction.BACKUP && activity.allReptiles.isEmpty()) {
            val message = "백업할 프로필이 없어요. 앱을 다시 설치했다면 복원부터 해 주세요"
            driveBackupStatusText?.text = message
            driveBackupButton?.rejectHaptic()
            activity.showBriefToast(message)
            return
        }
        pendingDriveAction = action
        setDriveActionInProgress(true)
        driveBackupStatusText?.text = "Google 계정 확인 중…"

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
            .build()
        Identity.getAuthorizationClient(activity)
            .authorize(request)
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pendingIntent = result.pendingIntent
                    if (pendingIntent == null) {
                        failDriveAction(IllegalStateException("Google 계정 선택 화면을 열지 못했어요"))
                    } else {
                        activity.driveAuthorizationLauncher.launch(
                            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                        )
                    }
                } else {
                    val accessToken = result.accessToken
                    if (accessToken == null) {
                        failDriveAction(IllegalStateException("Google Drive 접근 토큰을 받지 못했어요"))
                    } else {
                        runDriveAction(action, accessToken)
                    }
                }
            }
            .addOnFailureListener(::failDriveAction)
    }

    private fun runDriveAction(action: DriveAction, accessToken: String) {
        when (action) {
            DriveAction.BACKUP -> uploadProfileBackup(accessToken)
            DriveAction.RESTORE -> loadRestoreChoices(accessToken)
        }
    }

    private fun uploadProfileBackup(accessToken: String) {
        driveBackupStatusText?.text = "드라이브에 있는 백업 확인 중…"
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { profileBackupManager.listBackups(accessToken) }
            }.onSuccess { backups ->
                if (backups.size >= ProfileBackupManager.MAX_BACKUPS) {
                    // 다이얼로그가 떠 있는 동안은 진행 중 상태를 풀어서, 사용자가 취소해도 버튼이 계속 잠겨 있지 않게 한다.
                    pendingDriveAction = null
                    setDriveActionInProgress(false)
                    showOverwriteBackupConfirmation(accessToken, oldest = backups.last())
                } else {
                    performBackupUpload(accessToken)
                }
            }.onFailure(::failDriveAction)
        }
    }

    private fun showOverwriteBackupConfirmation(accessToken: String, oldest: ProfileBackupManager.RemoteBackup) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("가장 오래된 백업 삭제")
            .setMessage(
                "백업은 ${ProfileBackupManager.MAX_BACKUPS}개까지만 남아요. " +
                    "지금 백업하면 가장 오래된 백업(${formatBackupTime(oldest.modifiedAt)})이 지워지고, 되돌릴 수 없어요."
            )
            .setNegativeButton("취소") { _, _ -> cancelBackupOverwrite() }
            .setPositiveButton("백업") { _, _ -> performBackupUpload(accessToken) }
            .setOnCancelListener { cancelBackupOverwrite() }
            .show()
    }

    private fun cancelBackupOverwrite() {
        pendingDriveAction = null
        setDriveActionInProgress(false)
        driveBackupStatusText?.text = "백업 취소됨"
    }

    private fun performBackupUpload(accessToken: String) {
        setDriveActionInProgress(true)
        driveBackupStatusText?.text = "백업 중…"
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    // 화면이 다시 만들어져 코루틴이 취소돼도 업로드는 끝나므로, 성공 기록은 여기서 남긴다.
                    profileBackupManager.upload(accessToken).also { activity.appSettings.lastDriveBackupAt = it.createdAt }
                }
            }.onSuccess { result ->
                driveBackupStatusText?.text = "마지막 백업: ${formatBackupTime(result.createdAt)}"
                driveBackupButton?.confirmHaptic()
                activity.showBriefToast("프로필 ${result.profileCount}개를 백업했어요${photoCountMessage(result)}")
                finishDriveAction()
            }.onFailure(::failDriveAction)
        }
    }

    private fun loadRestoreChoices(accessToken: String) {
        driveBackupStatusText?.text = "백업 목록 불러오는 중…"
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { profileBackupManager.listBackups(accessToken) }
            }.onSuccess { backups ->
                when (backups.size) {
                    0 -> failDriveAction(ProfileBackupManager.NoBackupFoundException())
                    1 -> loadRestorePreview(accessToken, backups.single())
                    else -> {
                        // 선택 창이 떠 있는 동안은 진행 중 상태를 풀어 둔다(취소해도 버튼이 잠기지 않게).
                        pendingDriveAction = null
                        setDriveActionInProgress(false)
                        showRestoreChooser(accessToken, backups)
                    }
                }
            }.onFailure(::failDriveAction)
        }
    }

    private fun showRestoreChooser(accessToken: String, backups: List<ProfileBackupManager.RemoteBackup>) {
        // 같은 분에 두 번 백업하면 시각이 똑같이 보이므로, 그때만 초까지 표시한다.
        val minuteLabels = backups.map { formatBackupTime(it.modifiedAt) }
        val showSeconds = minuteLabels.toSet().size != minuteLabels.size
        val labels = backups.mapIndexed { index, backup ->
            buildString {
                append(if (showSeconds) formatBackupTime(backup.modifiedAt, withSeconds = true) else minuteLabels[index])
                if (index == 0) append(" (최신)")
                backup.sizeBytes?.let { append(" · ${formatBackupSize(it)}") }
            }
        }.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle("복원할 백업 선택")
            .setItems(labels) { _, which -> loadRestorePreview(accessToken, backups[which]) }
            .setNegativeButton("취소") { _, _ -> cancelRestorePreview() }
            .setOnCancelListener { cancelRestorePreview() }
            .show()
    }

    private fun formatBackupSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format(Locale.KOREA, "%.1fMB", bytes / (1024.0 * 1024))
        else -> "${(bytes / 1024).coerceAtLeast(1)}KB"
    }

    private fun loadRestorePreview(accessToken: String, backup: ProfileBackupManager.RemoteBackup) {
        setDriveActionInProgress(true)
        driveBackupStatusText?.text = "백업 내려받는 중…"
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { profileBackupManager.download(accessToken, backup) }
            }.onSuccess { preview ->
                pendingDriveAction = null
                setDriveActionInProgress(false)
                driveBackupStatusText?.text = "백업을 찾았어요"
                showRestoreConfirmation(preview)
            }.onFailure(::failDriveAction)
        }
    }

    private fun showRestoreConfirmation(preview: ProfileBackupManager.RestorePreview) {
        pendingRestorePreview = preview
        MaterialAlertDialogBuilder(activity)
            .setTitle("백업 복원")
            .setMessage(
                "백업 일시: ${formatBackupTime(preview.createdAt)}\n" +
                    "프로필: ${preview.profileCount}개\n" +
                    "사진: ${preview.photoCount}개\n" +
                    "브리딩 기록: ${preview.breedingPairCount}쌍\n" +
                    "캘린더 기록: ${preview.calendarDatesCount}일\n\n" +
                    "지금 앱에 있는 프로필과 기록, 달력 기록이 모두 이 백업으로 바뀌어요. 계속할까요?"
            )
            .setNegativeButton("취소") { _, _ -> cancelRestorePreview() }
            .setPositiveButton("복원") { _, _ -> restoreProfileBackup(preview) }
            .setOnCancelListener { cancelRestorePreview() }
            .show()
    }

    /** 백업 파일은 임시 파일로 받아 두고 사진을 복원 시점에 꺼내 쓰므로, 취소했으면 여기서 정리해야 한다. */
    private fun cancelRestorePreview() {
        closePendingRestorePreview()
        pendingDriveAction = null
        setDriveActionInProgress(false)
        driveBackupStatusText?.text = "복원 취소됨"
    }

    private fun restoreProfileBackup(preview: ProfileBackupManager.RestorePreview) {
        restoreInProgress = true
        setDriveActionInProgress(true)
        driveBackupStatusText?.text = "복원 중…"
        activity.lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    profileBackupManager.restore(preview).also {
                        // 복원은 모든 사진 경로를 새 파일명으로 갈아치우므로 기존 썸네일 캐시는 전부 무효다.
                        // 그대로 두면 무효한 캐시가 Glide 상한(기본 250MB)까지 남는다.
                        runCatching { Glide.get(activity).clearDiskCache() }
                    }
                }
            }.also {
                restoreInProgress = false
                closePendingRestorePreview()
            }.onSuccess { result ->
                activity.selectedReptileId = null
                activity.appSettings.lastSelectedProfileId = null
                driveBackupStatusText?.text = "마지막 복원: ${formatBackupTime(System.currentTimeMillis())}"
                driveRestoreButton?.confirmHaptic()
                activity.showBriefToast("프로필 ${result.profileCount}개를 복원했어요${photoCountMessage(result)}")
                finishDriveAction()
            }.onFailure(::failDriveAction)
        }
    }

    private fun setDriveActionInProgress(inProgress: Boolean) {
        driveActionInProgress = inProgress
        updateDriveActionAvailability()
    }

    fun updateDriveActionAvailability() {
        val canBackup = !driveActionInProgress && activity.allReptiles.isNotEmpty()
        driveBackupButton?.apply {
            isEnabled = canBackup
            isClickable = canBackup
            alpha = if (canBackup) 1f else DISABLED_BUTTON_ALPHA
            text = if (activity.allReptiles.isEmpty()) "백업할 프로필이 없어요" else "Google Drive에 백업"
        }
        fileBackupButton?.apply {
            isEnabled = canBackup
            isClickable = canBackup
            alpha = if (canBackup) 1f else DISABLED_BUTTON_ALPHA
        }
        val canRestore = !driveActionInProgress
        listOfNotNull(driveRestoreButton, fileRestoreButton).forEach {
            it.isEnabled = canRestore
            it.isClickable = canRestore
            it.alpha = if (canRestore) 1f else DISABLED_BUTTON_ALPHA
        }
        driveEmptyStateHintText?.visibility = if (activity.allReptiles.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun finishDriveAction(status: String? = null) {
        pendingDriveAction = null
        setDriveActionInProgress(false)
        status?.let {
            driveBackupStatusText?.text = it
            activity.showBriefToast(it)
        }
    }

    private fun failDriveAction(error: Throwable) {
        // 화면 회전 등으로 액티비티가 다시 만들어지면 코루틴이 취소된다. runCatching이 그 취소까지 잡아서
        // "StandaloneCoroutine was cancelled" 같은 실패 토스트가 뜨지 않도록 무시한다.
        if (error is CancellationException) return
        val message = when (error) {
            is ProfileBackupManager.NoBackupFoundException -> error.message.orEmpty()
            is ProfileBackupManager.NoProfilesToBackupException -> error.message.orEmpty()
            is ProfileBackupManager.InvalidBackupException -> error.message.orEmpty()
            is ProfileBackupManager.DriveBackupException -> error.message.orEmpty()
            is ApiException -> driveAuthorizationFailureMessage(error)
            is IOException -> "파일을 읽거나 저장하지 못했어요. 폰의 저장공간을 확인하고 다시 시도해 주세요"
            else -> error.message?.takeIf { it.isNotBlank() } ?: "백업 작업에 실패했어요"
        }
        driveBackupButton?.rejectHaptic()
        driveBackupStatusText?.text = message
        finishDriveAction()
        activity.showBriefToast(message)
    }

    private fun driveAuthorizationFailureMessage(error: ApiException): String =
        if (error.statusCode == GOOGLE_DEVELOPER_ERROR_STATUS_CODE) {
            "Google Drive 로그인 설정이 현재 앱 서명과 맞지 않아요 (${error.statusCode})"
        } else {
            "Google 계정 연결에 실패했어요 (${error.statusCode})"
        }

    private fun lastDriveBackupStatus(): String {
        val savedAt = activity.appSettings.lastDriveBackupAt
        return if (savedAt != null) {
            "마지막 백업: ${formatBackupTime(savedAt)}"
        } else {
            "이 기기에서 백업한 적 없음"
        }
    }

    private fun formatBackupTime(epochMillis: Long, withSeconds: Boolean = false): String =
        Instant.ofEpochMilli(epochMillis)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(if (withSeconds) "yyyy년 M월 d일 HH:mm:ss" else "yyyy년 M월 d일 HH:mm"))

    private fun updateSettingsCard(): View = settingsCard(verticalPaddingDp = 0) {
        addView(settingRow(
            title = "앱 시작 시 업데이트 확인",
            subtitle = "새 버전이 나오면 알려줘요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = activity.isUpdateCheckEnabled()
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    activity.appSettings.checkUpdatesOnStart = checked
                    activity.showBriefToast(if (checked) "자동 업데이트 확인을 켰어요" else "자동 업데이트 확인을 껐어요")
                }
            }
        ))
        addAppInfoDivider(marginDp = 0)
        addView(settingRow(
            title = "베타 업데이트 받기",
            subtitle = "아직 테스트 중인 버전도 받아요",
            trailing = MaterialSwitch(context).apply {
                applyThemeColors()
                isChecked = activity.appSettings.updateChannelIsBeta
                setOnCheckedChangeListener { button, checked ->
                    button.selectionHaptic()
                    activity.appSettings.updateChannelIsBeta = checked
                    activity.showBriefToast(if (checked) "베타 채널로 전환했어요" else "안정 채널로 전환했어요")
                }
            }
        ))
        addUpdateActionDivider()
        addView(MaterialButton(context).apply {
            text = "지금 업데이트 확인"
            icon = ContextCompat.getDrawable(context, android.R.drawable.stat_sys_download_done)
            iconTint = ColorStateList.valueOf(resColor(R.color.button_on_primary))
            setTextColor(resColor(R.color.button_on_primary))
            backgroundTintList = ColorStateList.valueOf(resColor(R.color.button_primary))
            setOnClickListener { view ->
                view.clickHaptic()
                checkForUpdate(showNoUpdateToast = true)
            }
            applyButtonHeight(BUTTON_HEIGHT_LARGE_DP)
            layoutParams = LinearLayout.LayoutParams(match, wrap).apply { bottomMargin = dp(16) }
        })
    }

    private fun feedbackCard(): View = settingsCard(verticalPaddingDp = 0) {
        addView(settingRow(
            title = "버그 제보 · 피드백",
            subtitle = "카카오톡 오픈채팅 · 참여코드 $FEEDBACK_CHAT_CODE",
            trailing = TextView(context).apply {
                text = "›"
                textSize = 22f
                setTextColor(resColor(R.color.text_secondary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        ).apply {
            isClickable = true
            isFocusable = true
            val selectableBackground = TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)) {
                setBackgroundResource(selectableBackground.resourceId)
            }
            setOnClickListener { view ->
                view.clickHaptic()
                // 오픈채팅 링크로는 참여코드를 넘길 수 없어서, 붙여넣기만 하면 되도록 미리 복사해 둔다
                activity.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("참여코드", FEEDBACK_CHAT_CODE))
                activity.showBriefToast("참여코드 $FEEDBACK_CHAT_CODE 를 복사했어요")
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FEEDBACK_CHAT_URL)))
                }.onFailure { activity.showBriefToast("링크를 열 수 있는 앱이 없어요") }
            }
        })
    }

    private fun appInfoCard(): View = settingsCard(verticalPaddingDp = 6) {
        val info = packageInfo()
        addView(infoRow("앱 이름", activity.getString(R.string.app_name)))
        addAppInfoDivider(marginDp = 0)
        val versionName = info.versionName ?: "-"
        addView(infoRow("버전", versionName).apply {
            val valueView = (this as LinearLayout).getChildAt(1) as TextView
            val restore = Runnable { valueView.text = versionName }
            // 투명 배경을 미리 깔아 두면 bleedPressableRows가 눌림 효과(리플)를 씌우지 않는다
            background = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            // 평소엔 버전 이름만, 누르면 버전 코드를 잠깐 보여 준다
            setOnClickListener { view ->
                view.clickHaptic()
                valueView.text = "${versionCode(info)} · ${if (BuildConfig.DEBUG) "D" else "R"}"
                removeCallbacks(restore)
                postDelayed(restore, VERSION_CODE_SHOW_MS)
            }
        })
        addAppInfoDivider(marginDp = 0)
        addView(infoRow("제작", "M.G OH · J.H BAE"))
    }

    private fun settingRow(title: String, subtitle: String, trailing: View): View =
        LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(66)
            setPadding(0, dp(10), 0, dp(10))
            // One UI처럼 스위치 행은 행 어디를 눌러도 켜고 끈다
            if (trailing is android.widget.CompoundButton) {
                isClickable = true
                isFocusable = true
                val selectableBackground = TypedValue()
                if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)) {
                    setBackgroundResource(selectableBackground.resourceId)
                }
                setOnClickListener { trailing.toggle() }
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = title
                    textSize = 17f
                    typeface = resources.getFont(R.font.pretendard)
                    setTextColor(resColor(R.color.text_primary))
                })
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = 13f
                    setTextColor(resColor(R.color.text_secondary))
                    setPadding(0, dp(4), dp(12), 0)
                })
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(trailing)
        }

    private fun infoRow(label: String, value: String): View =
        LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(40)
            addView(TextView(context).apply {
                text = label
                textSize = 15f
                setTextColor(resColor(R.color.text_secondary))
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(TextView(context).apply {
                text = value
                textSize = 15f
                gravity = Gravity.END
                typeface = activity.resources.getFont(R.font.d2)
                setTextColor(resColor(R.color.text_primary))
            }, LinearLayout.LayoutParams(0, wrap, 1.5f))
        }

    /** 설정 카드는 좌우 여백을 조금 넓혀 One UI 목록 묶음처럼 보이게 한다. */
    private fun settingsCard(verticalPaddingDp: Int = 16, content: LinearLayout.() -> Unit): View =
        (activity.settingsCard(verticalPaddingDp, content) as MaterialCardView).apply {
            val list = getChildAt(0) as LinearLayout
            // 카드 안 위아래 여백을 살짝 줄인다: 카드 여백에서 먼저 빼고, 모자라면 첫/끝 행에서 뺀다
            val edge = (verticalPaddingDp - CARD_EDGE_TRIM_DP).coerceAtLeast(0)
            val rowTrim = dp((CARD_EDGE_TRIM_DP - verticalPaddingDp).coerceAtLeast(0))
            if (rowTrim > 0 && list.childCount > 0) {
                list.getChildAt(0).trimEdge(top = rowTrim, bottom = 0)
                list.getChildAt(list.childCount - 1).trimEdge(top = 0, bottom = rowTrim)
            }
            list.setPadding(dp(CARD_SIDE_PADDING_DP), dp(edge), dp(CARD_SIDE_PADDING_DP), dp(edge))
            list.bleedPressableRows(dp(CARD_SIDE_PADDING_DP), dp(edge))
        }

    private fun View.trimEdge(top: Int, bottom: Int) {
        val t = top.coerceAtMost(paddingTop)
        val b = bottom.coerceAtMost(paddingBottom)
        setPadding(paddingLeft, paddingTop - t, paddingRight, paddingBottom - b)
        minimumHeight = (minimumHeight - t - b).coerceAtLeast(0)
    }

    private fun LinearLayout.addAppInfoDivider(marginDp: Int = 6, startInsetDp: Int = 0) {
        addView(View(context).apply {
            tag = CARD_DIVIDER_TAG
            setBackgroundColor(resColor(R.color.forest_light))
            layoutParams = LinearLayout.LayoutParams(match, dp(1)).apply {
                leftMargin = dp(startInsetDp)
                topMargin = dp(marginDp)
                bottomMargin = dp(marginDp)
            }
        })
    }

    private fun LinearLayout.addUpdateActionDivider() {
        addView(View(context).apply {
            tag = CARD_DIVIDER_TAG
            setBackgroundColor(resColor(R.color.forest_light))
            layoutParams = LinearLayout.LayoutParams(match, dp(1)).apply {
                topMargin = 0
                // 버튼 아래 카드 여백(16dp)과 같게 해서, 구분선과 카드 끝 사이 가운데에 버튼이 오게 한다
                bottomMargin = dp(16)
            }
        })
    }

    private fun packageInfo(): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.packageManager.getPackageInfo(activity.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0)
        }

    private fun versionCode(info: PackageInfo): Long = info.longVersionCode

    /** GitHub Releases는 공개 저장소라 로그인 없이 바로 확인할 수 있어서, 자동 시작 체크(silent)와
     *  수동 "지금 업데이트 확인" 버튼이 똑같은 함수를 쓴다 — showNoUpdateToast로 결과 알림 여부만 다르다.
     *  showAfter를 넘기면 요청은 바로 보내고, 결과는 그 작업이 끝난 뒤에 보여 준다. */
    fun checkForUpdate(showNoUpdateToast: Boolean = false, showAfter: Job? = null) {
        activity.lifecycleScope.launch {
            val includePrereleases = activity.appSettings.updateChannelIsBeta
            val release = runCatching {
                withContext(Dispatchers.IO) { gitHubUpdateChecker.fetchLatestRelease(includePrereleases) }
            }.getOrElse { error ->
                if (showNoUpdateToast) activity.showBriefToast(updateFailureMessage(error))
                return@launch
            }
            showAfter?.join()
            val currentVersion = packageInfo().versionName.orEmpty()
            when {
                release != null && GitHubUpdateChecker.isNewerVersion(release.versionName, currentVersion) ->
                    showUpdateDialog(release)
                showNoUpdateToast -> activity.showBriefToast("사용 가능한 새 버전이 없어요")
            }
        }
    }

    /** 업데이트 안내 바텀시트. 다운로드를 누르면 같은 시트가 진행률 화면으로 바뀐다. */
    private fun showUpdateDialog(release: GitHubUpdateChecker.ReleaseInfo) {
        val sheet = BottomSheetDialog(activity)
        val binding = DialogUpdateBinding.inflate(activity.layoutInflater)
        binding.versionFrom.text = packageInfo().versionName.orEmpty()
        binding.versionTo.text = release.versionName
        if (release.sizeBytes > 0) {
            binding.sizeText.text = "다운로드 크기 ${Formatter.formatShortFileSize(activity, release.sizeBytes)}"
            binding.sizeText.visibility = View.VISIBLE
        }
        if (release.notes.isBlank()) {
            binding.notesHeader.visibility = View.GONE
            binding.notesScroll.visibility = View.GONE
        } else {
            Markwon.create(activity).setMarkdown(binding.notesText, release.notes)
            // 노트가 길면 화면의 40%까지만 쓰고 안에서 스크롤한다. 버튼이 시트 밖으로 밀리지 않게.
            val maxNotesHeight = (activity.resources.displayMetrics.heightPixels * 0.4f).toInt()
            binding.notesScroll.doOnLayout { scroll ->
                if (scroll.height > maxNotesHeight) scroll.updateLayoutParams { height = maxNotesHeight }
            }
        }
        binding.laterButton.setOnClickListener { sheet.dismiss() }
        // 설치 권한을 먼저 받아 둔다. 허용하지 않을 거라면 10MB를 받을 필요가 없다.
        binding.downloadButton.setOnClickListener {
            runWithInstallPermission { startApkDownload(release, sheet, binding) }
        }
        sheet.setContentView(binding.root)
        sheet.openFullyExpanded()
        sheet.show()
    }

    private fun updateFailureMessage(error: Throwable): String = when {
        error is GitHubUpdateChecker.GitHubUpdateException && error.responseCode == HttpURLConnection.HTTP_NOT_FOUND ->
            "업데이트 저장소를 찾을 수 없어요. GitHub 공개 설정을 확인해 주세요"
        error is GitHubUpdateChecker.GitHubUpdateException -> error.message ?: "업데이트 확인에 실패했어요"
        error is java.io.IOException -> "인터넷 연결을 확인해 주세요"
        else -> "업데이트 확인에 실패했어요"
    }

    /** APK를 앱 안에서 직접 받는다. DownloadManager는 기기마다 꺼져 있거나 파일 이름을 바꿔 저장하는 등
     *  변수가 많아서, 업데이트 시트를 진행률 화면으로 바꿔 보여주고 끝나면 바로 설치 화면으로 넘긴다.
     *  실패하면 브라우저로 받게 한다. */
    private fun startApkDownload(
        release: GitHubUpdateChecker.ReleaseInfo,
        sheet: BottomSheetDialog,
        binding: DialogUpdateBinding
    ) {
        if (apkDownloadJob?.isActive == true) return
        // 예전 DownloadManager 방식이 외부 저장소에 남긴 APK 정리
        deleteDownloadedApks()
        val target = File(activity.cacheDir, "updates/update.apk")
        binding.title.text = "다운로드 중"
        binding.infoSection.visibility = View.GONE
        binding.downloadSection.visibility = View.VISIBLE
        // 받는 동안에는 끌어내리거나 바깥을 눌러 닫히지 않게 한다. 멈추는 건 취소 버튼으로만.
        sheet.setCancelable(false)
        sheet.behavior.isDraggable = false
        binding.cancelButton.setOnClickListener {
            apkDownloadJob?.cancel()
            sheet.dismiss()
        }
        apkDownloadJob = activity.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    var lastPercent = -1
                    gitHubUpdateChecker.downloadApk(release.downloadUrl, target) { received, reportedTotal ->
                        // 서버가 Content-Length를 안 주면 GitHub API가 알려준 크기로 대신한다.
                        val total = if (reportedTotal > 0) reportedTotal else release.sizeBytes
                        val percent = if (total > 0) (received * 100 / total).toInt().coerceAtMost(100) else -1
                        if (total > 0 && percent == lastPercent) return@downloadApk
                        lastPercent = percent
                        binding.progressBar.post {
                            binding.progressText.text = if (total > 0) {
                                "${Formatter.formatShortFileSize(activity, received)} / ${Formatter.formatShortFileSize(activity, total)}"
                            } else {
                                Formatter.formatShortFileSize(activity, received)
                            }
                            if (percent >= 0) {
                                binding.progressBar.setProgressCompat(percent, true)
                                binding.percentText.text = "$percent%"
                            }
                        }
                    }
                }
            }
            sheet.dismiss()
            result.onSuccess { installApk(target) }.onFailure { error ->
                // 취소로 연결을 끊으면 IOException으로 올라오기도 해서, 코루틴이 취소됐는지로 판단한다
                if (error is CancellationException || !isActive) return@onFailure
                MaterialAlertDialogBuilder(activity)
                    .setTitle("다운로드 실패")
                    .setMessage("업데이트를 받지 못했어요. 브라우저에서 직접 받을까요?")
                    .setNegativeButton("닫기", null)
                    .setPositiveButton("브라우저로 받기") { _, _ ->
                        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl))) }
                            .onFailure { activity.showBriefToast("브라우저를 열지 못했어요") }
                    }
                    .show()
            }
        }
    }

    /** Android 8부터 앱마다 '알 수 없는 앱 설치'를 사용자가 켜줘야 한다. 확인 없이 설치 화면을
     *  던지면 아무 설명 없이 막히기만 하므로, 꺼져 있으면 해당 설정으로 안내하고 [action]은 미뤄 둔다. */
    private fun runWithInstallPermission(action: () -> Unit) {
        if (activity.packageManager.canRequestPackageInstalls()) {
            action()
            return
        }
        actionAwaitingInstallPermission = action
        MaterialAlertDialogBuilder(activity)
            .setTitle("설치 권한이 필요합니다")
            .setMessage("업데이트를 설치하려면 BeardyLog에 '알 수 없는 앱 설치'를 허용해 주세요.")
            .setNegativeButton("나중에") { _, _ -> actionAwaitingInstallPermission = null }
            .setPositiveButton("설정 열기") { _, _ ->
                runCatching {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                }.onFailure { activity.showBriefToast("설정 화면을 열지 못했어요") }
            }
            .show()
    }

    /** 권한은 다운로드 전에 받지만, 받는 사이에 꺼졌을 수도 있어 설치 직전에도 한 번 더 확인한다. */
    private fun installApk(file: File) = runWithInstallPermission {
        if (!file.exists()) return@runWithInstallPermission
        val contentUri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activity.startActivity(installIntent) }
            .onFailure { activity.showBriefToast("설치 화면을 열지 못했어요") }
    }

    /** MainActivity.onResume에서 호출. '알 수 없는 앱 설치'를 허용하고 돌아오면 다시 누르지 않아도 미뤄 둔 작업이 이어진다. */
    fun onResume() {
        val action = actionAwaitingInstallPermission ?: return
        if (!activity.packageManager.canRequestPackageInstalls()) return
        actionAwaitingInstallPermission = null
        action()
    }

    private fun deleteDownloadedApks() {
        activity.getExternalFilesDir(null)
            ?.listFiles { file -> file.extension.equals("apk", ignoreCase = true) }
            ?.forEach { it.delete() }
    }

    // ---- 이 섹션 전용 소품 헬퍼 (MainActivity의 것과 동일한 구현을 그대로 둔다) ----

    private fun dp(value: Int): Int = activity.dp(value)
    private fun resColor(resId: Int): Int = activity.appColor(resId)

    /** MaterialSwitch 기본 색이 앱 테마를 안 따라가서, 켜짐/꺼짐 색을 현재 앱 테마에 맞춰 직접 지정한다. */
    private fun MaterialSwitch.applyThemeColors() {
        trackTintList = ContextCompat.getColorStateList(context, R.color.switch_track_tint)
        thumbTintList = ContextCompat.getColorStateList(context, R.color.switch_thumb_tint)
        trackDecorationTintList = ContextCompat.getColorStateList(context, R.color.switch_track_decoration_tint)
    }

    private val match: Int get() = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap: Int get() = ViewGroup.LayoutParams.WRAP_CONTENT

    private companion object {
        const val FEEDBACK_CHAT_URL = "https://open.kakao.com/o/sccY6C0i"
        const val FEEDBACK_CHAT_CODE = "0329"
        const val VERSION_CODE_SHOW_MS = 700L
        /** One UI 카드 안 글자 시작선. */
        const val CARD_SIDE_PADDING_DP = 18
        const val CARD_EDGE_TRIM_DP = 3
        /** 스크롤이 멈췄는지 확인하는 간격 */
        const val SNAP_CHECK_MS = 60L
        const val KEY_SETTINGS_PAGE = "settings_page"
        const val KEY_SETTINGS_MENU_SCROLL_Y = "settings_menu_scroll_y"
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        const val GOOGLE_DEVELOPER_ERROR_STATUS_CODE = 10
        const val DISABLED_BUTTON_ALPHA = 0.45f
        const val THEME_TRANSITION_DURATION_MS = 450L
        const val BACK_FINISH_DURATION_MS = 220L
        /** 뒤에서 들어오는 메뉴가 시작하는 위치(화면 폭 대비). 하위 화면보다 덜 움직여 깊이감을 준다. */
        const val BACK_PARALLAX = 0.25f
        var pendingThemeTransitionBitmap: Bitmap? = null
    }
}
