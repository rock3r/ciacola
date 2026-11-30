// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

// Ciacola vendoring: stand-in for the `strictMode` flag the upstream engine reads from
// org.jetbrains.jewel.foundation.JewelFlags, which Jewel 0.42 does not have yet. Same-package lookup
// lets the vendored sources keep their unqualified `JewelFlags.strictMode` references.

/** Shortcut-engine flags that upstream Jewel keeps on `org.jetbrains.jewel.foundation.JewelFlags`. */
internal object JewelFlags {
    /** Whether UI-thread contract violations throw instead of logging; defaults to `-Djewel.strictMode`. */
    @Volatile var strictMode: Boolean = System.getProperty("jewel.strictMode").toBoolean()
}
