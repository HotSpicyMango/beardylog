package com.hsm.beardylog

import com.google.android.material.card.MaterialCardView
import android.widget.LinearLayout
import android.view.ViewGroup
import android.content.Context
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
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Common edge-to-edge behavior for every app screen. */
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
            val bottom = if (bottomBar != null) initialBottom else initialBottom + bars.bottom
            view.setPadding(initialLeft + safe.left, initialTop + safe.top, initialRight + safe.right, bottom)
            bottomBar?.setPadding(bottomBar.paddingLeft, bottomBar.paddingTop, bottomBar.paddingRight, bottomBarInitialPadding + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /** 입력 중인 EditText 바깥을 탭하면 포커스를 해제하고 키보드를 자연스럽게 내린다. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            currentFocus?.let { focused ->
                if (focused is EditText) {
                    val touchedRect = Rect()
                    focused.getGlobalVisibleRect(touchedRect)
                    if (!touchedRect.contains(event.rawX.toInt(), event.rawY.toInt())) {
                        focused.clearFocus()
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.hideSoftInputFromWindow(focused.windowToken, 0)
                    }
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    internal fun showBriefToast(message: String) {
        briefToast?.cancel()
        briefToast = Toast.makeText(this, message, Toast.LENGTH_SHORT).also { toast ->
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
        textSize = 17f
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
