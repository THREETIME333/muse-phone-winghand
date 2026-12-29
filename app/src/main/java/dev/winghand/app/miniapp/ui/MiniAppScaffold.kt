package dev.winghand.app.miniapp.ui

import androidx.compose.foundation.background
import dev.winghand.app.ui.components.WinghandSheet
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.winghand.app.R
import dev.winghand.app.core.miniapp.Suggestion
import dev.winghand.app.ui.components.BarIconButton
import dev.winghand.app.ui.components.ButtonKind
import dev.winghand.app.ui.components.ButtonSize
import dev.winghand.app.ui.components.WinghandButton
import dev.winghand.app.ui.components.TopBar
import dev.winghand.app.ui.theme.WinghandIcons
import dev.winghand.app.ui.theme.WinghandShapes
import dev.winghand.app.ui.theme.WinghandSize
import dev.winghand.app.ui.theme.WinghandTheme
import dev.winghand.app.ui.theme.WinghandType

/**
 * 小应用页菜单里的一项。版本、数据来源、变化记录、导出、放到桌面、钉到胶囊、删除（设计稿 §8.1）
 * 由后面的任务各自加进 [dev.winghand.app.miniapp.MiniAppActivity] 的菜单列表；一项都没有时不显示 ⋯。
 * [destructive] 为真时（删除）文字和图标用出错红。
 */
data class MiniAppMenuItem(
    val label: String,
    val icon: ImageVector,
    val tag: String,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * 小应用页的外框（设计稿 §8.1、§11.5）：顶栏是名字、「问 Winghand」「改一改」和菜单；
 * 有待看的改进建议时一条「Winghand 建议：…」带「好的」「不用」；下面是页面。
 */
@Composable
fun MiniAppScaffold(
    title: String,
    suggestion: Suggestion?,
    menu: List<MiniAppMenuItem>,
    onBack: () -> Unit,
    onAsk: () -> Unit,
    onEdit: () -> Unit,
    onAccept: (Suggestion) -> Unit,
    onDismiss: (Suggestion) -> Unit,
    content: @Composable () -> Unit,
) {
    val c = WinghandTheme.colors
    Column(Modifier.fillMaxSize().background(c.bg)) {
        TopBar(
            title = title,
            left = WinghandIcons.Back,
            onLeft = onBack,
            leftLabel = stringResource(R.string.back),
            right = {
                BarIconButton(WinghandIcons.Message, stringResource(R.string.miniapp_ask_winghand), onAsk)
                BarIconButton(WinghandIcons.Edit, stringResource(R.string.miniapp_edit), onEdit)
                if (menu.isNotEmpty()) MoreMenu(menu)
            },
        )
        if (suggestion != null) SuggestionStrip(suggestion, onAccept, onDismiss)
        Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().imePadding()) { content() }
    }
}

@Composable
private fun SuggestionStrip(s: Suggestion, onAccept: (Suggestion) -> Unit, onDismiss: (Suggestion) -> Unit) {
    val c = WinghandTheme.colors
    Row(
        Modifier.fillMaxWidth().background(c.accentSoft).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp).testTag("miniapp-suggestion"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.miniapp_suggestion, s.text), Modifier.weight(1f), style = WinghandType.Caption, color = c.ink, maxLines = 3)
        WinghandButton(stringResource(R.string.miniapp_suggestion_no), { onDismiss(s) }, kind = ButtonKind.Text, size = ButtonSize.Small)
        WinghandButton(stringResource(R.string.miniapp_suggestion_yes), { onAccept(s) }, size = ButtonSize.Small)
    }
}

@Composable
private fun MoreMenu(items: List<MiniAppMenuItem>) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarIconButton(WinghandIcons.More, stringResource(R.string.more), { open = true })
        DropdownMenu(open, { open = false }) {
            items.forEach { item ->
                val tint = if (item.destructive) WinghandTheme.colors.bad else WinghandTheme.colors.ink
                DropdownMenuItem(
                    text = { Text(item.label, style = WinghandType.Body, color = tint) },
                    onClick = { open = false; item.onClick() },
                    leadingIcon = { Icon(item.icon, null, Modifier.size(WinghandSize.Icon), tint = tint) },
                    modifier = Modifier.testTag(item.tag),
                )
            }
        }
    }
}

/**
 * 管理页（数据来源、版本、变化记录）共用的底部面板：顶上一行标题，下面的内容在面板里上下滑，标题不动。
 * [tag] 是面板内容的测试标签。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiniAppSheet(title: String, tag: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = WinghandTheme.colors
    WinghandSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp).testTag(tag)) {
            Text(title, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = WinghandType.Title, color = c.ink)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
        }
    }
}
