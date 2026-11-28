package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.ui.theme.liquidGlassCap

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val PanelCategoryHeight = 32.dp
internal val PanelCategoryVerticalPadding = 4.dp

/** One content bar, like the clipboard filters: modes, scrollable categories, delete. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ExpressionPanelBar(
    textColor: Color, onDelete: () -> Unit,
    leadingTabs: @Composable RowScope.() -> Unit,
    onDeleteFace: (() -> Unit)? = null,
    categories: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().testTag("expression-controls").padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        leadingTabs()
        Box(Modifier.width(1.dp).height(16.dp).background(textColor.copy(alpha = .16f)))
        categories()
        val liquidExpr = com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn()
        val deleteCap = Modifier.clip(RoundedCornerShape(8.dp))
            .background(textColor.copy(alpha = if (liquidExpr) .06f else .12f))
        Box(Modifier.size(PanelCategoryHeight).testTag("expression-delete")
            .then(
                if (liquidExpr) Modifier.liquidGlassCap(deleteCap, 8.dp)
                else deleteCap
            )
            .combinedClickable(role = Role.Button, onClick = onDelete, onLongClick = onDeleteFace,
                onLongClickLabel = if (onDeleteFace != null) "删除整个颜文字" else null),
            contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.Backspace, "删除", Modifier.size(20.dp), tint = textColor)
        }
    }
}

@Composable
internal fun ExpressionTab(label: String, chosen: Boolean, textColor: Color, accentColor: Color,
    modifier: Modifier = Modifier, description: String = label, onClick: () -> Unit) {
    val liquidTab = chosen && com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn()
    val tabCap = Modifier.clip(RoundedCornerShape(8.dp))
        .background(if (chosen) accentColor.copy(alpha = if (liquidTab) .28f else .22f) else Color.Transparent)
    Box(modifier.heightIn(min = PanelCategoryHeight).widthIn(min = 28.dp)
        .then(
            if (liquidTab) Modifier.liquidGlassCap(tabCap, 8.dp)
            else tabCap
        )
        .semantics { selected = chosen; contentDescription = description }
        .clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 6.dp, vertical = PanelCategoryVerticalPadding),
        contentAlignment = Alignment.Center) {
        Text(label, color = textColor, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
    }
}

/** 表情、颜文字、符号面板“最近”为空时同一句式、同一颜色（主题字色的一半）。 */
@Composable
internal fun PanelEmptyHint(text: String, textColor: Color, modifier: Modifier = Modifier) {
    Box(modifier.testTag("panel-empty-hint"), contentAlignment = Alignment.Center) {
        Text(text, color = textColor.copy(alpha = .5f), fontSize = 14.sp)
    }
}
