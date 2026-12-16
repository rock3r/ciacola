package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import org.jetbrains.jewel.ui.component.ActionButton
import org.jetbrains.jewel.ui.component.DefaultSplitButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.OutlinedSplitButton
import org.jetbrains.jewel.ui.component.SelectableIconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.component.ToggleableIconButton
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * [clipDisabledFilter] keeps the disabled filter of every Jewel control that Studio uses close to
 * the control, and it changes nothing on screen.
 *
 * The filter turns transparent pixels into transparent pixels, so a filter that runs over the whole
 * window leaves no trace in the pixels. This test reads the layout tree instead. It finds each
 * `disabledAppearance` draw modifier and the nearest clip around it, and checks that the clip lies
 * inside the control's bounds plus [DisabledFilterClipOutset]. Skia runs the filter over exactly that
 * clip.
 */
@OptIn(ExperimentalTestApi::class)
class DisabledFilterClipTest {

    @Test
    fun everyDisabledFilterIsClippedToItsControl() {
        for (dark in listOf(true, false)) runComposeUiTest {
            setContent { Controls(dark = dark, enabled = false, clip = true) }
            waitForIdle()
            val filters = disabledFilters()
            assertEquals(ControlTags.size, filters.size, "one disabled filter per control (dark=$dark): $filters")
            for (filter in filters) {
                val control = ControlTags.map { it to bounds(it) }.firstOrNull { (_, b) -> b.encloses(filter.drawn) }
                    ?: fail("No control contains the disabled filter at ${filter.drawn}")
                val clip = filter.clip ?: fail("${control.first}: the disabled filter has no clip, so it covers the window")
                assertTrue(
                    control.second.inflate(outsetPx() + 0.5f).encloses(clip),
                    "${control.first}: the filter clip $clip reaches outside the control ${control.second}",
                )
            }
        }
    }

    @Test
    fun withoutTheClipTheFilterCoversTheWindow() = runComposeUiTest {
        // Proves that the probe sees the problem: plain Jewel controls leave the filter unclipped.
        setContent { Controls(dark = true, enabled = false, clip = false) }
        waitForIdle()
        val filters = disabledFilters()
        assertEquals(ControlTags.size, filters.size)
        assertTrue(filters.all { it.clip == null }, "no clip expected without clipDisabledFilter: $filters")
    }

    @Test
    fun theClipChangesNoPixel() {
        for (dark in listOf(true, false)) for (enabled in listOf(true, false)) {
            val focusTag = if (enabled) "outlined-split" else null
            val clipped = render(dark, enabled, clip = true, focusTag)
            val plain = render(dark, enabled, clip = false, focusTag)
            assertEquals(plain.size, clipped.size)
            val changed = plain.indices.count { plain[it] != clipped[it] }
            assertEquals(0, changed, "pixels changed by the clip (dark=$dark, enabled=$enabled)")
        }
    }

    @Test
    fun aFocusRingDrawnOutsideTheControlStaysWhole() {
        // The split button draws its focus ring outside its bounds; the outset must keep it.
        for (dark in listOf(true, false)) {
            val focused = render(dark, enabled = true, clip = true, focusTag = "outlined-split")
            val unfocused = render(dark, enabled = true, clip = true, focusTag = null)
            assertTrue(focused.indices.any { focused[it] != unfocused[it] }, "the focus ring is drawn (dark=$dark)")
            assertEquals(
                render(dark, enabled = true, clip = false, focusTag = "outlined-split").toList(),
                focused.toList(),
                "the focus ring looks the same with the clip (dark=$dark)",
            )
        }
    }

    private fun render(dark: Boolean, enabled: Boolean, clip: Boolean, focusTag: String?): IntArray {
        var pixels = IntArray(0)
        runComposeUiTest {
            setContent { Controls(dark = dark, enabled = enabled, clip = clip) }
            waitForIdle()
            if (focusTag != null) onNodeWithTag(focusTag).requestFocus()
            waitForIdle()
            pixels = onNode(isRoot()).captureToImage().toPixelMap().buffer
        }
        return pixels
    }

    /** One disabled filter: the area its layer draws, and the nearest clip around it (null: none). */
    private data class DisabledFilter(val drawn: Rect, val clip: Rect?)

    private fun ComposeUiTest.outsetPx(): Float = with(density) { DisabledFilterClipOutset.toPx() }

    private fun ComposeUiTest.bounds(tag: String): Rect =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** Every `disabledAppearance` modifier on screen, found by walking the whole layout tree. */
    private fun ComposeUiTest.disabledFilters(): List<DisabledFilter> {
        val root = onNode(isRoot()).fetchSemanticsNode().layoutInfo
        val outset = outsetPx()
        return allLayouts(root).flatMap { layout ->
            val infos = layout.getModifierInfo()
            infos.withIndex().filter { (_, info) -> info.isDisabledAppearance() }.map { (index, info) ->
                DisabledFilter(info.coordinates.boundsInRoot(), nearestClip(layout, infos.take(index), outset))
            }
        }
    }

    /**
     * [layout] and every layout below it. A chevron icon has no semantics, so the semantics tree
     * cannot reach it. Compose has no public API for a layout's children, so this reads them by
     * reflection; the count assertions above fail if that stops working.
     */
    private fun allLayouts(layout: LayoutInfo): List<LayoutInfo> {
        val getter = layout.javaClass.methods.first { it.name.startsWith("getChildren$") && it.parameterCount == 0 }
        @Suppress("UNCHECKED_CAST")
        val children = getter.invoke(layout) as List<LayoutInfo>
        return listOf(layout) + children.flatMap(::allLayouts)
    }

    /** The nearest clip that encloses a draw modifier, from [before] (same node) up to the root. */
    private fun nearestClip(layout: LayoutInfo, before: List<ModifierInfo>, outset: Float): Rect? {
        before.asReversed().firstNotNullOfOrNull { it.clipRect(outset) }?.let { return it }
        var parent: LayoutInfo? = layout.parentInfo
        while (parent != null) {
            parent.getModifierInfo().asReversed().firstNotNullOfOrNull { it.clipRect(outset) }?.let { return it }
            parent = parent.parentInfo
        }
        return null
    }

    /** The rectangle this modifier clips its content to, or null when it does not clip. */
    private fun ModifierInfo.clipRect(outset: Float): Rect? = when {
        modifier == ClipDisabledFilterElement -> coordinates.boundsInRoot().inflate(outset)
        modifier.javaClass.simpleName == "GraphicsLayerElement" && modifier.readField("clip") == true ->
            coordinates.boundsInRoot()
        else -> null
    }

    /** `disabledAppearance` is a `drawWithContent` whose lambda is declared in Jewel's DisabledAppearance.kt. */
    private fun ModifierInfo.isDisabledAppearance(): Boolean =
        modifier.javaClass.simpleName == "DrawWithContentElement" &&
            modifier.javaClass.declaredFields.any { field ->
                field.isAccessible = true
                field.get(modifier)?.javaClass?.name?.startsWith("org.jetbrains.jewel.ui.DisabledAppearanceKt") == true
            }

    private fun Rect.encloses(other: Rect): Boolean =
        other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

    private fun Any.readField(name: String): Any? =
        javaClass.declaredFields.firstOrNull { it.name == name }?.let { it.isAccessible = true; it.get(this) }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun Controls(dark: Boolean, enabled: Boolean, clip: Boolean) {
        fun Modifier.maybeClip(): Modifier = if (clip) clipDisabledFilter() else this
        CiacolaJewelTheme(isDark = dark) {
            Box(Modifier.size(760.dp, 80.dp), contentAlignment = Alignment.CenterStart) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {}, enabled = enabled, modifier = Modifier.testTag("icon-button").maybeClip()) {
                        Icon(AllIconsKeys.General.Add, contentDescription = "Add")
                    }
                    IconActionButton(
                        key = AllIconsKeys.General.Remove,
                        contentDescription = "Remove",
                        onClick = {},
                        enabled = enabled,
                        modifier = Modifier.testTag("icon-action").maybeClip(),
                        tooltip = { Text("Remove") },
                    )
                    ToggleableIconActionButton(
                        key = AllIconsKeys.General.InspectionsEye,
                        contentDescription = "Inspect",
                        value = true,
                        onValueChange = {},
                        enabled = enabled,
                        modifier = Modifier.testTag("toggleable-action").maybeClip(),
                    )
                    SelectableIconActionButton(
                        key = AllIconsKeys.General.Settings,
                        contentDescription = "Settings",
                        selected = true,
                        onClick = {},
                        enabled = enabled,
                        modifier = Modifier.testTag("selectable-action").maybeClip(),
                    )
                    ToggleableIconButton(
                        value = false,
                        onValueChange = {},
                        enabled = enabled,
                        modifier = Modifier.testTag("toggleable").maybeClip(),
                    ) { Text("Blackout", Modifier.padding(horizontal = 6.dp)) }
                    ActionButton(
                        onClick = {},
                        tooltip = { Text("Deck") },
                        enabled = enabled,
                        modifier = Modifier.testTag("action").maybeClip(),
                    ) { Text("Deck") }
                    OutlinedSplitButton(
                        onClick = {},
                        secondaryOnClick = {},
                        enabled = enabled,
                        modifier = Modifier.testTag("outlined-split").maybeClip(),
                        content = { Text("Check Deck") },
                        menuContent = {},
                    )
                    DefaultSplitButton(
                        onClick = {},
                        secondaryOnClick = {},
                        enabled = enabled,
                        modifier = Modifier.testTag("default-split").maybeClip(),
                        content = { Text("Fit") },
                        menuContent = {},
                    )
                }
            }
        }
    }

    private companion object {
        val ControlTags = listOf(
            "icon-button", "icon-action", "toggleable-action", "selectable-action", "toggleable", "action",
            "outlined-split", "default-split",
        )
    }
}
