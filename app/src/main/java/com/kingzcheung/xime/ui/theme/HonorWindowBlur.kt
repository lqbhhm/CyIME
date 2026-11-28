package com.kingzcheung.xime.ui.theme

import android.content.Context
import android.graphics.Color
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import com.hihonor.uikit.transparency.api.HnGlassEffect
import com.hihonor.uikit.transparency.api.HnMaterialType
import com.hihonor.uikit.transparency.api.HnSceneType
import com.hihonor.uikit.transparency.api.HnVisualEffect
import com.hihonor.uikit.transparency.api.HnVisualEffectLayout
import com.hihonor.uikit.transparency.api.HnWidgetSize
import com.hihonor.uikit.transparency.api.IColorChangedReceiver
import com.hihonor.uikit.transparency.window.WindowBlurManager
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.platform.DeviceVendor
import com.kingzcheung.xime.util.FileLogger
import kotlin.math.roundToInt

/**
 * 荣耀 MagicOS 通透控件能力（HnVisualEffectLayout + HnGlassEffect + WindowBlurManager）适配层。
 *
 * - 通过系统扩展包 `androidhnext` 的整型资源 `launcher_transparency_mode == 3` 检测设备支持情况；
 * - 始终启用 `setFollowSystemSettings(true)` 且不显式覆盖材质/透明度，跟随系统液态玻璃 / 磨砂玻璃设置；
 * - 非荣耀设备或不支持的机型自动返回 false，不触发任何荣耀 SDK 调用。
 */
internal object HonorWindowBlur {
    private const val TAG = "HonorWindowBlur"
    private const val RES_PACKAGE_HN_EXT = "androidhnext"
    private const val RES_NAME_TRANSPARENCY_MODE = "launcher_transparency_mode"
    private const val TRANSPARENCY_MODE_SUPPORTED = 3

    @Volatile
    private var cachedSupported: Boolean? = null

    /** 设备是否支持荣耀通透控件能力（进程内缓存）。 */
    fun isSupported(context: Context): Boolean {
        if (AndroidPlatform.vendor != DeviceVendor.HONOR || !AndroidPlatform.windowBlur) return false
        cachedSupported?.let { return it }
        val supported = runCatching {
            val resources = context.applicationContext?.resources ?: context.resources
            val resId = resources.getIdentifier(RES_NAME_TRANSPARENCY_MODE, "integer", RES_PACKAGE_HN_EXT)
            val mode = if (resId != 0) resources.getInteger(resId) else -1
            val compat = runCatching {
                com.hihonor.uikit.hnmagicsystem.compatibility.TransparencyCompat.isSupportTransparencyView()
            }.getOrDefault(false)
            FileLogger.i(TAG, "Honor detect: resId=$resId mode=$mode compat=$compat")
            (resId != 0 && mode == TRANSPARENCY_MODE_SUPPORTED) || compat
        }.onFailure {
            FileLogger.w(TAG, "Honor transparency mode detection failed", it)
        }.getOrDefault(false)
        cachedSupported = supported
        return supported
    }

    /** 供单测覆盖设备支持状态，避免跨用例污染静态缓存。 */
    internal fun resetCacheForTest() {
        cachedSupported = null
    }

    /**
     * 当前是否可使用荣耀通透渲染。
     * 与 [SamsungWindowBlur.usableFor] 一致：系统省电模式下停用以节省 GPU。
     */
    fun usableFor(context: Context): Boolean = isSupported(context) &&
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode != true

    /** 按窗口角色选择荣耀控件尺寸：大面板用 BIG，悬浮条/气泡/弹窗菜单用 SMALL。 */
    fun widgetSizeForRole(role: String): HnWidgetSize = when (role) {
        "keyboard", "keyboard-left", "keyboard-right", "navigation" -> HnWidgetSize.BIG
        else -> HnWidgetSize.SMALL
    }

    /**
     * 创建一个已绑定 [HnGlassEffect] 与跨窗口模糊模式的 [HnVisualEffectLayout]。
     * 当 [transparencyLevel] < 0 时跟随系统设置；>= 0 时锁定液态玻璃并应用指定通透等级（0.0~1.0）。
     */
    fun createEffectLayout(
        context: Context,
        cornerRadiusPx: Float,
        widgetSize: HnWidgetSize = HnWidgetSize.BIG,
        sceneType: HnSceneType = HnSceneType.IMMERSIVE,
        interactive: Boolean = false,
        blurMode: Int = WindowBlurManager.BLUR_MODE_ONLY_SURFACE,
        adaptToBackground: Boolean = false,
        transparencyLevel: Float = -1f,
        colorChangedReceiver: IColorChangedReceiver? = null,
    ): HnVisualEffectLayout? = runCatching {
        HnVisualEffectLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
            val glassEffect = buildGlassEffect(
                widgetSize = widgetSize,
                sceneType = sceneType,
                interactive = interactive,
                adaptToBackground = adaptToBackground,
                transparencyLevel = transparencyLevel,
                colorChangedReceiver = colorChangedReceiver,
            )
            setVisualEffect(glassEffect)
            setRadius(cornerRadiusPx.roundToInt().coerceAtLeast(0))
            if (blurMode != WindowBlurManager.BLUR_MODE_NONE) {
                // WindowBlurManager.setWindowBlur 内部按 View instanceof IStylable 分发，
                // 但公开 API 的 HnVisualEffectLayout 未实现 IStylable，实现 IStylable 的是 HnVisualEffect。
                // 这里直接对 glassEffect 下发跨窗口模糊参数，并在 attach 后再同步一次确保生效。
                applyWindowBlurToEffect(glassEffect, blurMode)
                WindowBlurManager.setWindowBlur(blurMode, this)
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        (visualEffect)?.let { applyWindowBlurToEffect(it, blurMode) }
                    }
                    override fun onViewDetachedFromWindow(v: View) = Unit
                })
            }
        }
    }.onFailure {
        FileLogger.w(TAG, "Failed to create HnVisualEffectLayout", it)
    }.getOrNull()

    fun buildGlassEffect(
        widgetSize: HnWidgetSize = HnWidgetSize.SMALL,
        sceneType: HnSceneType = HnSceneType.IMMERSIVE,
        interactive: Boolean = false,
        adaptToBackground: Boolean = false,
        transparencyLevel: Float = -1f,
        colorChangedReceiver: IColorChangedReceiver? = null,
    ): HnGlassEffect = HnGlassEffect().apply {
        if (transparencyLevel >= 0f) {
            setFollowSystemSettings(false)
            setMaterialType(HnMaterialType.LIQUID_GLASS)
            setTransparencyLevel(transparencyLevel.coerceIn(0f, 1f))
        } else {
            setFollowSystemSettings(true)
        }
        setSceneType(sceneType)
        setWidgetSize(widgetSize)
        setInteractive(interactive)
        setAdaptToBackground(adaptToBackground)
        if (colorChangedReceiver != null) {
            addColorChangedReceiver(colorChangedReceiver)
        }
    }

    /** 按「液态玻璃强度」三档映射荣耀通透等级：标准跟随系统，加强 0.85，最强 1.0。 */
    fun transparencyLevelFor(strength: LiquidGlassStrength): Float = when (strength) {
        LiquidGlassStrength.STANDARD -> -1f
        LiquidGlassStrength.STRONG -> 0.85f
        LiquidGlassStrength.STRONGEST -> 1.0f
    }

    /** 动态切换已有 [HnVisualEffectLayout] 的通透强度（复用池切档位时免重建 View）。 */
    fun updateEffectStrength(
        layout: HnVisualEffectLayout,
        strength: LiquidGlassStrength,
        cornerRadiusPx: Float,
        blurMode: Int = WindowBlurManager.BLUR_MODE_ONLY_SURFACE,
    ) {
        runCatching {
            val nextEffect = buildGlassEffect(
                widgetSize = HnWidgetSize.SMALL,
                sceneType = HnSceneType.IMMERSIVE,
                interactive = false,
                transparencyLevel = transparencyLevelFor(strength),
            )
            layout.setVisualEffect(nextEffect)
            layout.setRadius(cornerRadiusPx.roundToInt().coerceAtLeast(0))
            if (blurMode != WindowBlurManager.BLUR_MODE_NONE) {
                applyWindowBlurToEffect(nextEffect, blurMode)
            }
        }.onFailure {
            FileLogger.w(TAG, "Failed to update Honor effect strength", it)
        }
    }

    /**
     * 将 [WindowBlurManager] 的 blurMode 映射到 [HnVisualEffect]（实现了 IStylable）的
     * `setWindowBlur(IStylable, isLayer, isLayerBackdrop, isContentView)`。
     */
    private fun applyWindowBlurToEffect(effect: HnVisualEffect, blurMode: Int) {
        val isLayer: Boolean
        val isLayerBackdrop: Boolean
        val isContentView: Boolean
        when (blurMode) {
            WindowBlurManager.BLUR_MODE_ONLY_VIEW -> {
                isLayer = true; isLayerBackdrop = false; isContentView = false
            }
            WindowBlurManager.BLUR_MODE_ONLY_SURFACE -> {
                isLayer = false; isLayerBackdrop = true; isContentView = false
            }
            WindowBlurManager.BLUR_MODE_MIX -> {
                isLayer = true; isLayerBackdrop = true; isContentView = false
            }
            WindowBlurManager.BLUR_MODE_CONTENT_VIEW -> {
                isLayer = true; isLayerBackdrop = false; isContentView = true
            }
            WindowBlurManager.BLUR_MODE_CONTENT_SURFACE -> {
                isLayer = false; isLayerBackdrop = true; isContentView = true
            }
            else -> {
                isLayer = false; isLayerBackdrop = false; isContentView = false
            }
        }
        runCatching {
            effect.setWindowBlur(effect, isLayer, isLayerBackdrop, isContentView)
        }.onFailure {
            FileLogger.w(TAG, "Failed to apply window blur to HnVisualEffect (mode=$blurMode)", it)
        }
    }

    fun updateCornerRadius(layout: HnVisualEffectLayout?, cornerRadiusPx: Float) {
        layout ?: return
        runCatching {
            layout.setRadius(cornerRadiusPx.roundToInt().coerceAtLeast(0))
        }.onFailure {
            FileLogger.w(TAG, "Failed to update Honor visual effect corner radius", it)
        }
    }

    fun clear(layout: HnVisualEffectLayout?) {
        layout ?: return
        runCatching {
            layout.visualEffect?.let { effect ->
                applyWindowBlurToEffect(effect, WindowBlurManager.BLUR_MODE_NONE)
                effect.clearColorChangedReceiver()
            }
            WindowBlurManager.setWindowBlur(WindowBlurManager.BLUR_MODE_NONE, layout)
            layout.setVisualEffect(null)
        }.onFailure {
            FileLogger.w(TAG, "Failed to clear Honor visual effect", it)
        }
    }
}
