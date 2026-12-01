package com.kingzcheung.xime.ui.theme

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.hihonor.uikit.transparency.api.HnSceneType
import com.hihonor.uikit.transparency.api.HnVisualEffectLayout
import com.hihonor.uikit.transparency.api.HnWidgetSize
import com.hihonor.uikit.transparency.window.WindowBlurManager
import kotlin.math.roundToInt

/**
 * 位于键盘 `ComposeView` 正下方的原生荣耀液态玻璃分桶容器（Per-Layout Underlay Buckets）。
 *
 * 为什么必须按布局分桶（九键 / 26 键 / 数字 / 符号各一个独立子容器）：
 * 1. 荣耀 [HnVisualEffectLayout] 改变宽高时会在内部异步 `post` 重算材质，且跨大/小尺寸复用容易残留旧尺寸遮罩；
 * 2. 分桶后，每个布局的槽位只在首次出现时创建一次，切布局时仅切换桶容器的 `VISIBLE / GONE`，
 *    0 次重建 View、0 次宽高变形、0 次荣耀 SDK 重算，实现瞬切不卡且绝无残留小遮罩；
 * 3. `"chrome"` 桶专门用于候选字高亮、工具栏胶囊等跨布局常驻浮层，不随键盘主布局切换被隐藏。
 */
internal class HonorKeyGlassLayer(context: Context) : FrameLayout(context) {

    internal data class SlotRect(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val cornerRadiusPx: Float,
    )

    private class LayoutBucket(val container: FrameLayout) {
        val entries = LinkedHashMap<Any, SlotRect>(36)
        val views = ArrayList<HnVisualEffectLayout>(36)
        val appliedRadius = HashMap<HnVisualEffectLayout, Float>(36)
        var dirty = false
        /** 新建 HnVisualEffectLayout 后的暖机兜底帧数，避免荣耀 SDK 首次异步 post 前 1~2 帧透黑。 */
        var warmUpFrames = 0
    }

    private val buckets = LinkedHashMap<String, LayoutBucket>(6)
    private val layerOrigin = IntArray(2)
    private val warmUpRect = RectF()
    private val warmUpFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(62, 235, 240, 246)
    }
    private val warmUpStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.resources.displayMetrics.density.coerceAtLeast(1f)
        color = Color.argb(56, 255, 255, 255)
    }
    private var warmUpTickScheduled = false
    private val warmUpTick = Runnable {
        warmUpTickScheduled = false
        if (disposed) return@Runnable
        var anyRemaining = false
        for (bucket in buckets.values) {
            if (bucket.warmUpFrames > 0) {
                bucket.warmUpFrames--
                if (bucket.warmUpFrames > 0) anyRemaining = true
            }
        }
        invalidate()
        if (anyRemaining) {
            scheduleWarmUpTick()
        }
    }

    private var activeBucketKey: String = DEFAULT_BUCKET
    private var hostVisible = true
    private var overlaySuppressed = false
    private var currentStrength = LiquidGlassStrength.STANDARD
    private var anyDirty = false
    private var disposed = false

    private val preDrawListener = android.view.ViewTreeObserver.OnPreDrawListener {
        if (anyDirty && !disposed) {
            anyDirty = false
            val layoutChanged = syncVisibleBucketsNow()
            if (layoutChanged) {
                // 新建或调整了 HnVisualEffectLayout 的尺寸/位置：取消本次未完成测量的绘制，
                // 让 ViewRootImpl 在同一 VSync 内先 measure/layout 再绘制，消除新桶首帧闪黑。
                return@OnPreDrawListener false
            }
        }
        true
    }

    init {
        isClickable = false
        isLongClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = View.GONE
    }

    private fun scheduleWarmUpTick() {
        if (warmUpTickScheduled || disposed) return
        warmUpTickScheduled = true
        postOnAnimation(warmUpTick)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (disposed || !hostVisible || overlaySuppressed) return
        val bucket = buckets[activeBucketKey] ?: return
        if (bucket.warmUpFrames <= 0 || bucket.entries.isEmpty()) return
        getLocationInWindow(layerOrigin)
        val originX = layerOrigin[0]
        val originY = layerOrigin[1]
        for (rect in bucket.entries.values) {
            val left = (rect.left - originX).toFloat()
            val top = (rect.top - originY).toFloat()
            warmUpRect.set(left, top, left + rect.width, top + rect.height)
            val radius = rect.cornerRadiusPx.coerceAtMost(minOf(rect.width, rect.height) / 2f)
            canvas.drawRoundRect(warmUpRect, radius, radius, warmUpFillPaint)
            canvas.drawRoundRect(warmUpRect, radius, radius, warmUpStrokePaint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        super.onDetachedFromWindow()
    }

    /** 切换当前活跃的键盘布局桶（仅切 VISIBLE / GONE，不改任何子 View 尺寸）。 */
    fun setActiveBucket(bucketKey: String) {
        if (activeBucketKey == bucketKey) return
        activeBucketKey = bucketKey
        updateBucketVisibilities()
        val active = buckets[bucketKey]
        if (active != null && active.dirty) {
            anyDirty = true
            invalidate()
        }
    }

    /** 键盘整体显示/隐藏同步（onWindowShown / onWindowHidden）。 */
    fun setHostVisible(visible: Boolean) {
        if (hostVisible == visible) return
        hostVisible = visible
        updateBucketVisibilities()
        if (visible && !overlaySuppressed) {
            anyDirty = true
            invalidate()
        }
    }

    /** 覆盖面板（剪贴板/表情/尺寸调整）打开或玻璃关闭时立即压制隐藏，不留残影。 */
    fun setOverlaySuppressed(suppressed: Boolean) {
        if (overlaySuppressed == suppressed) return
        overlaySuppressed = suppressed
        updateBucketVisibilities()
        if (!suppressed && hostVisible) {
            anyDirty = true
            invalidate()
        }
    }

    /** 联动 CyIME 的「液态玻璃强度」三档（标准=跟随系统、加强=0.85、最强=1.0）。 */
    fun setStrength(strength: LiquidGlassStrength) {
        if (currentStrength == strength) return
        currentStrength = strength
        for (bucket in buckets.values) {
            for (i in 0 until bucket.views.size) {
                val view = bucket.views[i]
                HonorWindowBlur.updateEffectStrength(
                    layout = view,
                    strength = strength,
                    cornerRadiusPx = bucket.appliedRadius[view] ?: 0f,
                    blurMode = WindowBlurManager.BLUR_MODE_ONLY_SURFACE,
                )
            }
        }
    }

    /** 上报单个按键/胶囊在 IME 窗口坐标系中的视觉矩形与圆角。 */
    fun upsert(
        bucketKey: String,
        key: Any,
        windowLeft: Int,
        windowTop: Int,
        width: Int,
        height: Int,
        cornerRadiusPx: Float,
    ) {
        if (disposed || width <= 0 || height <= 0) {
            remove(bucketKey, key)
            return
        }
        val bucket = getOrCreateBucket(bucketKey)
        val next = SlotRect(windowLeft, windowTop, width, height, cornerRadiusPx)
        if (bucket.entries[key] == next) return
        bucket.entries[key] = next
        bucket.dirty = true
        anyDirty = true
        updateBucketVisibilities()
        invalidate()
    }

    /**
     * 按键离开组合树时注销条目。
     * 注意：如果是键盘主布局桶被切走（已不再是 [activeBucketKey]），桶本身已 GONE，
     * 不清空其已缓存的 [HnVisualEffectLayout] 视图，下次切回同布局直接瞬显零重算。
     */
    fun remove(bucketKey: String, key: Any) {
        val bucket = buckets[bucketKey] ?: return
        if (bucket.entries.remove(key) != null) {
            bucket.dirty = true
            if (bucketKey == CHROME_BUCKET || bucketKey == activeBucketKey) {
                anyDirty = true
                invalidate()
            }
        }
    }

    fun dispose() {
        disposed = true
        anyDirty = false
        warmUpTickScheduled = false
        removeCallbacks(warmUpTick)
        viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        for (bucket in buckets.values) {
            bucket.entries.clear()
            for (i in 0 until bucket.views.size) {
                HonorWindowBlur.clear(bucket.views[i])
            }
            bucket.views.clear()
            bucket.appliedRadius.clear()
            bucket.container.removeAllViews()
        }
        buckets.clear()
        removeAllViews()
        visibility = View.GONE
    }

    private fun getOrCreateBucket(bucketKey: String): LayoutBucket {
        buckets[bucketKey]?.let { return it }
        val container = FrameLayout(context).apply {
            isClickable = false
            isLongClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
        }
        val bucket = LayoutBucket(container)
        buckets[bucketKey] = bucket
        addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        return bucket
    }

    private fun updateBucketVisibilities() {
        val layerActive = !disposed && hostVisible && !overlaySuppressed && HonorWindowBlur.usableFor(context)
        var anyBucketVisible = false
        for ((key, bucket) in buckets) {
            val showBucket = layerActive &&
                (key == activeBucketKey || key == CHROME_BUCKET) &&
                (bucket.entries.isNotEmpty() || (key == activeBucketKey && bucket.views.isNotEmpty()))
            val nextVis = if (showBucket) View.VISIBLE else View.GONE
            if (bucket.container.visibility != nextVis) {
                bucket.container.visibility = nextVis
            }
            if (showBucket) anyBucketVisible = true
        }
        val nextLayerVis = if (anyBucketVisible) View.VISIBLE else View.GONE
        if (visibility != nextLayerVis) {
            visibility = nextLayerVis
        }
    }

    private fun syncVisibleBucketsNow(): Boolean {
        if (disposed || !hostVisible || overlaySuppressed) {
            updateBucketVisibilities()
            return false
        }
        if (!HonorWindowBlur.usableFor(context)) {
            visibility = View.GONE
            return false
        }
        getLocationInWindow(layerOrigin)
        val originX = layerOrigin[0]
        val originY = layerOrigin[1]

        var layoutChanged = false
        for ((key, bucket) in buckets) {
            if (key != activeBucketKey && key != CHROME_BUCKET) continue
            if (!bucket.dirty) continue
            bucket.dirty = false
            if (syncBucket(bucket, originX, originY, isChrome = key == CHROME_BUCKET)) {
                layoutChanged = true
            }
        }
        updateBucketVisibilities()
        return layoutChanged
    }

    private fun syncBucket(bucket: LayoutBucket, originX: Int, originY: Int, isChrome: Boolean): Boolean {
        if (!isChrome && bucket.entries.isEmpty() && bucket.views.isNotEmpty()) {
            // 刚切回已缓存的主布局桶时，旧组合项已被 onDispose 注销、新组合项的 onGloballyPositioned
            // 可能仍在同一帧排布中；保留已对齐的缓存视图，避免 1 帧闪烁。
            return false
        }
        var layoutChanged = false
        val maxSlots = if (isChrome) MAX_CHROME_SLOTS else MAX_LAYOUT_SLOTS
        val rects = ArrayList<SlotRect>(minOf(bucket.entries.size, maxSlots))
        for (rect in bucket.entries.values) {
            if (rects.size >= maxSlots) break
            rects.add(rect)
        }
        val existingCount = bucket.views.size
        val viewUsed = BooleanArray(existingCount)
        val assignedView = arrayOfNulls<HnVisualEffectLayout>(rects.size)

        // 第一轮：精确匹配位置与宽高，确保切回已缓存布局时 0 次 layoutParams 写入、0 次荣耀 SDK 重算。
        for (r in rects.indices) {
            val rect = rects[r]
            val localLeft = rect.left - originX
            val localTop = rect.top - originY
            for (v in 0 until existingCount) {
                if (viewUsed[v]) continue
                val lp = bucket.views[v].layoutParams as? LayoutParams ?: continue
                if (lp.width == rect.width && lp.height == rect.height &&
                    lp.leftMargin == localLeft && lp.topMargin == localTop
                ) {
                    viewUsed[v] = true
                    assignedView[r] = bucket.views[v]
                    break
                }
            }
        }
        // 第二轮：按相同宽高匹配，仅调整 margin，避免触发 HnVisualEffectLayout 跨尺寸重算。
        for (r in rects.indices) {
            if (assignedView[r] != null) continue
            val rect = rects[r]
            for (v in 0 until existingCount) {
                if (viewUsed[v]) continue
                val lp = bucket.views[v].layoutParams as? LayoutParams ?: continue
                if (lp.width == rect.width && lp.height == rect.height) {
                    viewUsed[v] = true
                    assignedView[r] = bucket.views[v]
                    break
                }
            }
        }
        // 第三轮：复用剩余空闲槽位，或按需新建。
        var fallbackCursor = 0
        for (r in rects.indices) {
            if (assignedView[r] != null) continue
            while (fallbackCursor < existingCount && viewUsed[fallbackCursor]) {
                fallbackCursor++
            }
            assignedView[r] = if (fallbackCursor < existingCount) {
                viewUsed[fallbackCursor] = true
                bucket.views[fallbackCursor++]
            } else {
                layoutChanged = true
                if (!isChrome) {
                    bucket.warmUpFrames = WARM_UP_FRAMES
                    scheduleWarmUpTick()
                }
                obtainBucketSlot(bucket, bucket.views.size)
            }
        }

        for (r in rects.indices) {
            val view = assignedView[r] ?: continue
            val rect = rects[r]
            val localLeft = rect.left - originX
            val localTop = rect.top - originY
            val lp = (view.layoutParams as? LayoutParams) ?: LayoutParams(rect.width, rect.height)
            if (lp.width != rect.width || lp.height != rect.height ||
                lp.leftMargin != localLeft || lp.topMargin != localTop
            ) {
                lp.width = rect.width
                lp.height = rect.height
                lp.leftMargin = localLeft
                lp.topMargin = localTop
                view.layoutParams = lp
                layoutChanged = true
            }
            val clampedCorner = rect.cornerRadiusPx.coerceAtMost(minOf(rect.width, rect.height) / 2f)
            if (bucket.appliedRadius[view] != clampedCorner) {
                HonorWindowBlur.updateCornerRadius(view, clampedCorner)
                bucket.appliedRadius[view] = clampedCorner
            }
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
            }
        }
        for (v in 0 until existingCount) {
            if (!viewUsed[v] && bucket.views[v].visibility != View.GONE) {
                bucket.views[v].visibility = View.GONE
            }
        }
        return layoutChanged
    }

    private fun obtainBucketSlot(bucket: LayoutBucket, index: Int): HnVisualEffectLayout? {
        if (index < bucket.views.size) return bucket.views[index]
        val created = HonorWindowBlur.createEffectLayout(
            context = context,
            cornerRadiusPx = 0f,
            widgetSize = HnWidgetSize.SMALL,
            sceneType = HnSceneType.IMMERSIVE,
            interactive = false,
            blurMode = WindowBlurManager.BLUR_MODE_ONLY_SURFACE,
            transparencyLevel = HonorWindowBlur.transparencyLevelFor(currentStrength),
        )?.apply {
            isClickable = false
            isLongClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } ?: return null
        bucket.views.add(created)
        bucket.container.addView(created, LayoutParams(0, 0))
        return created
    }

    companion object {
        const val DEFAULT_BUCKET = "default"
        const val CHROME_BUCKET = "chrome"
        private const val MAX_LAYOUT_SLOTS = 42
        private const val MAX_CHROME_SLOTS = 8
        private const val WARM_UP_FRAMES = 2
    }
}

internal val LocalHonorKeyGlassRegistry = staticCompositionLocalOf<HonorKeyGlassLayer?> { null }
internal val LocalHonorGlassBucket = staticCompositionLocalOf { HonorKeyGlassLayer.DEFAULT_BUCKET }

/**
 * 为不同几何结构的键盘分配独立荣耀液态玻璃桶键。
 *
 * 注意：九键拼音（T9Pinyin）、英文 26 键（English）、中文全键/假名（Chinese + layoutKind）与笔画
 * 共享 `KeyboardPage.Main(MainType.FULL)`，必须细分到各自独立桶，否则中英切换会强行缩放旧桶的
 * `HnVisualEffectLayout`，触发荣耀 SDK 异步重算卡顿并残留旧尺寸胶囊遮罩。
 */
internal fun honorGlassBucketKey(
    page: com.kingzcheung.xime.keyboard.KeyboardPage,
    keyboardState: com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState,
    layoutKind: com.kingzcheung.xime.settings.LayoutKind,
): String = when (page) {
    is com.kingzcheung.xime.keyboard.KeyboardPage.Panel -> "panel:${page.type.name}"
    is com.kingzcheung.xime.keyboard.KeyboardPage.Main -> {
        if (page.type == com.kingzcheung.xime.keyboard.MainType.FULL) {
            when (keyboardState) {
                is com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.Chinese -> "main:Chinese:${layoutKind.name}"
                else -> "main:${keyboardState::class.simpleName}"
            }
        } else {
            "main:${page.type.name}"
        }
    }
    else -> page.toString()
}

/**
 * 将按键/胶囊的视觉区域登记到 [HonorKeyGlassLayer] 对应布局桶。
 * 放在视觉缩进（padding）之后调用，确保原生液态玻璃键帽与 Compose 文本像素级对齐。
 */
internal fun Modifier.honorKeyGlassSlot(
    enabled: Boolean,
    cornerRadius: Dp,
    bucket: String? = null,
): Modifier = composed {
    val registry = LocalHonorKeyGlassRegistry.current
    if (!enabled || registry == null) return@composed this
    val bucketKey = bucket ?: LocalHonorGlassBucket.current
    val slotKey = remember(bucketKey) { Any() }
    val cornerPx = with(LocalDensity.current) { cornerRadius.toPx() }
    DisposableEffect(registry, bucketKey, slotKey) {
        onDispose { registry.remove(bucketKey, slotKey) }
    }
    this.onGloballyPositioned { coordinates ->
        if (!coordinates.isAttached) {
            registry.remove(bucketKey, slotKey)
            return@onGloballyPositioned
        }
        val bounds = coordinates.boundsInWindow()
        val width = bounds.width.roundToInt()
        val height = bounds.height.roundToInt()
        if (width > 0 && height > 0) {
            registry.upsert(bucketKey, slotKey, bounds.left.roundToInt(), bounds.top.roundToInt(), width, height, cornerPx)
        } else {
            registry.remove(bucketKey, slotKey)
        }
    }
}
