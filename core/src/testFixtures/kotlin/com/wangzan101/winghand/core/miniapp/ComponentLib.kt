package dev.winghand.app.core.miniapp

/**
 * 随 APK 带的小应用组件库（设计稿 §8.2）的契约：版本号对应 `https://lib.winghand.local/<版本>/` 下的 winghand-ui.js、winghand-ui.css，
 * [TAGS] 是这一版定义的全部自定义元素。小应用界面只该用这些标签；内置技能 miniapp-authoring 的例子按它检查。
 */
object ComponentLib {
    const val VERSION = 1

    val TAGS: Set<String> = setOf(
        "winghand-list",
        "winghand-form",
        "winghand-stat",
        "winghand-chart",
        "winghand-checklist",
        "winghand-calendar",
        "winghand-empty",
        "winghand-ask",
        "winghand-run",
        "winghand-source-badge",
    )
}
