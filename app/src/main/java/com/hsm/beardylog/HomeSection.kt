package com.hsm.beardylog

import com.hsm.beardylog.ui.formatGrams
import com.hsm.beardylog.ui.weightChartLabels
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
        curtain?.render()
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
        curtain?.render()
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
        val together = selected?.daysTogether(LocalDate.now().toEpochDay())?.let { "함께한 지 ${it}일째" }
        b.currentProfileMeta.text = when {
            noProfiles -> "개체 프로필을 추가해 관리를 시작해 보세요"
            selected == null -> "눌러서 관리할 개체를 골라 주세요"
            else -> listOfNotNull(profileMeta(selected), together).joinToString("\n")
        }
        // 개체가 없으면 시트 대신 바로 추가 화면으로 가므로 펼침 표시를 뺀다
        b.currentProfileName.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, if (noProfiles) null else profileChevron, null)
        b.currentProfileSwitcher.contentDescription = when {
            noProfiles -> "프로필 추가"
            selected == null -> "선택된 개체 없음, 눌러서 개체 고르기"
            else -> listOfNotNull("현재 개체 ${selected.name}", together, "눌러서 다른 개체 고르기").joinToString(", ")
        }
        b.profileActionRow.visibility = if (selected == null) View.GONE else View.VISIBLE
        bindProfilePhoto(b.currentProfilePhoto, selected, showAddIcon = noProfiles, onPhoto = ::tintProfileCard)
    }

    private var cardTintAnimator: android.animation.ValueAnimator? = null

    /** 개체를 골랐을 때 다음 테두리 색은 한꺼번에 바뀌지 않고 아래에서 차오른다. */
    private var sweepNextTint = false

    /** 사진의 대표색을 카드 테두리에 입힌다. 바탕은 그대로라 글자 대비 걱정이 없다. 사진이 없으면 테두리 없음. */
    private fun tintProfileCard(photo: android.graphics.Bitmap?) {
        val card = activity.binding.currentProfileCard
        val tint = photo?.let { ProfileTint.dominantColor(it) }
        cardTintAnimator?.cancel()
        val sweep = sweepNextTint && tint != null
        sweepNextTint = false
        if (sweep) {
            sweepCardStroke(tint!!)
            return
        }
        // 없던 테두리는 투명에서 나타나고, 없어지는 테두리는 투명으로 사라진다
        val from = if (card.strokeWidth > 0) card.strokeColor else androidx.core.graphics.ColorUtils.setAlphaComponent(tint ?: 0, 0)
        val to = tint ?: androidx.core.graphics.ColorUtils.setAlphaComponent(from, 0)
        card.strokeWidth = dp(CARD_STROKE_DP)
        cardTintAnimator = android.animation.ValueAnimator.ofArgb(from, to).apply {
            duration = SELECT_ANIM_MS
            addUpdateListener {
                card.strokeColor = it.animatedValue as Int
                syncDetailButton(it.animatedValue as Int)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    card.strokeColor = to
                    syncDetailButton(to)
                    if (tint == null) card.strokeWidth = 0
                }
            })
            start()
        }
    }

    /** '상세 보기'·'일정 관리' 버튼 바탕에 카드 테두리 색을 연하게 깐다. 카드 테두리가 투명한 만큼 보조 글자색이 비친다(사진 없는 개체는 연회색). */
    private fun syncDetailButton(cardStroke: Int) {
        val fallback = activity.appColor(R.color.text_secondary)
        val color = androidx.core.graphics.ColorUtils.compositeColors(cardStroke, fallback)
        val night = (activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        // 테두리와 같은 색을 쓴다. 어두운 카드 위에서는 연하게 깔면 탁해지므로 더 진하게 깐다
        val tint = android.content.res.ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(color, if (night) DETAIL_BUTTON_NIGHT_ALPHA else DETAIL_BUTTON_ALPHA))
        activity.binding.selectedProfileDetailButton.backgroundTintList = tint
        activity.binding.careScheduleButton.backgroundTintList = tint
    }

    /** 새 색 테두리가 카드 아래에서 위로 부드러운 경계를 두고 차올라 이전 테두리를 덮는다. */
    private fun sweepCardStroke(to: Int) {
        val card = activity.binding.currentProfileCard
        val layer = card.getChildAt(0)
        val width = dp(CARD_STROKE_DP).toFloat()
        val old = if (card.strokeWidth > 0) card.strokeColor else null
        card.strokeWidth = 0 // 바뀌는 동안은 아래 그림이 이전·새 테두리를 함께 그린다
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = width
        }
        val clear = androidx.core.graphics.ColorUtils.setAlphaComponent(to, 0)
        var progress = 0f
        val sweep = object : android.graphics.drawable.Drawable() {
            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val inset = width / 2
                val r = (card.radius - inset).coerceAtLeast(0f)
                if (old != null) {
                    paint.shader = null
                    paint.color = old
                    canvas.drawRoundRect(inset, inset, w - inset, h - inset, r, r, paint)
                }
                val edge = h * 0.6f // 경계를 넓게 흐려 선이 끊겨 보이지 않게
                val top = h - (h + edge) * progress
                paint.color = android.graphics.Color.BLACK // 셰이더 색이 그대로 나오게 불투명으로
                paint.shader = android.graphics.LinearGradient(0f, top, 0f, top + edge, clear, to, android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRoundRect(inset, inset, w - inset, h - inset, r, r, paint)
            }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        layer.background = sweep
        cardTintAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_ANIM_MS
            interpolator = android.view.animation.DecelerateInterpolator()
            val buttonFrom = old ?: clear
            addUpdateListener {
                progress = it.animatedValue as Float
                sweep.invalidateSelf()
                syncDetailButton(androidx.core.graphics.ColorUtils.blendARGB(buttonFrom, to, progress))
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                // 취소돼도 끝 색으로 맞춰 두어야 다음 전환이 올바른 색에서 시작한다
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    card.strokeColor = to
                    syncDetailButton(to)
                    card.strokeWidth = dp(CARD_STROKE_DP)
                    if (layer.background === sweep) layer.background = null
                }
            })
            start()
        }
    }

    /** 카드 뒤에 오는 것들을 화면 순서대로 모은다(넓은 화면은 카드 옆 칸·아래 줄까지 덩어리째). */
    private fun viewsBelowCard(): List<View> {
        val below = mutableListOf<View>()
        var node: View = activity.binding.currentProfileCard
        while (node.parent !is androidx.core.widget.NestedScrollView) {
            val parent = node.parent as? android.view.ViewGroup ?: break
            for (i in parent.indexOfChild(node) + 1 until parent.childCount) {
                parent.getChildAt(i).takeIf { it.visibility == View.VISIBLE }?.let(below::add)
            }
            node = parent
        }
        return below
    }

    /** 개체를 고른 직후: 아래 내용이 위에서부터 차례로 올라와 "이 선택으로 아래가 바뀌었다"를 보여준다. */
    private fun playSelectionAnimation() {
        val interpolator = android.view.animation.DecelerateInterpolator()
        val chart = activity.binding.weightChart
        var chartDelay: Long? = null
        viewsBelowCard().forEachIndexed { index, view ->
            val delay = SELECT_ANIM_FIRST_DELAY_MS + index * SELECT_ANIM_STAGGER_MS
            view.animate().cancel()
            view.alpha = 0f
            view.translationY = dp(12).toFloat()
            view.animate().alpha(1f).translationY(0f)
                .setStartDelay(delay)
                .setDuration(SELECT_ANIM_MS).setInterpolator(interpolator).start()
            if (chartDelay == null && view.isAncestorOf(chart)) chartDelay = delay + SELECT_ANIM_MS
        }
        // 그래프가 든 칸이 다 올라온 뒤 선이 그려진다
        chartDelay?.let(chart::playDrawIn)
    }

    private fun View.isAncestorOf(child: View): Boolean =
        this === child || generateSequence(child.parent) { it.parent }.any { it === this }

    private fun profileMeta(reptile: Reptile): String = buildList {
        addAll(listOf(reptile.species, reptile.morph).filter { it.isNotBlank() })
        add(reptile.gender?.ifBlank { "미구분" } ?: "미구분")
    }.joinToString(" · ")

    /** 미리 불러오기와 화면 표시가 같은 요청을 써야 Glide 메모리 캐시가 맞는다. */
    private fun profilePhotoRequest(uri: String) = Glide.with(activity)
        .load(android.net.Uri.parse(uri))
        .override(dp(56), dp(56))
        .centerCrop()
        .placeholder(R.drawable.ic_lizard_placeholder)
        .error(R.drawable.ic_lizard_placeholder)

    /** 개체 선택 커튼을 처음 열 때 기본 그림이 보였다 바뀌지 않도록, 앞쪽 개체 사진을 미리 불러 둔다. */
    internal fun preloadProfilePhotos() {
        sortedProfiles().take(PRELOAD_PHOTO_LIMIT).mapNotNull { it.photoUri }.forEach { profilePhotoRequest(it).preload() }
    }

    /** 같은 사진을 다시 불러오면 깜빡이므로, 표시 중인 사진이 바뀔 때만 새로 그린다. */
    private fun bindProfilePhoto(
        image: ImageView, reptile: Reptile?, showAddIcon: Boolean = false,
        onPhoto: ((android.graphics.Bitmap?) -> Unit)? = null,
    ) {
        val key = if (showAddIcon) "add" else "${reptile?.id}:${reptile?.photoUri}"
        if (image.tag == key) return
        image.tag = key
        Glide.with(activity).clear(image)
        // 불러올 사진이 있으면 그 사진이 준비될 때 색을 바꾼다(원래 색을 거쳐 깜빡이지 않게)
        if (showAddIcon || reptile?.photoUri == null) onPhoto?.invoke(null)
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
            profilePhotoRequest(uri)
                .apply {
                    if (onPhoto != null) listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                        override fun onLoadFailed(
                            e: com.bumptech.glide.load.engine.GlideException?, model: Any?,
                            target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean,
                        ): Boolean {
                            onPhoto(null)
                            return false
                        }
                        override fun onResourceReady(
                            resource: android.graphics.drawable.Drawable, model: Any,
                            target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?,
                            dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean,
                        ): Boolean {
                            onPhoto((resource as? android.graphics.drawable.BitmapDrawable)?.bitmap)
                            return false
                        }
                    })
                }
                .into(image)
        }
    }


    /** 오늘 예정된 식단 중 아직 완료하지 않은 것이 있는지. 시트의 빨간 점에 쓴다. */
    private fun hasPendingDietToday(reptileId: Long): Boolean {
        val today = LocalDate.now()
        return schedules.any { schedule ->
            schedule.reptileId == reptileId && schedule.isDiet() && schedule.isScheduledOn(today) &&
                careLogStatus[schedule.id to today.toEpochDay()] != "완료"
        }
    }

    /** 카드 이름 옆 꺾쇠. 커튼이 열리면 위를 향하도록 돌린다(level 0 = 아래, 10000 = 위). */
    private val profileChevron by lazy {
        android.graphics.drawable.RotateDrawable().apply {
            drawable = androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.ic_expand_more)
            fromDegrees = 0f
            toDegrees = 180f
        }
    }

    /** 열려 있는 개체 선택 커튼. 닫혀 있으면 null. */
    private var curtain: ProfileCurtain? = null
    /** 닫히는 중인 커튼. 커튼이 아래 내용의 흐림을 되돌리는 동안 선택 애니메이션이 겹치지 않게 닫힌 뒤로 미룬다 */
    private var closingCurtain: ProfileCurtain? = null

    private fun toggleProfileCurtain() {
        curtain?.let { it.close(); return }
        // 닫히는 중에 다시 열면 두 애니메이션이 같은 카드를 두고 다툰다. 닫힘이 끝난 뒤에 열 수 있다.
        if (closingCurtain != null || activity.reptiles.isEmpty()) return
        curtain = ProfileCurtain().also { it.open() }
    }

    /** 뒤로가기로 닫을 커튼이 있으면 닫고 true. */
    internal fun closeProfileCurtain(): Boolean {
        val open = curtain ?: return false
        open.close()
        return true
    }

    private var curtainGesture = CURTAIN_TOUCH_NONE

    /**
     * 커튼이 열려 있을 때 화면 터치를 가로챈다(true면 처리됨).
     * 카드 바깥: 커튼을 닫고 그 제스처는 버린다.
     * 카드 안: 카드로 직접 보낸다. 태블릿처럼 부모 줄이 펼친 카드보다 짧으면 일반 전달로는 아래쪽 칸에 터치가 닿지 않는다.
     */
    internal fun handleCurtainTouch(event: android.view.MotionEvent): Boolean {
        val card = activity.binding.currentProfileCard
        val location = IntArray(2).also(card::getLocationInWindow)
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val open = curtain
            curtainGesture = when {
                open == null -> CURTAIN_TOUCH_NONE
                event.x >= location[0] && event.x < location[0] + card.width &&
                    event.y >= location[1] && event.y < location[1] + card.height -> CURTAIN_TOUCH_CARD
                else -> { open.close(); CURTAIN_TOUCH_SWALLOW }
            }
        }
        val mode = curtainGesture
        if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
            curtainGesture = CURTAIN_TOUCH_NONE
        }
        if (mode == CURTAIN_TOUCH_CARD) {
            val local = android.view.MotionEvent.obtain(event)
            local.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
            card.dispatchTouchEvent(local)
            local.recycle()
        }
        return mode != CURTAIN_TOUCH_NONE
    }

    /**
     * 개체 선택: 홈의 개체 카드가 아래로 길어지며 격자를 펼치고(커튼), 고르면 다시 말려 올라간다.
     * 카드 아래 여백을 늘어난 만큼 음수로 줘서 아래 내용은 제자리에 두고 카드만 그 위를 덮는다.
     * 폰·태블릿, 개체 수와 상관없이 같은 방식이며, 넘치면 펼친 영역 안에서만 스크롤된다.
     */
    private inner class ProfileCurtain {
        /** 다 닫힌 뒤 한 번 실행한다 */
        var onClosed: (() -> Unit)? = null
        private val card = activity.binding.currentProfileCard
        private val container = activity.binding.inlineProfilePicker
        private val cardParams = card.layoutParams as android.view.ViewGroup.MarginLayoutParams
        private val baseBottomMargin = cardParams.bottomMargin
        private var query = ""
        private var animator: android.animation.ValueAnimator? = null
        private var closing = false
        /** 펼침 정도(0~1). 높이는 열 때 한 번만 정하고, 카드의 둥근 테두리(outline)만 이만큼 늘여 보여 준다.
         *  매 프레임 높이를 바꾸면 화면 전체 레이아웃을 다시 계산해 120Hz에서 프레임이 떨어진다. */
        private var reveal = 0f
        private var collapsedCardHeight = 0
        private val cornerRadius = activity.resources.getDimension(R.dimen.card_corner_radius)
        private val originalOutlineProvider = card.outlineProvider
        private val originalClipToOutline = card.clipToOutline
        private fun revealedHeight() = collapsedCardHeight + (container.layoutParams.height.coerceAtLeast(0) * reveal).toInt()
        private val revealOutline = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, revealedHeight(), cornerRadius)
            }
        }
        /** 카드 자체 테두리는 전체 높이에 그려져 펼치는 동안 아래 끝이 잘린다. 보이는 범위의 아래 둥근 끝만 같은 색으로 덧그린다. */
        private val revealStroke = object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }
            override fun draw(canvas: android.graphics.Canvas) {
                val width = card.strokeWidth.toFloat()
                val color = card.strokeColorStateList?.defaultColor ?: return
                if (width <= 0f || reveal >= 1f) return
                val bottom = revealedHeight().toFloat()
                val inset = width / 2
                val r = (cornerRadius - inset).coerceAtLeast(0f)
                paint.strokeWidth = width
                paint.color = color
                canvas.save()
                canvas.clipRect(0f, bottom - cornerRadius - width, card.width.toFloat(), bottom) // 위쪽은 카드 테두리와 겹쳐 그리지 않는다
                canvas.drawRoundRect(inset, inset, card.width - inset, bottom - inset, r, r, paint)
                canvas.restore()
            }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        /** 커튼이 덮는 동안 흐리게 한 주변 뷰와, 카드가 부모 밖으로 나가도 잘리지 않게 바꾼 부모들 */
        private val dimmed = mutableListOf<View>()
        private val unclipped = mutableListOf<android.view.ViewGroup>()
        // 카드가 든 줄 전체를 띄워야 다른 부모 밑의 형제(태블릿 우측 열 등)가 커튼 위로 그려지지 않는다.
        private val lifted = mutableListOf<View>()

        private val sortButton = TextView(activity).apply {
            textSize = 13f
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            val ripple = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) setBackgroundResource(ripple.resourceId)
            // 카드 이름 옆 펼침 화살표와 같은 아이콘을 글자 크기에 맞춰 줄여 쓴다
            val chevron = androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.ic_expand_more)!!.mutate().apply {
                setTint(activity.appColor(R.color.text_secondary))
                setBounds(0, 0, dp(18), dp(18))
            }
            setCompoundDrawablesRelative(null, null, chevron, null)
            compoundDrawablePadding = dp(2)
            gravity = Gravity.CENTER_VERTICAL
        }
        private val legend = TextView(activity).apply {
            textSize = 12f
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(dp(6), 0, 0, 0)
        }
        private val emptyText = TextView(activity).apply {
            text = "찾는 개체가 없어요"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(activity.appColor(R.color.text_secondary))
            setPadding(0, dp(24), 0, dp(24))
            visibility = View.GONE
        }
        private val grid = android.widget.GridLayout(activity)
        private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        // 안쪽 목록을 끌 때 홈 화면이 대신 스크롤되지 않게 한다
        private val scroll = object : androidx.core.widget.NestedScrollView(activity) {
            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
                return super.onInterceptTouchEvent(ev)
            }
        }.apply {
            isNestedScrollingEnabled = false
            isVerticalScrollBarEnabled = false
            addView(content)
        }

        init {
            content.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(legend, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(sortButton)
            })
            // 개체가 많을 때만 검색창을 둔다. 몇 마리일 때는 한눈에 보여서 오히려 방해가 된다.
            if (activity.reptiles.size > PROFILE_SEARCH_THRESHOLD) {
                val layout = com.google.android.material.textfield.TextInputLayout(activity).apply { hint = "이름, 종, 모프로 찾기" }
                val input = com.google.android.material.textfield.TextInputEditText(layout.context).apply {
                    maxLines = 1
                    inputType = android.text.InputType.TYPE_CLASS_TEXT
                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: android.text.Editable?) {
                            query = s?.toString().orEmpty()
                            render()
                        }
                    })
                }
                layout.addView(input)
                content.addView(layout, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(4), dp(4), dp(4), 0) })
                content.dismissKeyboardOnOutsideTouch(input)
            }
            content.addView(emptyText)
            content.addView(grid, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            sortButton.setOnClickListener { view ->
                view.clickHaptic()
                // PopupMenu의 선택 동그라미는 48dp 칸 왼쪽에 붙어 오른쪽 여백이 남는다. 단일 선택 행은 양쪽 여백이 같다.
                val adapter = object : android.widget.ArrayAdapter<String>(activity, android.R.layout.simple_list_item_single_choice, profileSortLabels()) {
                    // 선택 동그라미 그림에 투명 여백(약 4dp)이 있어, 그만큼 오른쪽 안쪽 여백을 줄여야 눈에 보이는 양쪽 간격이 같다
                    override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                        super.getView(position, convertView, parent).apply { setPaddingRelative(paddingStart, paddingTop, paddingStart - dp(4), paddingBottom) }
                }
                val measureParent = android.widget.FrameLayout(activity)
                val contentWidth = (0 until adapter.count).maxOf { i ->
                    adapter.getView(i, null, measureParent).apply { measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED) }.measuredWidth
                }
                android.widget.ListPopupWindow(activity).apply {
                    anchorView = view
                    setAdapter(adapter)
                    setContentWidth(contentWidth + dp(16)) // 글자와 동그라미 사이 간격
                    setDropDownGravity(Gravity.END)
                    setBackgroundDrawable(androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.bg_popup_menu))
                    isModal = true
                    setOnItemClickListener { _, _, position, _ ->
                        if (profileSortMode != position) {
                            profileSortMode = position
                            activity.appSettings.profileSortMode = position
                            render()
                        }
                        dismiss()
                    }
                    show()
                    listView?.apply {
                        choiceMode = android.widget.ListView.CHOICE_MODE_SINGLE
                        setItemChecked(profileSortMode, true)
                    }
                }
            }
        }

        fun render() {
            sortButton.text = profileSortLabels()[profileSortMode]
            sortButton.contentDescription = "정렬: ${profileSortLabels()[profileSortMode]}, 눌러 변경"
            val words = query.trim()
            val reptiles = sortedProfiles().filter { reptile ->
                words.isEmpty() || listOf(reptile.name, reptile.species, reptile.morph).any { it.contains(words, ignoreCase = true) }
            }
            val pending = reptiles.map { hasPendingDietToday(it.id) }
            legend.text = if (pending.any { it }) "빨간 점은 오늘 식단을 아직 안 한 개체예요" else "프로필을 추가하거나 개체를 바꿀 수 있어요"
            emptyText.visibility = if (reptiles.isEmpty() && words.isNotEmpty()) View.VISIBLE else View.GONE
            val width = card.width - container.paddingStart - container.paddingEnd
            val columns = (width / dp(PROFILE_CELL_MIN_WIDTH_DP)).coerceAtLeast(3)
            grid.columnCount = columns
            fillProfileGrid(grid, width / columns, reptiles, pending, showAddCell = words.isEmpty(), beforeAction = ::close)
        }

        fun open() {
            render()
            if (container.indexOfChild(scroll) < 0) {
                container.removeAllViews()
                container.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            // 펼친 카드가 화면 안에 들어오도록 홈을 맨 위로 올리고, 하단바(또는 화면 끝) 위까지만 펼친다
            val homeScroll = generateSequence(card.parent as? View) { it.parent as? View }
                .firstOrNull { it is android.widget.ScrollView || it is androidx.core.widget.NestedScrollView }
            homeScroll?.scrollTo(0, 0)
            val cardBottom = IntArray(2).also(card::getLocationInWindow)[1] + card.height
            val bar = activity.binding.bottomNavWrapper
            val limit = minOf(
                homeScroll?.let { IntArray(2).also(it::getLocationInWindow)[1] + it.height } ?: Int.MAX_VALUE,
                bar?.let { IntArray(2).also(it::getLocationInWindow)[1] } ?: Int.MAX_VALUE,
            )
            content.measure(
                View.MeasureSpec.makeMeasureSpec(card.width - container.paddingStart - container.paddingEnd, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val wanted = content.measuredHeight + container.paddingTop + container.paddingBottom
            val target = wanted.coerceAtMost(limit - cardBottom - dp(CURTAIN_BOTTOM_GAP_DP)).coerceAtLeast(dp(CURTAIN_MIN_HEIGHT_DP))

            liftAboveSiblings()
            lifted.forEach { it.translationZ = dp(8).toFloat() }
            collapsedCardHeight = card.height
            reveal = 0f
            card.outlineProvider = revealOutline
            card.clipToOutline = true
            container.visibility = View.VISIBLE
            setHeight(target)
            card.overlay.remove(revealStroke)
            card.overlay.add(revealStroke)
            revealStroke.setBounds(0, 0, card.width, collapsedCardHeight + target) // 그리기는 보이는 높이만큼만 한다
            applyReveal()
            activity.binding.currentProfileSwitcher.stateDescriptionCompat("펼쳐짐")
            animateTo(1f, CURTAIN_OPEN_MS, CURTAIN_OPEN_INTERPOLATOR) {}
        }

        fun close() {
            if (closing) return
            closing = true
            curtain = null
            closingCurtain = this
            activity.currentFocus?.let { focused ->
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(focused.windowToken, 0)
                focused.clearFocus()
            }
            activity.binding.currentProfileSwitcher.stateDescriptionCompat(null)
            animateTo(0f, CURTAIN_CLOSE_MS, CURTAIN_CLOSE_INTERPOLATOR) {
                setHeight(0)
                card.overlay.remove(revealStroke)
                card.outlineProvider = originalOutlineProvider
                card.clipToOutline = originalClipToOutline
                scroll.alpha = 1f
                scroll.translationY = 0f
                container.visibility = View.GONE
                lifted.forEach { it.translationZ = 0f }
                lifted.clear()
                cardParams.bottomMargin = baseBottomMargin
                card.layoutParams = cardParams
                unclipped.forEach { it.clipChildren = true }
                unclipped.clear()
                dimmed.clear()
                if (closingCurtain === this) closingCurtain = null
                onClosed?.invoke()
            }
        }

        private fun setHeight(height: Int) {
            container.layoutParams = container.layoutParams.apply { this.height = height }
            cardParams.bottomMargin = baseBottomMargin - height
            card.layoutParams = cardParams
        }

        /** 펼친 정도만큼 카드 테두리를 늘이고, 목록은 살짝 위에서 내려오며 나타나게 한다. 레이아웃은 건드리지 않는다. */
        private fun applyReveal() {
            card.invalidateOutline()
            revealStroke.invalidateSelf()
            scroll.alpha = ((reveal - 0.15f) / 0.85f).coerceIn(0f, 1f)
            scroll.translationY = -dp(CURTAIN_CONTENT_SHIFT_DP) * (1f - reveal)
        }

        private fun animateTo(target: Float, duration: Long, interpolator: android.animation.TimeInterpolator, end: () -> Unit) {
            animator?.cancel()
            val from = reveal
            val fromDim = dimmed.firstOrNull()?.alpha ?: 1f
            val below = viewsBelowCard()
            val fromLevel = profileChevron.level
            val toLevel = if (target > 0f) 10000 else 0
            animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                this.duration = duration
                this.interpolator = interpolator
                addUpdateListener {
                    val t = it.animatedValue as Float
                    reveal = from + (target - from) * t
                    applyReveal()
                    // 개체를 골라 닫힐 때(onClosed 있음)는 아래 내용을 감춰 두었다가 선택 애니메이션이 차례로 띄운다
                    val hideBelow = target == 0f && onClosed != null
                    dimmed.forEach { view ->
                        val toDim = if (target > 0f) CURTAIN_DIM_ALPHA else if (hideBelow && view in below) 0f else 1f
                        view.alpha = fromDim + (toDim - fromDim) * t
                    }
                    profileChevron.level = (fromLevel + (toLevel - fromLevel) * t).toInt()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) end() }
                })
                start()
            }
        }

        /** 카드에서 홈 스크롤 내용까지 올라가며, 형제 뷰는 흐리게 하고 부모는 카드를 자르지 않게 한다. */
        private fun liftAboveSiblings() {
            var child: View = card
            var parent = card.parent as? android.view.ViewGroup
            while (parent != null && parent !is android.widget.ScrollView && parent !is androidx.core.widget.NestedScrollView) {
                lifted += child
                for (i in 0 until parent.childCount) parent.getChildAt(i).takeIf { it !== child }?.let(dimmed::add)
                if (parent.clipChildren) { parent.clipChildren = false; unclipped += parent }
                child = parent
                parent = parent.parent as? android.view.ViewGroup
            }
        }
    }

    private fun selectProfile(reptile: Reptile) {
        if (activity.selectedReptileId == reptile.id) return
        activity.selectedReptileId = reptile.id
        activity.appSettings.lastSelectedProfileId = reptile.id
        sweepNextTint = true
        renderDashboard()
        closingCurtain?.let { it.onClosed = ::playSelectionAnimation } ?: playSelectionAnimation()
    }

    /** 개체 선택 커튼의 격자. beforeAction은 칸을 누를 때 먼저 실행된다(커튼 닫기). */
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

    /** 커튼의 개체 칸: 동그란 사진(오늘 식단 미실시면 빨간 점) + 이름. reptile이 null이면 "프로필 추가" 칸. */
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
        val ripple = android.util.TypedValue()
        if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) setBackgroundResource(ripple.resourceId)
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
            // 선택 표시는 사진 둘레 원형 테두리. 선택 여부와 상관없이 같은 크기라 칸 높이가 흔들리지 않는다
            if (selected) setBackgroundResource(R.drawable.bg_profile_selected)
            addView(ImageView(context).also { bindProfilePhoto(it, reptile, showAddIcon = reptile == null) },
                android.widget.FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            if (pending) addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(activity.appColor(R.color.danger))
                    setStroke(dp(2), activity.appColor(R.color.surface_card))
                }
            }, android.widget.FrameLayout.LayoutParams(dp(14), dp(14), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(3), dp(3), 0) })
        }, LinearLayout.LayoutParams(dp(64), dp(64)))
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
            val records = runCatching {
                withContext(Dispatchers.IO) { activity.database.weightRecordDao().allForReptile(reptileId) }
            }.getOrNull() ?: return@launch
            if (activity.selectedReptileId != reptileId) return@launch
            val period = WeightChartPreferences.homePeriod(activity)
            val cutoff = period.cutoffEpochDay()
            val visibleRecords = records.filter { it.recordedAt >= cutoff }
            val values = visibleRecords.map { it.grams }
            val days = visibleRecords.map { it.recordedAt }
            val hasVisibleRecords = visibleRecords.isNotEmpty()
            activity.binding.weightPeriodLabel.text = period.displayName
            activity.binding.homeWeightChartContent.visibility = if (hasVisibleRecords) View.VISIBLE else View.INVISIBLE
            activity.binding.homeWeightChartEmpty.visibility = if (hasVisibleRecords) View.GONE else View.VISIBLE
            activity.binding.homeWeightChartEmpty.setWeightNumberText("${period.displayName} 기록 없음")
            activity.binding.weightChart.setValues(values, weightChartLabels(days), days)
            activity.binding.weightAxisLabels.setValues(values)
            if (hasVisibleRecords) activity.binding.homeWeightChartScroll.post { activity.binding.homeWeightChartScroll.fullScroll(View.FOCUS_RIGHT) }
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
        renderDashboard()
    }

    private fun setupActions() {
        activity.binding.selectedProfileDetailButton.setOnClickListener { view ->
            view.confirmHaptic()
            activity.selectedReptileId?.let(::openDetail)
        }
        activity.binding.currentProfileSwitcher.setOnClickListener { view ->
            view.clickHaptic()
            if (activity.reptiles.isEmpty()) openEditor(null) else toggleProfileCurtain()
        }
        activity.binding.weightDetailButton.setOnClickListener { view ->
            view.clickHaptic()
            openWeightHistory()
        }
        activity.binding.careScheduleButton.setOnClickListener { view ->
            view.clickHaptic()
            openCareSchedule()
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
    private fun openCareSchedule() {
        val reptileId = activity.selectedReptileId
        if (reptileId == null) {
            activity.showBriefToast(if (activity.reptiles.isEmpty()) "먼저 개체를 등록해 주세요" else "먼저 개체를 선택해 주세요")
            return
        }
        activity.startActivity(Intent(activity, CareScheduleActivity::class.java).putExtra(CareScheduleActivity.EXTRA_REPTILE_ID, reptileId))
    }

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
        private const val PROFILE_CELL_MIN_WIDTH_DP = 76
        private const val PRELOAD_PHOTO_LIMIT = 24
        private const val SELECT_ANIM_MS = 280L
        private const val SWEEP_ANIM_MS = 520L
        private const val CARD_STROKE_DP = 2
        private const val DETAIL_BUTTON_NIGHT_ALPHA = 102 // 약 40%
        private const val DETAIL_BUTTON_ALPHA = 51 // 약 20%: 글자 대비를 해치지 않을 만큼 연하게
        private const val SELECT_ANIM_FIRST_DELAY_MS = 80L
        private const val SELECT_ANIM_STAGGER_MS = 45L
        /** M3 바텀시트 최대 폭(640dp). 태블릿에서 칸 수를 이 폭 기준으로 센다. */
        private const val PROFILE_SEARCH_THRESHOLD = 8
        private const val CURTAIN_OPEN_MS = 340L
        private const val CURTAIN_CLOSE_MS = 260L
        /** 열기: 빠르게 펼쳐지다 끝에서 길게 감속. 닫기: 부드럽게 출발해 부드럽게 말려 들어간다 */
        private val CURTAIN_OPEN_INTERPOLATOR = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        private val CURTAIN_CLOSE_INTERPOLATOR = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
        private const val CURTAIN_CONTENT_SHIFT_DP = 12
        /** 커튼이 덮는 동안 나머지 홈 내용의 불투명도 */
        private const val CURTAIN_DIM_ALPHA = 0.3f
        private const val CURTAIN_TOUCH_NONE = 0
        private const val CURTAIN_TOUCH_SWALLOW = 1
        private const val CURTAIN_TOUCH_CARD = 2
        private const val CURTAIN_BOTTOM_GAP_DP = 12
        private const val CURTAIN_MIN_HEIGHT_DP = 160
    }
}

/** 화면 읽기에 펼침/접힘 상태를 알린다(API 30+). */
private fun View.stateDescriptionCompat(state: String?) = androidx.core.view.ViewCompat.setStateDescription(this, state)
