package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFontFamily
import android.graphics.fonts.FontStyle as PlatformFontStyle
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.kingzcheung.xime.settings.KeyboardFontConfig
import java.io.File

/**
 * 字体管理器，管理键盘相关字体的加载和缓存。
 *
 * 字体路径查找规则：
 * 1. 绝对路径（以 / 开头）：从根目录找起，如 /fonts/myfont.ttf
 * 2. 相对路径（包含 / 但不以 / 开头）：相对于 rime/ 目录，如 fonts/myfont.ttf
 * 3. 仅文件名（不包含 /）：相对于 rime/ 目录查找，如 myfont.ttf
 */
object AppFonts {
    private const val TAG = "AppFonts"
    private const val CHAI_PUA_FONT = "ChaiPUA-0.2.7-snow.ttf"
    private const val GOOGLE_SANS_FONT = "fonts/GoogleSans.ttf"

    private var initialized = false
    private lateinit var assetManager: AssetManager
    private lateinit var filesDir: File
    private lateinit var rimeDir: File

    // 当前已加载的字体配置（用于跳过未变更的重复加载）
    private var loadedConfigHash: Int = 0

    /** ChaiPUA 字体，用于显示 CJK 扩展区字符（如五笔字根） */
    val chaiPuaTypeface: Typeface by lazy {
        Typeface.createFromAsset(assetManager, CHAI_PUA_FONT)
    }

    /** ChaiPUA FontFamily，用于 Compose Text */
    val chaiPuaFontFamily: FontFamily by lazy {
        FontFamily(Font(CHAI_PUA_FONT, assetManager))
    }

    /** Google Sans（覆盖拉丁字母与数字），汉字自动回退系统字体。 */
    private val googleSansTypeface: Typeface by lazy {
        if (!initialized) Typeface.DEFAULT
        else runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                buildGoogleSansTypeface(includeChaiPua = false)
            } else {
                Typeface.createFromAsset(assetManager, GOOGLE_SANS_FONT)
            }
        }.getOrElse {
            Log.w(TAG, "Failed to load Google Sans typeface", it)
            Typeface.DEFAULT
        }
    }

    /** Google Sans + ChaiPUA 回退链（英文/数字用 Google Sans，五笔字根用 ChaiPUA，汉字用系统字体）。 */
    private val googleSansWithChaiPuaTypeface: Typeface by lazy {
        if (!initialized) Typeface.DEFAULT
        else runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                buildGoogleSansTypeface(includeChaiPua = true)
            } else {
                chaiPuaTypeface
            }
        }.getOrElse {
            Log.w(TAG, "Failed to load Google Sans + ChaiPUA typeface", it)
            chaiPuaTypeface
        }
    }

    private val googleSansFontFamily: FontFamily by lazy {
        if (!initialized) FontFamily.Default
        else FontFamily(googleSansTypeface)
    }

    private val googleSansWithChaiPuaFontFamily: FontFamily by lazy {
        if (!initialized) FontFamily.Default
        else FontFamily(googleSansWithChaiPuaTypeface)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildGoogleSansTypeface(includeChaiPua: Boolean): Typeface {
        val weights = intArrayOf(
            PlatformFontStyle.FONT_WEIGHT_NORMAL,
            PlatformFontStyle.FONT_WEIGHT_MEDIUM,
            PlatformFontStyle.FONT_WEIGHT_SEMI_BOLD,
            PlatformFontStyle.FONT_WEIGHT_BOLD,
        )
        val gsBuilder = PlatformFontFamily.Builder(
            PlatformFont.Builder(assetManager, GOOGLE_SANS_FONT)
                .setWeight(weights[0])
                .setSlant(PlatformFontStyle.FONT_SLANT_UPRIGHT)
                .setFontVariationSettings("'wght' ${weights[0]}")
                .build()
        )
        for (i in 1 until weights.size) {
            gsBuilder.addFont(
                PlatformFont.Builder(assetManager, GOOGLE_SANS_FONT)
                    .setWeight(weights[i])
                    .setSlant(PlatformFontStyle.FONT_SLANT_UPRIGHT)
                    .setFontVariationSettings("'wght' ${weights[i]}")
                    .build()
            )
        }
        val builder = Typeface.CustomFallbackBuilder(gsBuilder.build())
        if (includeChaiPua) {
            val chaiFamily = PlatformFontFamily.Builder(
                PlatformFont.Builder(assetManager, CHAI_PUA_FONT).build()
            ).build()
            builder.addCustomFallback(chaiFamily)
        }
        return builder.setSystemFallback("sans-serif").build()
    }

    // ── 自定义字体缓存 ──
    // Typeface 用于 native Canvas 绘制（如 SwipeBubble）
    private var _keyTypeface: Typeface? = null
    private var _keyLabelTypeface: Typeface? = null
    private var _candidateTypeface: Typeface? = null
    private var _commentTypeface: Typeface? = null

    // FontFamily 用于 Compose Text（如 CandidateBar）
    private var _keyFontFamily: FontFamily? = null
    private var _keyLabelFontFamily: FontFamily? = null
    private var _candidateFontFamily: FontFamily? = null
    private var _commentFontFamily: FontFamily? = null

    // 粗体 Typeface 缓存（避免每次访问都新建）
    private var _keyFontTypeface: Typeface? = null

    /** 按键主字 Typeface */
    val keyTypeface: Typeface get() = _keyTypeface ?: googleSansTypeface
    /** 按键主字粗体 Typeface（用于编辑键盘方向标签等） */
    val keyFontTypeface: Typeface get() {
        val cached = _keyFontTypeface
        if (cached != null) return cached
        val created = Typeface.create(keyTypeface, Typeface.BOLD)
        _keyFontTypeface = created
        return created
    }
    /** 字根标签 Typeface */
    val keyLabelTypeface: Typeface get() = _keyLabelTypeface ?: googleSansWithChaiPuaTypeface
    /** 候选项 Typeface */
    val candidateTypeface: Typeface get() = _candidateTypeface ?: googleSansTypeface
    /** 注释 Typeface */
    val commentTypeface: Typeface get() = _commentTypeface ?: googleSansTypeface

    /** 按键主字 FontFamily */
    val keyFontFamily: FontFamily get() = _keyFontFamily ?: googleSansFontFamily
    /** 字根标签 FontFamily */
    val keyLabelFontFamily: FontFamily get() = _keyLabelFontFamily ?: googleSansWithChaiPuaFontFamily
    /** 候选项 FontFamily */
    val candidateFontFamily: FontFamily get() = _candidateFontFamily ?: googleSansFontFamily
    /** 注释 FontFamily */
    val commentFontFamily: FontFamily get() = _commentFontFamily ?: googleSansFontFamily

    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        assetManager = context.assets
        filesDir = context.filesDir
        rimeDir = File(filesDir, "rime")
    }

    /**
     * 加载自定义字体配置。
     * 在 KeysConfigHelper.loadConfig() 时调用，配置变更时也会重新调用。
     * 配置未变更时跳过重新解析（避免 reloadConfig 重复触发时反复加载大字体文件）。
     * 字体加载后缓存在内存中，后续直接使用缓存的 Typeface/FontFamily。
     */
    fun loadCustomFonts(config: KeyboardFontConfig) {
        if (!initialized) return
        val hash = config.hashCode()
        if (hash == loadedConfigHash) return
        loadedConfigHash = hash

        _keyTypeface = loadTypeface(config.keyFont)
        _keyLabelTypeface = loadTypeface(config.keyLabelFont)
        _candidateTypeface = loadTypeface(config.candidateFont)
        _commentTypeface = loadTypeface(config.commentFont)

        // 复用已解析的 Typeface 构造 FontFamily，避免同一字体文件被解析两次
        _keyFontFamily = loadFontFamily(config.keyFont, _keyTypeface)
        _keyLabelFontFamily = loadFontFamily(config.keyLabelFont, _keyLabelTypeface)
        _candidateFontFamily = loadFontFamily(config.candidateFont, _candidateTypeface)
        _commentFontFamily = loadFontFamily(config.commentFont, _commentTypeface)

        // 粗体缓存失效
        _keyFontTypeface = null

        Log.d(TAG, "Custom fonts loaded: key=${config.keyFont}, keyLabel=${config.keyLabelFont}, candidate=${config.candidateFont}, comment=${config.commentFont}")
    }

    /**
     * 解析字体路径为 File 对象。
     * 支持四种格式：
     * - 绝对路径（以 / 开头）：相对于应用数据根目录，如 /fonts/myfont.ttf → files/fonts/myfont.ttf
     * - rime/ 开头：相对于应用数据根目录，如 rime/fonts/myfont.ttf → files/rime/fonts/myfont.ttf
     * - 其他相对路径（包含 /）：相对于 rime/ 目录，如 fonts/myfont.ttf → files/rime/fonts/myfont.ttf
     * - 仅文件名（不包含 /）：仅在 rime/ 目录（配置文件同目录）查找
     */
    private fun resolveFontPath(fontPath: String): File {
        return when {
            fontPath.startsWith("/") -> File(filesDir, fontPath.removePrefix("/"))
            fontPath.startsWith("rime/") -> File(filesDir, fontPath)
            fontPath.contains("/") -> File(rimeDir, fontPath)
            else -> File(rimeDir, fontPath)
        }
    }

    /**
     * 加载 Typeface（用于 native Canvas）。
     * @return Typeface 或 null（文件不存在或加载失败）
     */
    private fun loadTypeface(fontPath: String): Typeface? {
        if (fontPath.isBlank()) return null
        val fontFile = resolveFontPath(fontPath)
        if (!fontFile.exists()) {
            Log.w(TAG, "Font file not found: ${fontFile.absolutePath}")
            return null
        }
        return try {
            Typeface.createFromFile(fontFile)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load typeface from ${fontFile.absolutePath}", e)
            null
        }
    }

    /**
     * 加载 FontFamily（用于 Compose Text）。
     * 优先复用已解析的 [typeface]，避免同一字体文件被重复解析。
     * @return FontFamily 或 null（文件不存在或加载失败）
     */
    private fun loadFontFamily(fontPath: String, typeface: Typeface?): FontFamily? {
        if (fontPath.isBlank()) return null
        if (typeface != null) return FontFamily(typeface)
        val fontFile = resolveFontPath(fontPath)
        if (!fontFile.exists()) {
            return null
        }
        return try {
            FontFamily(Typeface.createFromFile(fontFile))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load font family from ${fontFile.absolutePath}", e)
            null
        }
    }
}
