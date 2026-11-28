package com.kingzcheung.xime.ui.theme

import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hihonor.uikit.transparency.api.HnVisualEffectLayout
import com.hihonor.uikit.transparency.api.HnWidgetSize
import com.hihonor.uikit.transparency.window.WindowBlurManager

/**
 * 荣耀通透控件 Compose 容器（封装 [HnVisualEffectLayout]）。
 *
 * - 当设备不支持荣耀通透能力或 [enabled] 为 false 时，直接退化为普通 [Box]，不创建任何原生 View；
 * - 当支持并开启时，在 [HnVisualEffectLayout] 内挂载透明背景的 [ComposeView]，严格满足荣耀文档
 *   「视觉效果绘制在子 View 下方、子 View 背景需为透明」的层级要求，并通过 [rememberCompositionContext]
 *   无缝继承父级 CompositionLocal（主题配色、输入法偏好等）。
 */
@Composable
internal fun HonorGlassContainer(
    enabled: Boolean,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    widgetSize: HnWidgetSize = HnWidgetSize.SMALL,
    interactive: Boolean = false,
    blurMode: Int = WindowBlurManager.BLUR_MODE_ONLY_SURFACE,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val active = enabled && remember(context) { HonorWindowBlur.usableFor(context) }
    if (!active) {
        Box(modifier) { content() }
        return
    }
    val parentComposition = rememberCompositionContext()
    val currentContent by rememberUpdatedState(content)
    val cornerRadiusPx = with(LocalDensity.current) { cornerRadius.toPx() }

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val composeChild = ComposeView(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                setBackgroundColor(AndroidColor.TRANSPARENT)
                setParentCompositionContext(parentComposition)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setContent { currentContent() }
            }
            val effectLayout = HonorWindowBlur.createEffectLayout(
                context = viewContext,
                cornerRadiusPx = cornerRadiusPx,
                widgetSize = widgetSize,
                interactive = interactive,
                blurMode = blurMode,
            )
            if (effectLayout != null) {
                effectLayout.layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                effectLayout.addView(composeChild)
                effectLayout
            } else {
                composeChild
            }
        },
        update = { view ->
            if (view is HnVisualEffectLayout) {
                HonorWindowBlur.updateCornerRadius(view, cornerRadiusPx)
            }
        },
        onRelease = { view ->
            if (view is HnVisualEffectLayout) {
                HonorWindowBlur.clear(view)
                for (i in 0 until view.childCount) {
                    (view.getChildAt(i) as? ComposeView)?.disposeComposition()
                }
            } else if (view is ComposeView) {
                view.disposeComposition()
            }
        },
    )
}

/**
 * 当前是否应使用荣耀原生液态玻璃键帽（玻璃开 + 液态玻璃开 + 荣耀通透可用 + 存在底层复用池）。
 * 若用户设置了不透明的背景图片（「我的图片」/ 图片主题），背景图绘制在 ComposeView 内会遮住底层 Underlay，
 * 此时自动返回 false，交回 CyIME 的 AGSL 凸透镜（LiquidLensShader）直接对图片做桌面同款折射与色散。
 */
@Composable
internal fun honorNativeLiquidKeysActive(frostedGlassEnabled: Boolean): Boolean {
    if (!frostedGlassEnabled || LocalHonorKeyGlassRegistry.current == null) return false
    val backdrop = LocalSharedKeyboardBackdrop.current
    if (backdrop != null && backdrop.image != null && backdrop.opacity >= 0.99f) return false
    val context = LocalContext.current
    return LiquidGlass.enabled(context) && remember(context) { HonorWindowBlur.usableFor(context) }
}

