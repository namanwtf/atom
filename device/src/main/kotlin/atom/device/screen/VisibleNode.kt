package atom.device.screen

/**
 * What one visible node of the app in front shows, for tools that look for a control by its view id or its words
 * (see [UiController.visibleNodes]). [text] is null for a hint or a password; [clickable] is true when the node or
 * one of its ancestors takes clicks. Plain data: no live node is kept.
 */
internal data class VisibleNode(
    val viewId: String?,
    val text: String?,
    val description: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val enabled: Boolean,
    val box: Box,
)
