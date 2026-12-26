package io.weave.client.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared geometry for the Android surface. Keeping these values in one place prevents each
 * screen from slowly inventing a different card radius or touch target.
 */
internal object WeaveUiTokens {
    val screenHorizontal: Dp = 20.dp
    val screenTop: Dp = 16.dp
    val compactTitleHeight: Dp = 50.dp
    /** How far a list page's large title rises into that space, to sit level with the other tabs. */
    val largeTitleRise: Dp = 35.dp
    val screenBottom: Dp = 22.dp
    val sectionGap: Dp = 16.dp
    /** Four corner steps, and nothing in between: small parts, controls, cards, sheets and dialogs. */
    val radiusSmall: Dp = 12.dp
    val radiusMedium: Dp = 16.dp
    val radiusLarge: Dp = 20.dp
    val radiusSheet: Dp = 28.dp
    val panelRadius: Dp = radiusLarge
    val compactPanelRadius: Dp = radiusLarge
    val navigationRadius: Dp = radiusSheet
    val navigationHeight: Dp = 64.dp
    val navigationItemHeight: Dp = 52.dp
    // On tablets and in landscape the pages and the dock keep a phone-like reading width instead
    // of stretching cards and rows across the whole screen.
    val contentMaxWidth: Dp = 720.dp
    val dockMaxWidth: Dp = 560.dp
    // Header actions are tappable on their own, so they meet the 48dp accessibility minimum.
    val headerActionSize: Dp = 48.dp
    /** The visible disc inside that target. */
    val headerActionDisc: Dp = 42.dp
    /** How far the target reaches past the disc; taken off a margin so the disc itself lines up. */
    val headerActionSlack: Dp = (headerActionSize - headerActionDisc) / 2
    // Shallow hardware shadows for panels; only the hero/dock float higher. No backdrop blur,
    // animated shaders or moving light sources are added to the scrolling list.
    val panelElevation: Dp = 1.5.dp
    val heroElevation: Dp = 4.dp
    val navigationElevation: Dp = 8.dp
    val panelBorderWidth: Dp = 0.5.dp

    /** Material minimum for anything a finger can hit, including rows with a nested switch. */
    val minTouchTarget: Dp = 48.dp
    /** Settings and list rows keep two lines of copy comfortably above the touch minimum. */
    val rowMinHeight: Dp = 56.dp
    val rowHorizontal: Dp = 16.dp
    val rowVertical: Dp = 12.dp
    /** A row's plain leading glyph, and the space before its text. */
    val rowIconBox: Dp = 24.dp
    val rowIconGap: Dp = 14.dp
    /** Leading icon container used by cards and empty states. */
    val iconTile: Dp = 36.dp
    val iconTileRadius: Dp = radiusSmall
    val iconSize: Dp = 20.dp
    /** Primary actions inside a card: compact, but still well above the touch minimum. */
    val actionHeight: Dp = 52.dp
    val actionRadius: Dp = radiusMedium
    val cardPadding: Dp = 18.dp
    /** Text that stands free on the page sits a little inside the rounded cards around it. */
    val sectionLabelHorizontal: Dp = 24.dp
    val itemGap: Dp = 10.dp
    /** Between the cards of a list: every row is a card of its own. */
    val listGap: Dp = 8.dp
    val evidenceTileRadius: Dp = radiusSmall
    val evidenceMeterHeight: Dp = 5.dp

    /** The connection capsule pinned above the navigation dock on Home. */
    val capsuleHeight: Dp = 64.dp
    val capsuleHorizontal: Dp = 20.dp
    val capsuleButton: Dp = 48.dp
    /** Height of the woven status line under the headline. */
    val weaveMinHeight: Dp = 128.dp
    val weaveMaxHeight: Dp = 400.dp
}
