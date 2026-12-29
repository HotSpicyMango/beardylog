package com.hsm.beardylog

import com.google.android.material.card.MaterialCardView
import android.widget.LinearLayout
import android.view.ViewGroup
import android.content.Context
import android.content.DialogInterface
import androidx.appcompat.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.Rect
import android.os.Bundle
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Common edge-to-edge behavior for every app screen. */
/** 하위 화면이 오른쪽에서 밀려 들어오는 시간과 곡선(One UI 느낌). 설정 하위 화면과 별도 화면이 같이 쓴다. */
internal const val PAGE_OPEN_MS = 380L
private const val PAGE_OPEN_FALLBACK_MS = 500L
internal fun pageOpenInterpolator() = android.view.animation.PathInterpolator(0.22f, 0.25f, 0f, 1f)
/** 손을 뗀 뒤 마저 움직이는 애니메이션용: 놓은 순간의 빠르기로 바로 출발해 부드럽게 멈춘다(기본 곡선은 천천히 출발해 툭 끊겨 보임). */
internal fun gestureSettleInterpolator() = android.view.animation.PathInterpolator(0.1f, 0.6f, 0.2f, 1f)

abstract class AppBaseActivity : AppCompatActivity() {
    /** 화면에 하단 고정 바(예: BottomNavigationView)가 있으면 이 뷰를 반환해서
     *  내비게이션 바 인셋(3버튼/제스처)을 루트가 아니라 그 바 자체에 패딩으로 적용한다.
     *  그래야 인셋만큼의 빈 여백이 배경색 위에 따로 생기지 않고, 바 배경이 그대로 이어져
     *  실제 바 높이 + 인셋만큼만 커져서 3버튼/제스처 모드 모두에서 자연스러운 높이가 된다. */
    protected open val bottomInsetTarget: View? = null
    /** 사진 자르기처럼 화면을 끝까지 쓰는 곳만 끈다. */
    protected open val limitContentWidth: Boolean = true
    /** 내용이 실제로 차지하는 폭. 큰 화면에서는 CONTENT_MAX_WIDTH_DP로 제한되므로 화면 폭 대신 이 값으로 칸 크기를 계산한다. */
    internal val contentWidthPx: Int
        get() {
            val screenWidth = resources.displayMetrics.widthPixels
            if (!limitContentWidth) return screenWidth
            return minOf(screenWidth, (CONTENT_MAX_WIDTH_DP * resources.displayMetrics.density).toInt())
        }
    /** 폴드 펼침·태블릿처럼 창 폭이 600dp 이상인지. layout-w600dp 리소스와 같은 기준이다. */
    internal val isWide: Boolean get() = resources.getBoolean(R.bool.is_wide)
    private var briefToast: Toast? = null

    /** 밀어서 닫기를 쓰는 하위 화면. 켜면 매니페스트에서도 Theme.Beardylog.SwipeBack 테마를 줘야 뒤 화면이 비쳐 보인다. */
    protected open val swipeBackEnabled: Boolean = false
    /** false면(저장 안 한 변경 등) 화면을 밀지 않고 [onSwipeBackRefused]로 넘긴다. */
    protected open fun canSwipeBack(): Boolean = true
    protected open fun onSwipeBackRefused() = finish()

    /** 설정의 '화면 크기'를 그대로 따르되, 기기 기본 크기의 [MIN_DISPLAY_SCALE]~[MAX_DISPLAY_SCALE]배 밖으로는 그리지 않는다. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withMaxDisplayScale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(AppThemePreferences.selected(this).styleRes)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = appColor(R.color.surface_alt)
        window.navigationBarColor = appColor(R.color.surface_alt)
        // 뒤로 갈 때 화면이 옆으로 살짝 밀려나며 사라지는 가벼운 전환 애니메이션.
        // translate/alpha만 쓰는 윈도우 애니메이션이라 뷰 트리를 다시 그리지 않고 GPU 합성만으로 처리됨.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.activity_pop_enter, R.anim.activity_pop_exit)
        }
        openActivities += java.lang.ref.WeakReference(this)
        if (swipeBackEnabled) {
            theme.applyStyle(R.style.ThemeOverlay_Beardylog_SwipeBack, true) // 창이 만들어지는 setContentView 전에
            installSwipeBack()
            slideInOnOpen = savedInstanceState == null && !isWide
            // 창 애니메이션 대신 onPostCreate에서 내용을 직접 밀어 넣는다(뒤 화면 패럴랙스와 같은 곡선으로 맞추려고)
            if (slideInOnOpen) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
                } else {
                    @Suppress("DEPRECATION")
                    overridePendingTransition(0, 0)
                }
            }
        }
    }

    private var slideInOnOpen = false

    /** One UI처럼 새 화면은 오른쪽에서 밀려 들어오고, 뒤 화면은 왼쪽으로 조금 밀려난다. 밀어서 닫기는 그 자리에서 되돌린다. */
    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (!slideInOnOpen) return
        slideInOnOpen = false
        val width = resources.displayMetrics.widthPixels.toFloat()
        val page = contentRoot()
        page.translationX = width
        // 첫 프레임이 화면에 올라간 뒤에 시작한다. 앱을 막 켠 뒤 첫 진입은 화면을 만드는 데 오래 걸려서,
        // 바로 시작하면 뒤 화면만 먼저 밀리고 새 화면은 반쯤 진행된 자리에서 툭 나타난다.
        var started = false
        val start = Runnable {
            if (started || isFinishing) return@Runnable
            started = true
            page.animate().translationX(0f).setDuration(PAGE_OPEN_MS).setInterpolator(pageOpenInterpolator()).start()
            activityBehind()?.contentRoot()?.animate()?.translationX(-width * BACK_SLIDE_PARALLAX)
                ?.setDuration(PAGE_OPEN_MS)?.setInterpolator(pageOpenInterpolator())?.start()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            page.viewTreeObserver.registerFrameCommitCallback { page.post(start) }
        } else {
            page.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    page.viewTreeObserver.removeOnPreDrawListener(this)
                    page.post(start)
                    return true
                }
            })
        }
        page.postDelayed(start, PAGE_OPEN_FALLBACK_MS) // 위 신호가 오지 않아도 화면이 밖에 머물지 않게
    }

    /** 위 화면이 밀어서 닫기 말고 다른 길(저장 후 닫기 등)로 닫혀도, 왼쪽에 밀어 둔 이 화면을 제자리로 돌린다. */
    override fun onResume() {
        super.onResume()
        val page = contentRoot()
        if (page.translationX < 0f) page.animate().translationX(0f).setDuration(BACK_SLIDE_FINISH_MS).setInterpolator(gestureSettleInterpolator()).start()
    }

    override fun onDestroy() {
        openActivities.removeAll { it.get().let { a -> a == null || a === this } }
        super.onDestroy()
    }

    private fun contentRoot(): View = findViewById(android.R.id.content)

    /** 바로 아래에 깔린 화면(밀어낼 때 보이는 화면). 옆 칸에 나뉘어 뜬 화면은 한쪽만 밀리면 어색해서 따라 움직이지 않는다. */
    private fun activityBehind(): AppBaseActivity? {
        val index = openActivities.indexOfFirst { it.get() === this }
        return openActivities.getOrNull(index - 1)?.get()?.takeUnless { it.isFinishing || it.isEmbeddedInSplit() }
    }

    private fun isEmbeddedInSplit(): Boolean =
        androidx.window.embedding.ActivityEmbeddingController.getInstance(this).isActivityEmbedded(this)

    /** 넓은 화면이나 메인 옆 칸에 뜬 상세: 칸이 좁아 isWide가 아니어도 밀어 보일 뒤 화면이 없어 그냥 닫는다. */
    private fun sitsInSplitPane(): Boolean = isWide || isEmbeddedInSplit()

    /**
     * 설정 하위 화면과 같은 뒤로가기: 제스처를 따라 화면이 오른쪽으로 밀리고 뒤 화면은 왼쪽에서 따라 들어온다(패럴랙스).
     * 놓으면 끝까지 밀려나며 닫히고, 되돌리면 제자리로 온다. 넓은 화면·옆 칸에 뜬 상세는 그냥 닫는다([sitsInSplitPane]).
     */
    private fun installSwipeBack() {
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            private var swiping = false

            override fun handleOnBackStarted(backEvent: androidx.activity.BackEventCompat) {
                swiping = !sitsInSplitPane() && canSwipeBack()
            }

            override fun handleOnBackProgressed(backEvent: androidx.activity.BackEventCompat) {
                if (swiping) slideTo(backEvent.progress)
            }

            override fun handleOnBackCancelled() {
                if (!swiping) return
                swiping = false
                val page = contentRoot()
                page.animate().translationX(0f).setDuration(BACK_SLIDE_FINISH_MS).setInterpolator(gestureSettleInterpolator()).start()
                activityBehind()?.contentRoot()?.let { behind ->
                    behind.animate().translationX(-page.width * BACK_SLIDE_PARALLAX).setDuration(BACK_SLIDE_FINISH_MS).setInterpolator(gestureSettleInterpolator())
                        .withEndAction { behind.translationX = 0f }.start()
                }
            }

            override fun handleOnBackPressed() {
                swiping = false
                if (sitsInSplitPane()) return finish()
                if (!canSwipeBack()) return onSwipeBackRefused()
                isEnabled = false
                val page = contentRoot()
                val behind = activityBehind()?.contentRoot()
                // 버튼으로 닫을 때도 같은 위치에서 시작하도록 뒤 화면을 먼저 왼쪽에 둔다
                if (page.translationX == 0f) behind?.translationX = -page.width * BACK_SLIDE_PARALLAX
                behind?.animate()?.translationX(0f)?.setDuration(BACK_SLIDE_FINISH_MS)?.setInterpolator(gestureSettleInterpolator())?.start()
                page.animate().translationX(page.width.toFloat()).setDuration(BACK_SLIDE_FINISH_MS).setInterpolator(gestureSettleInterpolator()).withEndAction {
                    behind?.translationX = 0f
                    // 이미 밀려난 화면에 닫기 애니메이션을 한 번 더 입히지 않는다
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
                        finish()
                    } else {
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    }
                }.start()
            }

            private fun slideTo(progress: Float) {
                val page = contentRoot()
                page.animate().cancel()
                page.translationX = page.width * progress
                activityBehind()?.contentRoot()?.let { behind ->
                    behind.animate().cancel()
                    behind.translationX = -page.width * BACK_SLIDE_PARALLAX * (1f - progress)
                }
            }
        })
    }

    /** 툴바 '<'도 제스처와 같은 경로(밀어서 닫기, 저장 확인)로 닫는다. */
    protected fun closeLikeBackGesture() = onBackPressedDispatcher.onBackPressed()

    private companion object {
        /** 밀어서 닫기 화면들이 쌓인 순서(아래→위). 닫힐 때 뒤 화면을 찾는 데 쓴다. */
        val openActivities = mutableListOf<java.lang.ref.WeakReference<AppBaseActivity>>()
        const val BACK_SLIDE_FINISH_MS = 220L
        const val BACK_SLIDE_PARALLAX = 0.25f
    }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        view?.let(::applyContentWidthLimit)
        view?.let(::installSystemBarInsets)
    }

    // API 34 미만은 overrideActivityTransition이 없어서, finish() 직후 레거시 방식으로 같은 애니메이션을 적용한다.
    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.activity_pop_enter, R.anim.activity_pop_exit)
        }
    }

    /** 태블릿·가로 모드에서 내용이 끝까지 늘어나지 않도록 루트 좌우 여백으로 가운데에 모은다.
     *  shortcut: 화면 생성 시 한 번만 계산한다. 재생성 없이 창 크기만 바뀌면 다음 생성 때 맞춰지며, 멀티 윈도우를 지원할 때 레이아웃 변경 감지로 바꾼다. */
    private fun applyContentWidthLimit(root: View) {
        val side = (resources.displayMetrics.widthPixels - contentWidthPx) / 2
        root.setPadding(root.paddingLeft + side, root.paddingTop, root.paddingRight + side, root.paddingBottom)
    }

    private fun installSystemBarInsets(root: View) {
        val initialLeft = root.paddingLeft
        val initialTop = root.paddingTop
        val initialRight = root.paddingRight
        val initialBottom = root.paddingBottom
        val bottomBar = bottomInsetTarget
        val bottomBarInitialPadding = bottomBar?.paddingBottom ?: 0
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // 가로 모드에서 전면 카메라(컷아웃)나 3버튼 내비게이션이 옆에 오면 그 폭만큼 화면 전체(레일·하단바 포함)를 안쪽으로 민다.
            // 컷아웃은 시스템 바 인셋에 포함되지 않아 따로 합쳐야 한다.
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // 화면을 시스템 바 뒤까지 그리면 adjustResize가 창을 줄여 주지 않으므로, 입력 칸이 가리지 않게 키보드 높이만큼 직접 줄인다
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bottom = initialBottom + maxOf(keyboard, if (bottomBar != null) 0 else bars.bottom)
            // 하단바는 키보드 위로 따라 올라오지 않고 키보드 뒤 제자리에 둔다
            bottomBar?.translationY = keyboard.toFloat()
            view.setPadding(initialLeft + safe.left, initialTop + safe.top, initialRight + safe.right, bottom)
            bottomBar?.setPadding(bottomBar.paddingLeft, bottomBar.paddingTop, bottomBar.paddingRight, bottomBarInitialPadding + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private var editTextTouchedOutside: EditText? = null

    /** 입력 중인 EditText 바깥을 탭하면 포커스를 해제하고 키보드를 자연스럽게 내린다.
     *  누르는 순간 내리면 화면이 늘어나며 버튼이 손가락 밑에서 밀려나 눌림이 취소되므로, 손을 뗄 때 내린다. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            editTextTouchedOutside = (currentFocus as? EditText)?.takeIf { focused ->
                val touchedRect = Rect()
                focused.getGlobalVisibleRect(touchedRect)
                !touchedRect.contains(event.rawX.toInt(), event.rawY.toInt())
            }
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
            // 다른 입력 칸을 눌러 포커스가 옮겨 갔으면 키보드를 그대로 둔다
            editTextTouchedOutside?.takeIf { it === currentFocus }?.let { focused ->
                focused.clearFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(focused.windowToken, 0)
            }
            editTextTouchedOutside = null
        }
        return handled
    }

    internal fun showBriefToast(message: String) {
        briefToast?.cancel()
        val density = resources.displayMetrics.density
        // 테마 색 대신 무채색으로: 시스템 토스트는 테마/기기마다 색이 달라 앱 화면과 어울리지 않는다
        val label = TextView(this).apply {
            text = message
            textSize = 14f
            setTextColor(appColor(R.color.toast_text))
            setPadding((18 * density).toInt(), (11 * density).toInt(), (18 * density).toInt(), (11 * density).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 22 * density
                setColor(appColor(R.color.toast_background))
            }
        }
        // shortcut: setView는 지원 중단 API지만 앱이 앞에 있을 땐 동작하고, 화면을 닫은 뒤에도 보여야 해서 오버레이 대신 쓴다
        @Suppress("DEPRECATION")
        val barHeight = findViewById<View>(R.id.bottomNavWrapper)?.takeIf { it.isShown }?.height ?: 0
        briefToast = Toast(this).apply {
            view = label
            duration = Toast.LENGTH_SHORT
            // 떠 있는 하단바를 가리지 않게 그 위에 띄운다
            setGravity(android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL, 0, barHeight + (24 * density).toInt())
        }.also { toast ->
            toast.show()
            window.decorView.postDelayed({ toast.cancel() }, 1500L)
        }
    }
}

// 화면(Activity)이 아닌 섹션 전용 컨트롤러(예: CalendarSection)에서도 공통 햅틱을 쓸 수 있도록
// top-level internal 확장함수로 둔다. Context 의존이 없는 순수 View 동작이라 Activity 상속과 무관하다.
internal fun View.clickHaptic() {
    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
}

internal fun View.selectionHaptic() {
    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
}

internal fun View.confirmHaptic() {
    val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
    } else {
        HapticFeedbackConstants.VIRTUAL_KEY
    }
    performHapticFeedback(feedback)
}

internal fun View.rejectHaptic() {
    val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.REJECT
    } else {
        HapticFeedbackConstants.LONG_PRESS
    }
    performHapticFeedback(feedback)
}

/** 다이얼로그/바텀시트 안에서 EditText가 아닌 빈 공간을 탭하면 포커스된 입력의 키보드를 내린다.
 *  Activity의 dispatchTouchEvent 처리는 별도 Window로 뜨는 다이얼로그에는 적용되지 않아서
 *  다이얼로그 루트 뷰에 개별적으로 걸어준다. */
internal fun View.dismissKeyboardOnOutsideTouch(vararg inputs: EditText) {
    setOnTouchListener { _, event ->
        if (event.action == MotionEvent.ACTION_DOWN) {
            inputs.firstOrNull { it.hasFocus() }?.let { focused ->
                focused.clearFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(focused.windowToken, 0)
            }
        }
        false
    }
}

/** 시트 기본 높이는 "화면 높이 - 화면 폭 × 9/16"이라 가로 모드에서는 입력 폼이 거의 안 보일 만큼 낮아진다.
 *  처음부터 끝까지 펼쳐서 띄우고, 아래로 내리면 중간에 멈추지 않고 바로 닫히게 한다. */
internal fun BottomSheetDialog.openFullyExpanded() {
    behavior.skipCollapsed = true
    behavior.state = BottomSheetBehavior.STATE_EXPANDED
}

// pretendard 패밀리의 700 항목(실제 굵기 인스턴스)을 고른다. 굵기를 합성하지 않는다.
internal fun Resources.pretendardBold(): Typeface = Typeface.create(getFont(R.font.pretendard), 700, false)

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

/** 화면 확대 상한. 기기 기본(출고) 화면 크기 대비 배율이다. */
private const val MAX_DISPLAY_SCALE = 1.2f
/** 화면 축소 하한. 기기 기본(출고) 화면 크기 대비 배율이다. */
private const val MIN_DISPLAY_SCALE = 0.9f

/** [currentDpi]를 기본 DPI의 [MIN_DISPLAY_SCALE]~[MAX_DISPLAY_SCALE]배 안으로 맞춘다. */
internal fun cappedDensityDpi(currentDpi: Int, stableDpi: Int): Int {
    if (stableDpi <= 0) return currentDpi
    return currentDpi.coerceIn(
        kotlin.math.round(stableDpi * MIN_DISPLAY_SCALE).toInt(),
        kotlin.math.round(stableDpi * MAX_DISPLAY_SCALE).toInt(),
    )
}

/**
 * 지금 해상도에서의 기기 기본(출고) DPI. 0이면 알 수 없어 화면 크기 상한을 쓰지 않는다.
 * DENSITY_DEVICE_STABLE은 기본 해상도 기준 값이라, 삼성처럼 해상도를 낮출 수 있는 기기에서 그대로 비교하면
 * HD+(720px)에서 사용자가 화면을 크게 축소한 것으로 잘못 보고 UI를 1.5배로 키운다.
 * 삼성은 최대 해상도 기준 DPI(ro.sf.init.lcd_density)를 따로 두므로 그 값을 현재 해상도 비율로 줄여 쓴다.
 */
internal fun defaultDensityDpiAt(stableDpi: Int, initDpi: Int, nativeShortPx: Int, currentShortPx: Int): Int = when {
    nativeShortPx <= 0 || currentShortPx <= 0 -> stableDpi
    initDpi > 0 -> kotlin.math.round(initDpi.toFloat() * currentShortPx / nativeShortPx).toInt()
    currentShortPx == nativeShortPx -> stableDpi
    else -> 0 // 해상도가 바뀌었는데 기준을 모르면 잘못 키우는 것보다 설정을 그대로 따르는 편이 낫다
}

private fun Context.defaultDensityDpi(): Int {
    val stable = android.util.DisplayMetrics.DENSITY_DEVICE_STABLE
    // attachBaseContext 시점엔 액티비티 컨텍스트가 아직 붙지 않아 여기서 DisplayManager를 만들면 NPE가 난다
    val display = applicationContext.getSystemService(android.hardware.display.DisplayManager::class.java)
        ?.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return stable
    val real = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") display.getRealMetrics(it) }
    // 공개 API가 없어 리플렉션으로 읽는다. 실패하면 0(없음)으로 본다.
    val initDpi = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("getInt", String::class.java, Int::class.javaPrimitiveType)
            .invoke(null, "ro.sf.init.lcd_density", 0) as Int
    }.getOrDefault(0)
    return defaultDensityDpiAt(
        stable, initDpi,
        // 삼성은 해상도를 바꾸면 현재 모드 자체가 720px 모드로 바뀌므로, 지원 모드 중 가장 큰 해상도를 최대 해상도로 본다
        display.supportedModes.maxOfOrNull { minOf(it.physicalWidth, it.physicalHeight) } ?: 0,
        minOf(real.widthPixels, real.heightPixels),
    )
}

/**
 * 화면 크기 설정을 [MIN_DISPLAY_SCALE]~[MAX_DISPLAY_SCALE]배 안에서만 따르는 Context. 범위를 벗어난 설정이면 DPI를 가까운 한계로 맞춘다.
 * DPI만 바꾸면 화면 폭·높이(dp)가 원래 값으로 남아 w600dp 같은 넓은 화면 판단이 어긋나므로 같은 비율로 다시 계산한다.
 * fontScale은 건드리지 않아 글꼴 크기 설정(접근성)은 유지된다.
 */
private fun Context.withMaxDisplayScale(): Context {
    val current = resources.configuration
    val target = cappedDensityDpi(current.densityDpi, defaultDensityDpi())
    if (current.densityDpi == target) return this
    val scale = current.densityDpi.toFloat() / target
    val config = android.content.res.Configuration(current).apply {
        densityDpi = target
        screenWidthDp = (screenWidthDp * scale).toInt()
        screenHeightDp = (screenHeightDp * scale).toInt()
        smallestScreenWidthDp = (smallestScreenWidthDp * scale).toInt()
    }
    return createConfigurationContext(config)
}

/** 탭 화면 맨 위 제목. expanded(폰): One UI처럼 위쪽 빈 영역 아래 가운데에 큰 제목을 두어 목록이 엄지가 닿는 아래쪽에서 시작한다.
 *  넓은 화면은 두 칸 레이아웃이라 작은 왼쪽 정렬 제목을 쓴다. */
internal fun Context.largeHeader(title: String, subtitle: String, expanded: Boolean): View = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    if (expanded) {
        gravity = android.view.Gravity.CENTER_HORIZONTAL or android.view.Gravity.BOTTOM
        minimumHeight = (resources.displayMetrics.heightPixels * 0.22f).toInt()
        setPadding(0, 0, 0, dp(28))
    } else {
        setPadding(0, 0, 0, dp(12))
    }
    addView(android.widget.TextView(context).apply {
        text = title
        textSize = if (expanded) 32f else 28f
        typeface = resources.pretendardBold()
        setTextColor(appColor(R.color.text_primary))
        if (expanded) gravity = android.view.Gravity.CENTER
    })
    addView(android.widget.TextView(context).apply {
        text = subtitle
        textSize = 14f
        setTextColor(appColor(R.color.text_secondary))
        setPadding(0, dp(if (expanded) 8 else 4), 0, 0)
        if (expanded) gravity = android.view.Gravity.CENTER
    })
}

/** 탭 안 하위 화면(설정·브리딩·추억공간)의 뒤로가기 줄. 별도 화면 툴바처럼 ← 아이콘과 돌아갈 화면 이름을 보여준다. */
internal fun Context.backBar(label: String, onBack: () -> Unit): View = LinearLayout(this).apply {
    gravity = android.view.Gravity.CENTER_VERTICAL
    isClickable = true
    isFocusable = true
    contentDescription = "뒤로가기, $label"
    setOnClickListener { view ->
        view.clickHaptic()
        onBack()
    }
    addView(android.widget.ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setImageResource(R.drawable.ic_back)
        imageTintList = android.content.res.ColorStateList.valueOf(appColor(R.color.text_primary))
        scaleType = android.widget.ImageView.ScaleType.CENTER
    }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = -dp(12) }) // 아이콘을 본문 왼쪽 선에 맞춘다
    addView(android.widget.TextView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        text = label
        textSize = 19f
        typeface = resources.pretendardBold()
        setTextColor(appColor(R.color.text_primary))
    })
}

/** 앱 전체가 같이 쓰는 카드(테두리 없음). */
internal fun Context.settingsCard(verticalPaddingDp: Int = 16, content: LinearLayout.() -> Unit): View =
    MaterialCardView(this).apply {
        radius = resources.getDimension(R.dimen.card_corner_radius)
        cardElevation = 0f
        setCardBackgroundColor(appColor(R.color.surface_card))
        strokeWidth = 0
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(verticalPaddingDp), dp(16), dp(verticalPaddingDp))
            content()
        })
    }

/** 카드 안 구분선 표시. bleedPressableRows가 이 구분선의 위아래 여백을 행 안으로 넣는다. */
internal const val CARD_DIVIDER_TAG = "card_divider"

/**
 * 눌림 배경이 글자 영역에만 작게 생기지 않도록, 카드 목록(this) 안의 누를 수 있는 행을 카드 좌우 끝과
 * 위아래 구분선(또는 카드 끝)까지 넓힌다. 늘린 만큼 안쪽 여백을 더해 내용 위치는 그대로다.
 * side·edge는 목록의 좌우·위아래 안쪽 여백.
 */
internal fun LinearLayout.bleedPressableRows(side: Int, edge: Int) {
    // 넓힌 행이 목록 여백 안쪽에서 잘리지 않게 한다(바깥 둥근 모서리는 카드가 잘라 준다)
    clipToPadding = false
    fun divider(index: Int) = getChildAt(index)?.takeIf { it.tag == CARD_DIVIDER_TAG }
    for (i in 0 until childCount) {
        val row = getChildAt(i)
        if (!row.isClickable || row is MaterialButton) continue
        val top = if (i == 0) edge else divider(i - 1)?.let { d ->
            (d.layoutParams as ViewGroup.MarginLayoutParams).run { bottomMargin.also { bottomMargin = 0 } }
        } ?: 0
        val bottom = if (i == childCount - 1) edge else divider(i + 1)?.let { d ->
            (d.layoutParams as ViewGroup.MarginLayoutParams).run { topMargin.also { topMargin = 0 } }
        } ?: 0
        if (row.background == null) {
            val selectable = android.util.TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)) {
                row.setBackgroundResource(selectable.resourceId)
            }
        }
        row.setPadding(row.paddingLeft + side, row.paddingTop + top, row.paddingRight + side, row.paddingBottom + bottom)
        row.minimumHeight += top + bottom
        row.layoutParams = (row.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            leftMargin -= side
            rightMargin -= side
            // 구분선 여백은 위에서 0으로 줄여 행이 이미 그 자리를 차지하므로, 카드 끝 쪽만 당긴다
            if (i == 0) topMargin -= top
            if (i == childCount - 1) bottomMargin -= bottom
        }
    }
}

/** 체크박스를 감싼 행이 대신 눌릴 때도 TalkBack이 체크 상태를 읽게 한다. */
internal fun checkableAccessibility(checkBox: android.widget.CompoundButton) = object : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = android.widget.CheckBox::class.java.name
        info.isCheckable = true
        info.isChecked = checkBox.isChecked
        info.isEnabled = checkBox.isEnabled
    }
}

/** 넓은 화면 목록·상세 2칸의 스크롤 위치. 데이터가 바뀌어 화면을 다시 그려도 두 칸이 보던 곳에 머물게 한다. */
internal class PaneScrollState {
    var list = 0
    var detail = 0
    fun reset() {
        list = 0
        detail = 0
    }
}

/** 넓은 화면에서 왼쪽 목록과 오른쪽 상세를 나란히 두고, 두 칸이 각자 따로 스크롤되게 한다. */
internal fun Context.wideListDetailPane(list: ScrollView, detail: ScrollView, state: PaneScrollState): View {
    // 목록 칸 오른쪽 여백을 줄여, 두 칸 사이 간격이 상세 칸 왼쪽 여백(24dp) 정도가 되게 한다
    list.getChildAt(0)?.let { it.setPadding(it.paddingLeft, it.paddingTop, dp(4), it.paddingBottom) }
    list.bindPaneScroll({ state.list }) { state.list = it }
    detail.bindPaneScroll({ state.detail }) { state.detail = it }
    return LinearLayout(this).apply {
        setBackgroundColor(appColor(R.color.surface_alt))
        setTag(R.id.wide_two_pane, true)
        addView(list, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(detail, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f))
    }
}

private fun ScrollView.bindPaneScroll(get: () -> Int, set: (Int) -> Unit) {
    restoreScrollY(get())
    setOnScrollChangeListener { _, _, scrollY, _, _ -> set(scrollY) }
}

/** 새로 만든 스크롤 화면을 보던 위치로 되돌린다.
 *  막 만든 화면은 내용 높이나 하단바 여백이 아직 정해지지 않아 바로(또는 post로) scrollTo하면 0으로 잘린다
 *  (테마를 바꾸거나 목록을 다시 그리면 맨 위로 튀던 원인). 레이아웃이 바뀔 때마다 목표까지 다시 시도하고,
 *  닿거나 사용자가 화면을 만지면 그만둔다. */
@android.annotation.SuppressLint("ClickableViewAccessibility") // 터치를 소비하지 않고 복원만 멈춘다
internal fun ScrollView.restoreScrollY(target: Int) {
    if (target <= 0) return
    lateinit var onLayout: View.OnLayoutChangeListener
    fun stop() {
        removeOnLayoutChangeListener(onLayout)
        setOnTouchListener(null)
    }
    onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        scrollTo(0, target)
        if (scrollY == target) stop()
    }
    addOnLayoutChangeListener(onLayout)
    setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN) stop()
        false
    }
}

/** 버튼 높이 2단계: 화면 폭 버튼(LARGE)과 카드 안 작은 버튼(COMPACT). */
internal const val BUTTON_HEIGHT_LARGE_DP = 44
internal const val BUTTON_HEIGHT_COMPACT_DP = 36

private const val CONTENT_MAX_WIDTH_DP = 720

/** 버튼 높이를 [heightDp] 이상으로 맞춘다. 고정 높이가 아니라 최소 높이라서 시스템 글꼴을 키우면 글자에 맞춰 늘어난다.
 *  MaterialButton 기본 위아래 inset(투명 여백 6dp)도 없애 최소 높이가 그대로 보이는 높이가 되게 한다.
 *  (레이아웃 높이는 WRAP_CONTENT로 둘 것) */
internal fun MaterialButton.applyButtonHeight(heightDp: Int) {
    insetTop = 0
    insetBottom = 0
    val px = (heightDp * resources.displayMetrics.density).toInt()
    minHeight = px
    minimumHeight = px
}

/** 앱 공통 삭제 버튼 모양: 표면색 바탕 + 위험색 테두리·글자·휴지통 아이콘. 높이는 놓인 자리에 맞춰 호출부에서 정한다. */
internal fun MaterialButton.applyDeleteButtonStyle() {
    val danger = ColorStateList.valueOf(context.appColor(R.color.danger))
    setTextColor(danger)
    strokeColor = danger
    strokeWidth = context.dp(1)
    backgroundTintList = ColorStateList.valueOf(context.appColor(R.color.surface_card))
    setIconResource(R.drawable.ic_delete)
    iconTint = danger
}

/** 앱 공통 수정 버튼 모양: 삭제 버튼과 같은 틀에 강조색 + 연필 아이콘. */
internal fun MaterialButton.applyEditButtonStyle() {
    val accent = ColorStateList.valueOf(context.appColor(R.color.forest))
    setTextColor(accent)
    strokeColor = accent
    strokeWidth = context.dp(1)
    backgroundTintList = ColorStateList.valueOf(context.appColor(R.color.surface_card))
    setIconResource(R.drawable.ic_edit)
    iconTint = accent
}

/** 삭제 확인창의 확인 버튼을 위험색으로. */
internal fun AlertDialog.tintPositiveAsDanger() {
    getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(context.appColor(R.color.danger))
}
