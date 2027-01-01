// COUI 17 对话框统一入口：把页面毛玻璃材质接到每一个确认/输入对话框上。
package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiResidentBottomSheet
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog

/**
 * 页面内对话框的统一封装：内部先取 [panelBlur]，拿到 COUI 17 材质就把透明底 + 模糊背景 +
 * 材质描边一起交给 [OverlayDialog]；拿不到（关模糊、页面没录 backdrop、系统不支持
 * RuntimeShader）时保持原来的实心面板，由 COUI 自己兜底。
 *
 * 为什么封装而不是每处手写三参：17 处对话框逐个补参容易漏，一处封装能让
 * DialogButtonBar 自动进入材质按钮形态（描边同时是按钮变材质的标记）。
 * 必须在页面组合里调用（CouiPage 的 overlays 槽），这样才读得到 LocalPageBackdrop；
 * COUI 会清空面板内容的 LocalMaterialBackdrop/LocalPopupMaterialBlur；本应用的
 * LocalPageBackdrop 仍指向原页面，不能在面板内拿它给子控件采样。
 */
@Composable
fun CouiOverlayDialog(
    show: Boolean,
    modifier: Modifier = Modifier,
    title: String? = null,
    summary: String? = null,
    onDismissRequest: (() -> Unit)? = null,
    customContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    CouiOverlayLifetime {
        OverlayDialog(
            show = show,
            modifier = modifier,
            title = title,
            summary = summary,
            onDismissRequest = onDismissRequest,
            backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
            materialStroke = blur != null,
            customContent = customContent,
            content = content,
        )
    }
}

/**
 * 底部面板统一封装（原版 U.sheet）：拖动条 + 可拖拽 + 滚动到顶继续下拉关闭 + 材质描边。
 *
 * 内容交给常驻面板 [CouiResidentBottomSheet]：面板打开时不再现场组合与测量，首帧只绘制。
 * 本组件须一直留在组合里，不能用 if (show) 包住；收起动画结束前不要移除。
 * 内容中需要跳页时，应先将 show 设为 false，再从 onDismissFinished 导航。
 */
@Composable
fun CouiBottomSheet(
    show: Boolean,
    title: String? = null,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    onDismissFinished: (() -> Unit)? = null,
    heightFraction: Float? = null,
    startAction: (@Composable () -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
    endAction: (@Composable () -> Unit)? = null,
    scrollContent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val blur = panelBlur(MaterialBlurDefaults::bottomSheet)
    CouiResidentBottomSheet(
        show = show,
        onDismiss = onDismiss,
        title = title,
        onDismissFinished = onDismissFinished,
        heightFraction = heightFraction,
        startAction = startAction,
        endAction = endAction,
        backgroundModifier = blur?.backgroundModifier ?: Modifier,
        backgroundColor = blur?.backgroundColor ?: io.github.suqi8.coui.kmp.layout.BottomSheetDefaults.backgroundColor(),
        materialStroke = blur != null,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .then(if (scrollContent) Modifier.verticalScroll(scrollState) else Modifier.fillMaxHeight())
                .padding(bottom = 24.dp),
        ) {
            if (!subtitle.isNullOrBlank()) {
                io.github.suqi8.coui.kmp.basic.Text(
                    text = subtitle,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyS,
                    color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary,
                )
            }
            content()
        }
    }
}
