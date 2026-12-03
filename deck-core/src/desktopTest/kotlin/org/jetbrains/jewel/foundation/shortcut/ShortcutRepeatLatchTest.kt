// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins `OnceUntilRelease` repeat-latch behavior when a modifier releases before the main key, including macOS
 * dropped-key-up recovery paths so the main-key latch never gets stuck.
 */
internal class ShortcutRepeatLatchTest {
    private val commit = JewelActionId("test.repeat.commit")
    private val edit = JewelActionId("test.repeat.edit")
    private val altEdit = JewelActionId("test.repeat.altEdit")

    private val metaEnter = JewelKeyStroke(Key.Enter, meta = true)
    private val ctrlEnter = JewelKeyStroke(Key.Enter, ctrl = true)
    private val ctrlShiftEnter = JewelKeyStroke(Key.Enter, ctrl = true, shift = true)
    private val shiftEnter = JewelKeyStroke(Key.Enter, shift = true)
    private val plainEnter = JewelKeyStroke(Key.Enter)
    private val plainA = JewelKeyStroke(Key.A)

    @Test
    fun `releasing modifier first keeps bare main-key auto-repeats suppressed across OnceUntilRelease bindings`() {
        var now = 1_000L
        var editing = true
        var commitHits = 0
        var editHits = 0
        val keymap =
            InMemoryJewelKeymap("mod-first").apply {
                bind(commit, JewelKeySequence(metaEnter))
                bind(edit, JewelKeySequence(plainEnter))
            }
        val engine =
            ShortcutDispatchEngine(
                keymap = { keymap },
                focusedBindings = {
                    if (editing) {
                        listOf(
                            EngineBinding(commit, true, false, "commit", ShortcutRepeatPolicy.OnceUntilRelease) {
                                commitHits++
                                editing = false
                            }
                        )
                    } else {
                        listOf(
                            EngineBinding(edit, true, false, "edit", ShortcutRepeatPolicy.OnceUntilRelease) {
                                editHits++
                                editing = true
                            }
                        )
                    }
                },
                focusedClaims = { emptyList() },
                clockMillis = { now },
            )

        // Commit via Meta+Enter: closes editor and moves focus back to stage binding plain Enter.
        assertEquals(
            DispatchDecision.Consumed(commit, JewelKeySequence(metaEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(metaEnter),
        )
        assertEquals(1, commitHits)
        assertFalse(editing)

        // Release Meta while keeping Enter held; bare Enter auto-repeats must stay suppressed even across a long hold.
        now += 50L
        engine.onKeyUp(Key.MetaLeft)

        now += 400L
        assertEquals(
            DispatchDecision.Consumed(
                edit,
                JewelKeySequence(plainEnter),
                DispatchDecision.Consumed.Route.RepeatSuppressed,
            ),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(0, editHits)

        // Sustained hold past the initial window keeps refreshing the latch while repeats arrive.
        repeat(60) {
            now += 50L
            assertEquals(
                DispatchDecision.Consumed.Route.RepeatSuppressed,
                (engine.onKeyDown(plainEnter) as DispatchDecision.Consumed).route,
            )
        }
        assertEquals(0, editHits)

        // Releasing Enter (or NumPadEnter) clears the latch immediately so the next genuine press runs.
        now += 20L
        engine.onKeyUp(Key.NumPadEnter)
        now += 10L
        assertEquals(
            DispatchDecision.Consumed(edit, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(1, editHits)
    }

    @Test
    fun `releasing modifier first suppresses bare main-key auto-repeats for claims and bridge consumeIfRepeatSuppressed`() {
        var now = 1_000L
        var commitHits = 0
        var stageClaimHits = 0
        var inEditor = true
        val engine =
            ShortcutDispatchEngine(
                keymap = {
                    InMemoryJewelKeymap("claims-and-bridge").apply {
                        bind(commit, JewelKeySequence(ctrlEnter))
                        bind(edit, JewelKeySequence(plainEnter))
                    }
                },
                focusedBindings = {
                    listOf(
                        EngineBinding(commit, inEditor, false, "commit", ShortcutRepeatPolicy.OnceUntilRelease) {
                            commitHits++
                            inEditor = false
                        },
                        EngineBinding(edit, !inEditor, false, "edit", ShortcutRepeatPolicy.OnceUntilRelease) {},
                    )
                },
                focusedClaims = {
                    if (!inEditor) {
                        listOf(
                            EngineClaim(
                                JewelKeySequence(plainEnter),
                                enabled = true,
                                blocksOuterClaims = false,
                                repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
                            ) {
                                stageClaimHits++
                            }
                        )
                    } else {
                        emptyList()
                    }
                },
                clockMillis = { now },
            )

        // 1) Command latches Ctrl+Enter -> Ctrl up -> stage claim on bare Enter must suppress repeat.
        engine.onKeyDown(ctrlEnter)
        assertEquals(1, commitHits)
        now += 50L
        engine.onKeyUp(Key.CtrlLeft)
        now += 350L
        assertEquals(
            DispatchDecision.Consumed(
                null,
                JewelKeySequence(plainEnter),
                DispatchDecision.Consumed.Route.RepeatSuppressed,
            ),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(0, stageClaimHits)

        engine.onKeyUp(Key.Enter)
        assertEquals(
            DispatchDecision.Consumed(null, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Claim),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(1, stageClaimHits)

        // 2) Bridge consumeIfRepeatSuppressed: Ctrl+Enter latches -> duplicate Ctrl up -> bare Enter suppressed.
        engine.reset()
        inEditor = true
        assertFalse(engine.consumeIfRepeatSuppressed(commit, ctrlEnter))
        inEditor = false
        now += 40L
        engine.onKeyUp(Key.CtrlLeft)
        engine.onKeyUp(Key.CtrlLeft) // Bridge observes KEY_RELEASED in both IdeEventQueue and KeyEventDispatcher.
        now += 300L
        assertTrue(engine.consumeIfRepeatSuppressed(edit, plainEnter))
        engine.onKeyUp(Key.Enter)
        assertFalse(engine.consumeIfRepeatSuppressed(edit, plainEnter))
    }

    @Test
    fun `releasing main key before modifier allows an immediate fresh bare press`() {
        val now = 1_000L
        var editHits = 0
        val keymap =
            InMemoryJewelKeymap("normal-order").apply {
                bind(commit, JewelKeySequence(metaEnter))
                bind(edit, JewelKeySequence(plainEnter))
            }
        val engine =
            ShortcutDispatchEngine(
                keymap = { keymap },
                focusedBindings = {
                    listOf(
                        EngineBinding(commit, true, false, "commit", ShortcutRepeatPolicy.OnceUntilRelease) {},
                        EngineBinding(edit, true, false, "edit", ShortcutRepeatPolicy.OnceUntilRelease) { editHits++ },
                    )
                },
                focusedClaims = { emptyList() },
                clockMillis = { now },
            )

        engine.onKeyDown(metaEnter)
        engine.onKeyUp(Key.Enter)
        engine.onKeyUp(Key.MetaLeft)

        // Fresh plain Enter immediately after Enter up -> Meta up must run.
        assertEquals(
            DispatchDecision.Consumed(edit, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(1, editHits)
    }

    @Test
    fun `post-modifier-release latch does not stick when macOS drops main key-up`() {
        var now = 1_000L
        var commitHits = 0
        var editHits = 0
        val keymap =
            InMemoryJewelKeymap("macos-dropped-keyup").apply {
                bind(commit, JewelKeySequence(metaEnter))
                bind(edit, JewelKeySequence(plainEnter))
            }
        val engine =
            ShortcutDispatchEngine(
                keymap = { keymap },
                focusedBindings = {
                    listOf(
                        EngineBinding(commit, true, false, "commit", ShortcutRepeatPolicy.OnceUntilRelease) {
                            commitHits++
                        },
                        EngineBinding(edit, true, false, "edit", ShortcutRepeatPolicy.OnceUntilRelease) { editHits++ },
                    )
                },
                focusedClaims = { emptyList() },
                clockMillis = { now },
            )

        // 1) Re-pressing the modified shortcut (e.g. double-tap Cmd+Enter) runs immediately without waiting.
        engine.onKeyDown(metaEnter)
        engine.onKeyUp(Key.MetaLeft) // Enter key-up dropped by macOS while Cmd was held.
        now += 100L
        assertEquals(
            DispatchDecision.Consumed(commit, JewelKeySequence(metaEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(metaEnter),
        )
        assertEquals(2, commitHits)

        // 2) Pressing any other non-modifier key (even unbound) clears the post-modifier latch.
        engine.onKeyUp(Key.MetaLeft)
        now += 50L
        assertEquals(DispatchDecision.Pass, engine.onKeyDown(plainA))
        now += 50L
        assertEquals(
            DispatchDecision.Consumed(edit, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(1, editHits)
        engine.onKeyUp(Key.Enter)

        // 3) Focus loss / reset() clears the post-modifier latch.
        engine.onKeyDown(metaEnter)
        engine.onKeyUp(Key.MetaLeft)
        engine.reset()
        assertEquals(
            DispatchDecision.Consumed(edit, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(2, editHits)
        engine.onKeyUp(Key.Enter)

        // 4) Waiting past the auto-repeat window clears the post-modifier latch automatically.
        engine.onKeyDown(metaEnter)
        engine.onKeyUp(Key.MetaLeft)
        now += ShortcutDispatchEngine.DEFAULT_MODIFIER_RELEASE_REPEAT_WINDOW_MILLIS - 1L
        assertEquals(
            DispatchDecision.Consumed.Route.RepeatSuppressed,
            (engine.onKeyDown(plainEnter) as DispatchDecision.Consumed).route,
        )
        assertEquals(2, editHits)

        now += ShortcutDispatchEngine.DEFAULT_MODIFIER_RELEASE_REPEAT_WINDOW_MILLIS
        assertEquals(
            DispatchDecision.Consumed(edit, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(3, editHits)
    }

    @Test
    fun `multi-modifier release keeps suppressing remaining modifier subset until key-up or re-pressed modifier`() {
        var now = 1_000L
        var commitHits = 0
        var shiftHits = 0
        var plainHits = 0
        val keymap =
            InMemoryJewelKeymap("multi-mod").apply {
                bind(commit, JewelKeySequence(ctrlShiftEnter))
                bind(altEdit, JewelKeySequence(shiftEnter))
                bind(edit, JewelKeySequence(plainEnter))
            }
        val engine =
            ShortcutDispatchEngine(
                keymap = { keymap },
                focusedBindings = {
                    listOf(
                        EngineBinding(commit, true, false, "commit", ShortcutRepeatPolicy.OnceUntilRelease) {
                            commitHits++
                        },
                        EngineBinding(altEdit, true, false, "shiftEdit", ShortcutRepeatPolicy.OnceUntilRelease) {
                            shiftHits++
                        },
                        EngineBinding(edit, true, false, "edit", ShortcutRepeatPolicy.OnceUntilRelease) { plainHits++ },
                    )
                },
                focusedClaims = { emptyList() },
                clockMillis = { now },
            )

        engine.onKeyDown(ctrlShiftEnter)
        assertEquals(1, commitHits)

        // Release Ctrl first while Shift+Enter stays held: Shift+Enter repeat is suppressed.
        now += 40L
        engine.onKeyUp(Key.CtrlLeft)
        now += 300L
        assertEquals(
            DispatchDecision.Consumed.Route.RepeatSuppressed,
            (engine.onKeyDown(shiftEnter) as DispatchDecision.Consumed).route,
        )
        assertEquals(0, shiftHits)

        // Release Shift too while Enter stays held: bare Enter repeat stays suppressed.
        now += 40L
        engine.onKeyUp(Key.ShiftLeft)
        now += 100L
        assertEquals(
            DispatchDecision.Consumed.Route.RepeatSuppressed,
            (engine.onKeyDown(plainEnter) as DispatchDecision.Consumed).route,
        )
        assertEquals(0, plainHits)

        // Re-pressing Shift+Enter after Shift was released is a fresh press and runs immediately.
        now += 50L
        assertEquals(
            DispatchDecision.Consumed(altEdit, JewelKeySequence(shiftEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(shiftEnter),
        )
        assertEquals(1, shiftHits)
    }

    @Test
    fun `post-modifier-release latch does not suppress RepeatWhileHeld bindings`() {
        var now = 1_000L
        var repeatHits = 0
        val keymap =
            InMemoryJewelKeymap("repeat-while-held").apply {
                bind(commit, JewelKeySequence(metaEnter))
                bind(edit, JewelKeySequence(plainEnter))
            }
        val engine =
            ShortcutDispatchEngine(
                keymap = { keymap },
                focusedBindings = {
                    listOf(
                        EngineBinding(commit, true, false, "commit", ShortcutRepeatPolicy.OnceUntilRelease) {},
                        EngineBinding(edit, true, false, "edit", ShortcutRepeatPolicy.RepeatWhileHeld) { repeatHits++ },
                    )
                },
                focusedClaims = { emptyList() },
                clockMillis = { now },
            )

        engine.onKeyDown(metaEnter)
        now += 40L
        engine.onKeyUp(Key.MetaLeft)
        now += 300L
        assertEquals(
            DispatchDecision.Consumed(edit, JewelKeySequence(plainEnter), DispatchDecision.Consumed.Route.Keymap),
            engine.onKeyDown(plainEnter),
        )
        assertEquals(1, repeatHits)
    }
}
