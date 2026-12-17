package com.hsm.beardylog

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.animation.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.ViewModelProvider
import com.hsm.beardylog.data.AppDatabase
import com.hsm.beardylog.data.Reptile
import com.hsm.beardylog.data.ReptileRepository
import com.hsm.beardylog.data.WeightChartPreferences
import com.hsm.beardylog.notification.NotificationSettings
import com.hsm.beardylog.ui.BottomBarScrollBehavior
import com.hsm.beardylog.ui.NavBarScrubber
import com.hsm.beardylog.databinding.ActivityMainBinding
import com.hsm.beardylog.databinding.ViewStartupIntroBinding
import com.hsm.beardylog.viewmodel.ReptileViewModel
import com.hsm.beardylog.viewmodel.ReptileViewModelFactory
import java.time.LocalDate

class MainActivity : AppBaseActivity() {
    internal lateinit var binding: ActivityMainBinding
    override val bottomInsetTarget: View?
        get() = if (::binding.isInitialized) binding.bottomNavWrapper else null
    // 넓은 화면은 레일 옆 영역에서 화면별로 최대 폭을 정하므로(applyWideContentWidth) 루트 전체를 좁히지 않는다
    override val limitContentWidth: Boolean get() = !isWide
    private lateinit var viewModel: ReptileViewModel
    internal var reptiles: List<Reptile> = emptyList()
    internal var allReptiles: List<Reptile> = emptyList()
    private val homeSection = HomeSection(this)
    private val memorialSection = MemorialSection(this)
    private val breedingSection = BreedingSection(this)
    private val settingsSection = SettingsSection(this)
    internal var selectedReptileId: Long? = null
    internal lateinit var database: AppDatabase
    internal lateinit var appSettings: AppSettings
    internal lateinit var notificationSettings: NotificationSettings
    private lateinit var mainColumn: LinearLayout
    private lateinit var homeContent: View
    internal var currentTopContent: View? = null
    internal var currentSection = MainSection.HOME
    private val calendarSection = CalendarSection(this)
    internal var settingsScrollY = 0
    private var lastResumedDate: LocalDate = LocalDate.now()
    private var isNavigationHapticsReady = false
    internal val driveAuthorizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        settingsSection.handleDriveAuthorizationResult(result)
    }
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 거부해도 앱은 정상 동작하고, 알림만 안 뜬다. 별도 안내 없이 넘어간다. */ }
    override fun onCreate(savedInstanceState: Bundle?) {
        // AppBaseActivity가 super.onCreate에서 선택한 팔레트 테마를 입히므로, 그보다 먼저 설치해야 덮어쓰이지 않는다
        installSplashScreen()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 테마 변경 등으로 다시 만들어질 때는 인트로를 생략한다.
        // 업데이트 확인은 처음 실행 때만 하고(회전·테마 변경마다 창이 또 뜨지 않게), 업데이트 시트와
        // 알림 권한 창이 인트로 위로 올라오지 않도록 인트로가 끝난 뒤에 띄운다.
        if (savedInstanceState == null) {
            playStartupIntro {
                if (isUpdateCheckEnabled()) settingsSection.checkForUpdate()
                requestNotificationPermissionIfNeeded()
            }
        } else {
            requestNotificationPermissionIfNeeded()
        }
        setupRootContent()
        registerBackHandler()
        restoreMainState(savedInstanceState)
        setupDataLayer()
        homeSection.setup()
        setupBottomNavigation(savedInstanceState)
        settingsSection.showPendingThemeTransition()
        observeProfiles()
        handleNotificationIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    /** 알림을 탭해 앱을 열었을 때, 그 알림 종류와 관련된 탭으로 바로 이동시킨다. */
    private fun handleNotificationIntent(intent: Intent) {
        if (!::binding.isInitialized) return
        val sectionName = intent.getStringExtra(EXTRA_OPEN_SECTION) ?: return
        intent.removeExtra(EXTRA_OPEN_SECTION)
        val section = runCatching { MainSection.valueOf(sectionName) }.getOrNull() ?: return
        binding.bottomNavigation.selectedItemId = menuIdForSection(section)
    }

    /** Android 13(API 33) 미만에는 이 권한 자체가 없다. 이미 허용돼 있으면 다시 묻지 않는다. */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** 흐릿한 빛 덩어리가 로고로 맺히는 시작 인트로. 색은 선택한 테마를 따른다.
     *  RenderEffect가 없는 API 31 미만에서도 같도록, 미리 블러 처리한 이미지들을 크로스페이드한다. */
    private fun playStartupIntro(onFinished: () -> Unit) {
        val decorView = window.decorView as ViewGroup
        val intro = ViewStartupIntroBinding.inflate(layoutInflater, decorView, false)
        decorView.addView(intro.root)

        val animator = ValueAnimator.ofFloat(0f, STARTUP_INTRO_DURATION_MS).apply {
            // 아래 단계 시각은 원래 1.8초 기준으로 두고, 재생만 짧게 해서 전체를 같은 비율로 빠르게 한다
            duration = STARTUP_INTRO_PLAY_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float // 1.8초 기준 타임라인 위치(ms)
                intro.splashGlow.alpha = progress(t, 100f, 500f) * (1f - progress(t, 700f, 1200f))
                intro.splashBlurLarge.alpha = progress(t, 150f, 500f) * (1f - progress(t, 600f, 850f))
                intro.splashBlurMedium.alpha = progress(t, 450f, 700f) * (1f - progress(t, 800f, 1050f))
                intro.splashBlurSmall.alpha = progress(t, 700f, 900f) * (1f - progress(t, 1000f, 1250f))
                intro.splashSharp.alpha = progress(t, 900f, 1100f)
                // 살짝 큰 상태에서 제자리로 내려앉았다가, 퇴장할 때 다시 커지며 화면 전체가 사라진다
                val settle = 1f - progress(t, 100f, 1250f)
                val exit = progress(t, 1500f, STARTUP_INTRO_DURATION_MS)
                val scale = (1f + 0.2f * settle * settle) * (1f + 0.25f * exit)
                intro.splashMark.scaleX = scale
                intro.splashMark.scaleY = scale
                intro.root.alpha = 1f - exit
            }
            doOnEnd {
                decorView.removeView(intro.root)
                onFinished()
            }
        }
        // 첫 프레임을 그린 뒤 시작해야 초기화 작업에 앞부분이 끊기지 않는다
        intro.root.post { animator.start() }
    }

    private fun progress(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)

    private fun setupRootContent() {
        mainColumn = binding.mainColumn
        homeContent = mainColumn.getChildAt(0)
        currentTopContent = homeContent
        applyBottomBarClearance(homeContent)
        // 하단바가 콘텐츠 위에 떠 있으므로, 바 높이(인셋 포함)가 정해지거나 바뀔 때마다 현재 화면 여백을 다시 맞춘다.
        binding.bottomNavWrapper?.addOnLayoutChangeListener { wrapper, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                // 레이아웃 진행 중 다른 뷰의 패딩을 바꾸지 않도록 다음 프레임으로 미룸
                wrapper.post { currentTopContent?.let(::applyBottomBarClearance) }
            }
        }
    }

    /** 떠 있는 하단바에 마지막 항목이 가려지지 않도록 아래 여백을 준다.
     *  스크롤 뷰는 clipToPadding을 꺼서 콘텐츠가 바 뒤로 비쳐 보이도록 하고,
     *  중첩 스크롤을 켜서 스크롤 방향에 따라 바가 숨거나 나타나게 한다(BottomBarScrollBehavior). */
    private fun applyBottomBarClearance(content: View) {
        applyWideContentWidth(content)
        val wrapper = binding.bottomNavWrapper ?: return // 넓은 화면은 레일이 옆에 있어 가릴 것이 없다
        val barHeight = if (content.getTag(R.id.hides_bottom_bar) == true) 0 else wrapper.height
        // ScrollView는 자기 아래 여백을 빼고 "더 스크롤할 게 있는지" 따져서, 내용이 여백만큼만 넘치는 화면에선
        // 눌리는 항목 위에서 시작한 드래그를 가로채지 못한다(테마 선택 화면이 안 밀리던 원인). 그래서 여백은 안쪽 내용에 준다.
        val padded = (content as? ScrollView)?.getChildAt(0) ?: content
        val base = padded.getTag(R.id.bottom_bar_clearance_base) as? Int
            ?: padded.paddingBottom.also { padded.setTag(R.id.bottom_bar_clearance_base, it) }
        padded.setPadding(padded.paddingLeft, padded.paddingTop, padded.paddingRight, base + barHeight)
        if (content is ViewGroup && (content is ScrollView || content is NestedScrollView || content is RecyclerView)) {
            content.clipToPadding = false
            // 일반 ScrollView는 중첩 스크롤이 기본으로 꺼져 있어 CoordinatorLayout까지 스크롤이 전달되지 않는다
            content.isNestedScrollingEnabled = true
        }
    }

    /** 넓은 화면에서 두 칸 화면은 넓게, 한 칸 화면은 폰처럼 읽기 좋은 폭으로 가운데에 둔다. */
    private fun applyWideContentWidth(content: View) {
        val params = mainColumn.layoutParams as? ConstraintLayout.LayoutParams ?: return
        val twoPane = content === homeContent || content.getTag(R.id.wide_two_pane) == true
        val maxWidthDp = if (twoPane) WIDE_TWO_PANE_MAX_WIDTH_DP else WIDE_SINGLE_PANE_MAX_WIDTH_DP
        params.matchConstraintMaxWidth = (maxWidthDp * resources.displayMetrics.density).toInt()
        mainColumn.layoutParams = params
    }

    private fun registerBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (homeSection.closeProfileCurtain()) return
                if (finishTabBackPreview()) return
                // 버튼(상단 '<'·3버튼 뒤로)으로 닫을 때도 개체 상세처럼 목록이 왼쪽에서 따라 들어오며 닫힌다
                if (currentSection == MainSection.BREEDING) {
                    startTabBackPreview()
                    if (finishTabBackPreview()) return
                }
                handleMainBackPressed()
            }

            // 설정 하위 화면에서는 제스처를 따라 메뉴가 옆에서 밀려 들어오게 한다 (Android 14+ 예측 뒤로가기)
            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                if (currentSection == MainSection.SETTINGS) settingsSection.onBackStarted() else startTabBackPreview()
            }

            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (currentSection == MainSection.SETTINGS) settingsSection.onBackProgressed(backEvent.progress)
                else progressTabBackPreview(backEvent.progress)
            }

            override fun handleOnBackCancelled() {
                if (currentSection == MainSection.SETTINGS) settingsSection.onBackCancelled() else cancelTabBackPreview()
            }
        })
    }

    private var finishingTabBackPreview = false

    /** 브리딩·추억공간·달력 상세의 예측 뒤로가기 동안 뒤에 깔아 두는 목록 화면. 설정 하위 화면과 같은 움직임이다. */
    private var tabBackPreview: View? = null

    private fun startTabBackPreview() {
        if (tabBackPreview != null) return
        val page = currentTopContent ?: return
        val host = binding.blurTarget ?: return
        if (page.width == 0) return
        val preview = when (currentSection) {
            MainSection.BREEDING -> breedingSection.createBackPreview()
            MainSection.MEMORIAL -> memorialSection.createBackPreview()
            MainSection.CALENDAR -> calendarSection.createBackPreview()
            else -> null
        } ?: return
        // 목록이 상세와 같은 자리에 오도록 host 기준 좌표로 옮긴다(좌표 변환이 빼는 상세 자신의 스크롤은 미리 더한다)
        val bounds = android.graphics.Rect(page.scrollX, page.scrollY, page.scrollX + page.width, page.scrollY + page.height)
        host.offsetDescendantRectToMyCoords(page, bounds)
        host.addView(preview, 0, android.widget.FrameLayout.LayoutParams(page.width, page.height).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        })
        // 배경이 투명한 상세 화면 사이로 뒤 목록이 비치지 않게 한다
        if (page.background == null) page.setBackgroundColor(appColor(R.color.surface_alt))
        tabBackPreview = preview
        progressTabBackPreview(0f)
    }

    private fun progressTabBackPreview(progress: Float) {
        val preview = tabBackPreview ?: return
        val page = currentTopContent ?: return
        page.translationX = page.width * progress
        preview.translationX = -page.width * TAB_BACK_PARALLAX * (1f - progress)
    }

    private fun cancelTabBackPreview() {
        val preview = tabBackPreview ?: return
        tabBackPreview = null
        val width = (currentTopContent?.width ?: preview.width).toFloat()
        currentTopContent?.animate()?.translationX(0f)?.setDuration(TAB_BACK_FINISH_MS)?.setInterpolator(gestureSettleInterpolator())?.start()
        preview.animate().translationX(-width * TAB_BACK_PARALLAX).setDuration(TAB_BACK_FINISH_MS).setInterpolator(gestureSettleInterpolator()).withEndAction {
            (preview.parent as? ViewGroup)?.removeView(preview)
        }.start()
    }

    /** 제스처를 끝까지 한 경우: 남은 이동을 마저 보여준 뒤 평소 뒤로가기로 목록을 다시 만든다(같은 프레임에 미리보기를 치워 깜빡임이 없다). */
    private fun finishTabBackPreview(): Boolean {
        val preview = tabBackPreview ?: return false
        val page = currentTopContent ?: return false
        tabBackPreview = null
        preview.animate().translationX(0f).setDuration(TAB_BACK_FINISH_MS).setInterpolator(gestureSettleInterpolator()).start()
        page.animate().translationX(page.width.toFloat()).setDuration(TAB_BACK_FINISH_MS).setInterpolator(gestureSettleInterpolator()).withEndAction {
            (preview.parent as? ViewGroup)?.removeView(preview)
            page.translationX = 0f
            if (currentTopContent === page) {
                // 제스처가 이미 닫히는 움직임을 다 보여 줬으니, 닫는 쪽에서 같은 애니메이션을 또 하지 않게 한다
                finishingTabBackPreview = true
                try { handleMainBackPressed() } finally { finishingTabBackPreview = false }
            }
        }.start()
        return true
    }

    private fun restoreMainState(savedInstanceState: Bundle?) {
        calendarSection.restore(savedInstanceState)
        settingsSection.restore(savedInstanceState)
        settingsScrollY = savedInstanceState?.getInt(KEY_SETTINGS_SCROLL_Y, 0) ?: 0
        if (savedInstanceState?.containsKey(KEY_SELECTED_REPTILE_ID) == true) {
            homeSection.restoreSelection(savedInstanceState.getLong(KEY_SELECTED_REPTILE_ID).takeIf { it != NO_SELECTION })
        }
    }

    private fun setupDataLayer() {
        database = AppDatabase.getInstance(applicationContext)
        calendarSection.setup()
        breedingSection.setup()
        settingsSection.setup()
        appSettings = AppSettings(this)
        notificationSettings = NotificationSettings(this)
        viewModel = ViewModelProvider(this, ReptileViewModelFactory(ReptileRepository(database.reptileDao())))[ReptileViewModel::class.java]
    }

    private val navScrubber by lazy {
        NavBarScrubber(
            nav = binding.bottomNavigation,
            vertical = binding.bottomNavigation is com.google.android.material.navigationrail.NavigationRailView,
            currentId = { menuIdForSection(currentSection) },
            onCommit = { id -> binding.bottomNavigation.selectedItemId = id },
            onDrag = { pos -> navIndicator?.dragTo(pos) },
            scale = { binding.bottomNavPill?.scaleX ?: 1f },
        )
    }

    /** 하단바 선택 배경(미끄러지는 알약). 밀어서 고르는 동안 손가락을 따라 움직인다. */
    private var navIndicator: com.hsm.beardylog.ui.NavSelectionIndicator? = null

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (::binding.isInitialized && homeSection.handleCurtainTouch(event)) return true
        if (::binding.isInitialized) animateBottomBarPress(event)
        if (::binding.isInitialized && navScrubber.onTouch(event) { cancel -> super.dispatchTouchEvent(cancel) }) return true
        return super.dispatchTouchEvent(event)
    }

    private var bottomBarPressed = false

    /** iOS 탭 바처럼 하단바를 누르고 있는 동안(밀어서 고르는 중 포함) 살짝 키우고, 떼면 살짝 튕기며 제자리로 돌아온다.
     *  넓은 화면의 레일에는 떠 있는 알약이 없어 적용하지 않는다. */
    private fun animateBottomBarPress(event: android.view.MotionEvent) {
        val pill = binding.bottomNavPill ?: return
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                val location = IntArray(2).also(pill::getLocationOnScreen)
                bottomBarPressed = pill.isShown &&
                    event.rawX >= location[0] && event.rawX <= location[0] + pill.width * pill.scaleX &&
                    event.rawY >= location[1] && event.rawY <= location[1] + pill.height * pill.scaleY
                if (bottomBarPressed) {
                    pill.animate().scaleX(BOTTOM_BAR_PRESS_SCALE).scaleY(BOTTOM_BAR_PRESS_SCALE)
                        .setDuration(BOTTOM_BAR_PRESS_MS).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> if (bottomBarPressed) {
                bottomBarPressed = false
                pill.animate().scaleX(1f).scaleY(1f)
                    .setDuration(BOTTOM_BAR_RELEASE_MS).setInterpolator(android.view.animation.OvershootInterpolator(2.5f)).start()
            }
        }
    }

    private fun setupBottomNavigation(savedInstanceState: Bundle?) {
        // 기본 아이콘 주변 인디케이터를 끄고, itemBackground(항목 전체 알약)를 선택 표시로 사용
        binding.bottomNavigation.isItemActiveIndicatorEnabled = false
        // 선택 배경을 항목마다 칠하지 않고 알약 하나로 그려 선택이 바뀔 때 미끄러지게 한다(bg_bottom_nav_item과 같은 색·반경)
        navIndicator = com.hsm.beardylog.ui.NavSelectionIndicator(
            binding.bottomNavigation,
            ContextCompat.getColor(this, R.color.bottom_nav_item_bg),
            dp(40).toFloat(),
        ).also { it.attach() }
        // 시스템 바 인셋은 bottomNavWrapper가 처리하므로, 바 자체가 인셋만큼 안쪽 여백을 늘리지 않게 막음
        // (3버튼 내비게이션에서 알약 아래에 빈 공간이 생기던 문제)
        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomNavigation) { _, insets -> insets }
        // 바 뒤 콘텐츠를 흐리게 비춘다. RenderEffect를 쓸 수 있는 API 31+에서만 켜고,
        // 그 미만은 설정하지 않아 기존 반투명 배경(drawable/bg_bottom_nav)만 보인다.
        // BlurTarget 스냅샷엔 자기 배경이 빠지므로, 배경을 먼저 깔지 않으면 빈 영역이 투명하게 블러되어
        // 그 아래 선명한 콘텐츠(카드 테두리 등)가 비쳐 보인다.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blurTarget = binding.blurTarget
            if (blurTarget != null) binding.bottomNavPill?.setupWith(blurTarget)
                ?.setFrameClearDrawable(blurTarget.background)
                ?.setBlurRadius(BOTTOM_NAV_BLUR_RADIUS)
        }
        binding.bottomNavigation.setOnItemSelectedListener { item ->
            val section = sectionForMenuItem(item.itemId)
            if (section == null) {
                false
            } else {
                if (isNavigationHapticsReady && currentSection != section) {
                    binding.bottomNavigation.selectionHaptic()
                }
                showMainSection(section)
                true
            }
        }
        val restoredSection = savedInstanceState?.getString(KEY_CURRENT_SECTION)?.let { value ->
            runCatching { MainSection.valueOf(value) }.getOrNull()
        } ?: MainSection.HOME
        binding.bottomNavigation.selectedItemId = menuIdForSection(restoredSection)
        showMainSection(restoredSection)
        isNavigationHapticsReady = true
    }

    private fun sectionForMenuItem(itemId: Int): MainSection? = when (itemId) {
        R.id.nav_home -> MainSection.HOME
        R.id.nav_breeding -> MainSection.BREEDING
        R.id.nav_calendar -> MainSection.CALENDAR
        R.id.nav_memorial -> MainSection.MEMORIAL
        R.id.nav_settings -> MainSection.SETTINGS
        else -> null
    }

    private fun observeProfiles() {
        viewModel.reptiles.observe(this) {
            allReptiles = it
            reptiles = it.filter { reptile -> reptile.deathDate == null }
            settingsSection.updateDriveActionAvailability()
            homeSection.resolveInitialProfileSelection()
            if (selectedReptileId != null && reptiles.none { reptile -> reptile.id == selectedReptileId }) selectedReptileId = null
            renderProfiles()
            renderDashboard()
            if (currentSection == MainSection.MEMORIAL) memorialSection.refresh()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_CURRENT_SECTION, currentSection.name)
        calendarSection.save(outState)
        settingsSection.save(outState)
        outState.putInt(KEY_SETTINGS_SCROLL_Y, settingsScrollY)
        outState.putLong(KEY_SELECTED_REPTILE_ID, selectedReptileId ?: NO_SELECTION)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        homeSection.onResume()
        settingsSection.onResume()
        refreshSectionForNewDay()
        binding.weightPeriodLabel.text = WeightChartPreferences.homePeriod(this).displayName
        selectedReptileId?.let(::loadWeightHistory)
        if (currentSection == MainSection.MEMORIAL && memorialSection.hasOpenDetail()) {
            replaceTopContent(memorialSection.createContentView())
        }
        if (currentSection == MainSection.BREEDING && breedingSection.hasOpenDetail()) {
            replaceTopContent(breedingSection.createContentView())
        }
    }

    /** 홈은 homeSection.onResume이 매번 다시 그리지만, 달력과 브리딩은 뷰를 만들 때 읽은 오늘 날짜를
     *  그대로 들고 있다. 날짜가 실제로 바뀐 경우에만 다시 그려서 불필요한 재생성을 피한다. */
    private fun refreshSectionForNewDay() {
        val today = LocalDate.now()
        if (today == lastResumedDate) return
        lastResumedDate = today
        when (currentSection) {
            MainSection.CALENDAR -> calendarSection.refreshForNewDay()
            MainSection.BREEDING -> breedingSection.refresh()
            else -> Unit
        }
    }

    override fun onDestroy() {
        settingsSection.release()
        super.onDestroy()
    }

    internal fun isUpdateCheckEnabled(): Boolean =
        appSettings.checkUpdatesOnStart

    internal fun isAutoSelectLastProfileEnabled(): Boolean =
        appSettings.autoSelectLastProfile

    private fun showMainSection(section: MainSection) {
        if (currentSection == section) return
        currentSection = section
        if (section != MainSection.CALENDAR) {
            calendarSection.leave()
        }
        if (section != MainSection.MEMORIAL) {
            memorialSection.leave()
        }
        if (section != MainSection.BREEDING) {
            breedingSection.leave()
        }
        if (section != MainSection.SETTINGS) {
            settingsSection.leave()
        }
        replaceTopContent(when (section) {
            MainSection.HOME -> homeContent
            MainSection.BREEDING -> breedingSection.createContentView()
            MainSection.CALENDAR -> calendarSection.contentViewForTabEntry()
            MainSection.MEMORIAL -> memorialSection.createContentView()
            MainSection.SETTINGS -> settingsSection.createContentView()
        })
    }

    private fun handleMainBackPressed() {
        if (currentSection == MainSection.MEMORIAL && memorialSection.closeDetail()) {
            replaceTopContent(memorialSection.createContentView())
            return
        }
        if (currentSection == MainSection.BREEDING && breedingSection.closeDetail()) {
            replaceTopContent(breedingSection.createContentView())
            return
        }
        if (currentSection == MainSection.SETTINGS && settingsSection.closeDetail()) return
        if (calendarSection.handleBackPressed()) return
        if (currentSection != MainSection.HOME) {
            binding.bottomNavigation.selectedItemId = R.id.nav_home
            return
        }
        finish()
    }

    private fun menuIdForSection(section: MainSection): Int = when (section) {
        MainSection.HOME -> R.id.nav_home
        MainSection.BREEDING -> R.id.nav_breeding
        MainSection.CALENDAR -> R.id.nav_calendar
        MainSection.MEMORIAL -> R.id.nav_memorial
        MainSection.SETTINGS -> R.id.nav_settings
    }

    /** 같은 화면을 데이터 변경 때문에 다시 그릴 때 쓴다. 새 ScrollView는 항상 맨 위에서 시작하므로
     *  그대로 교체하면 사용자가 보던 위치를 잃는다. 다른 화면으로 넘어갈 때는 replaceTopContent를 쓸 것. */
    internal fun replaceTopContentKeepingScroll(content: View) {
        val scrollY = (currentTopContent as? ScrollView)?.scrollY ?: 0
        replaceTopContent(content)
        (content as? ScrollView)?.restoreScrollY(scrollY)
    }

    /** 개체 상세 화면을 열 때(AppBaseActivity.onPostCreate)와 같은 전환: 새 화면은 오른쪽에서 밀려 들어오고,
     *  이전 화면은 뒤에 남아 왼쪽으로 조금 밀려난다. 넓은 화면은 칸이 나뉘어 있어 그냥 바꾼다. */
    internal fun replaceTopContentSlidingIn(content: View) {
        val old = currentTopContent
        val host = binding.blurTarget
        if (isWide || old == null || host == null || old.width == 0) return replaceTopContent(content)
        // 이전 화면을 같은 자리에 깔아 두려고, 화면에 보이던 위치를 host 기준 좌표로 옮긴다
        val bounds = android.graphics.Rect(old.scrollX, old.scrollY, old.scrollX + old.width, old.scrollY + old.height)
        host.offsetDescendantRectToMyCoords(old, bounds)
        val width = old.width.toFloat()
        replaceTopContent(content)
        host.addView(old, 0, android.widget.FrameLayout.LayoutParams(old.width, old.height).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        })
        content.translationX = width
        content.animate().translationX(0f).setDuration(PAGE_OPEN_MS).setInterpolator(pageOpenInterpolator()).start()
        old.animate().translationX(-width * TAB_BACK_PARALLAX).setDuration(PAGE_OPEN_MS).setInterpolator(pageOpenInterpolator())
            .withEndAction {
                (old.parent as? ViewGroup)?.removeView(old)
                old.translationX = 0f
            }.start()
    }

    /** 상세를 닫을 때: replaceTopContentSlidingIn의 반대이자, 버튼으로 브리딩 상세를 닫을 때(finishTabBackPreview)와 같은 움직임.
     *  상세는 오른쪽으로 밀려 나가고 목록이 왼쪽에서 따라 들어온다. 제스처가 이미 그 움직임을 보여 줬으면 그냥 바꾼다. */
    internal fun replaceTopContentSlidingOut(content: View) {
        val old = currentTopContent
        val host = binding.blurTarget
        if (finishingTabBackPreview || isWide || old == null || host == null || old.width == 0) return replaceTopContent(content)
        val bounds = android.graphics.Rect(old.scrollX, old.scrollY, old.scrollX + old.width, old.scrollY + old.height)
        host.offsetDescendantRectToMyCoords(old, bounds)
        val width = old.width.toFloat()
        replaceTopContent(content)
        // 닫히는 상세는 목록 위에 남겨 둔다. 배경이 투명하면 뒤 목록이 비치므로 칠한다
        host.addView(old, android.widget.FrameLayout.LayoutParams(old.width, old.height).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        })
        if (old.background == null) old.setBackgroundColor(appColor(R.color.surface_alt))
        content.translationX = -width * TAB_BACK_PARALLAX
        content.animate().translationX(0f).setDuration(TAB_BACK_FINISH_MS).setInterpolator(gestureSettleInterpolator()).start()
        old.animate().translationX(width).setDuration(TAB_BACK_FINISH_MS).setInterpolator(gestureSettleInterpolator())
            .withEndAction {
                (old.parent as? ViewGroup)?.removeView(old)
                old.translationX = 0f
            }.start()
    }

    internal fun replaceTopContent(content: View) {
        if (currentTopContent === content) return
        mainColumn.removeViewAt(0)
        mainColumn.addView(content, 0, LinearLayout.LayoutParams(match, 0, 1f))
        applyBottomBarClearance(content)
        currentTopContent = content
        // 달력 상세처럼 하단바가 없는 화면에서는 숨기고, 그 밖의 새 화면(탭 전환 등)에서는 다시 보여 준다
        binding.bottomNavWrapper?.let { wrapper ->
            wrapper.isVisible = content.getTag(R.id.hides_bottom_bar) != true
            bottomBarBehavior()?.slideUp(wrapper)
        }
    }

    private fun bottomBarBehavior(): BottomBarScrollBehavior? =
        (binding.bottomNavWrapper?.layoutParams as? CoordinatorLayout.LayoutParams)?.behavior as? BottomBarScrollBehavior

    // ---- 다른 섹션이 호출하는 Home 진입점 (실제 구현은 HomeSection) ----
    internal fun renderDashboard() = homeSection.renderDashboard()
    internal fun renderProfiles() = homeSection.renderProfiles()
    internal fun restoreLastSelectedProfile() = homeSection.restoreLastSelectedProfile()
    internal fun loadWeightHistory(reptileId: Long) = homeSection.loadWeightHistory(reptileId)

    private val match: Int get() = ViewGroup.LayoutParams.MATCH_PARENT

    internal enum class MainSection {
        HOME,
        BREEDING,
        CALENDAR,
        MEMORIAL,
        SETTINGS
    }

    companion object {
        private const val KEY_CURRENT_SECTION = "current_section"
        private const val KEY_SETTINGS_SCROLL_Y = "settings_scroll_y"
        private const val KEY_SELECTED_REPTILE_ID = "selected_reptile_id"
        private const val NO_SELECTION = -1L
        /** 알림을 탭했을 때 어느 탭으로 이동할지 알려주는 인텐트 엑스트라 (MainSection.name 값). */
        internal const val EXTRA_OPEN_SECTION = "open_section"
        /** 실제 블러 반경은 BlurView 기본 축소 배율(4)이 곱해진 값이다. */
        private const val BOTTOM_NAV_BLUR_RADIUS = 20f
        private const val BOTTOM_BAR_PRESS_SCALE = 1.04f
        private const val BOTTOM_BAR_PRESS_MS = 160L
        private const val BOTTOM_BAR_RELEASE_MS = 360L
        private const val TAB_BACK_FINISH_MS = 220L
        private const val TAB_BACK_PARALLAX = 0.25f
        private const val STARTUP_INTRO_DURATION_MS = 1800f
        private const val STARTUP_INTRO_PLAY_MS = 1100L
        private const val WIDE_TWO_PANE_MAX_WIDTH_DP = 1040
        private const val WIDE_SINGLE_PANE_MAX_WIDTH_DP = 720
    }
}
