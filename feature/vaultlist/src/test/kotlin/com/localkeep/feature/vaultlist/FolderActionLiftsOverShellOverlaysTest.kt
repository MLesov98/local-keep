package com.localkeep.feature.vaultlist

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The Folders screen's pinned "New folder" / "Cancel" button lifts over the shell's floating plate.
 *
 * The clipboard countdown and the notices are mounted once by the shell and float above whatever
 * screen is showing, so they know nothing about the content under them: bottom-pinned controls lift
 * by [com.localkeep.core.ui.shellOverlayInset], as the vault list's FAB and `LkActionScaffold` do.
 * This screen's pinned action did not, so the plate covered the button for as long as it was up
 * (30 s for the countdown). Measured 2026-11-14 on an emulator: "New folder" at `[53,2095][1027,2232]`
 * under "Generated password copied" at `[195,2152][575,2202]`.
 *
 * A source-level guard, in the idiom of `GeneratorLiftsOverShellOverlaysTest`: a JVM test cannot see a
 * Compose padding, let alone an overlay drawn by another composable in another module.
 *
 * FAILS WITHOUT THE FIX: the pinned Column read neither `shellOverlayInset()` nor an animated lift.
 * CONTROL: the keyboard-up form (the action riding the list) stays exactly as it was.
 */
class FolderActionLiftsOverShellOverlaysTest {

    private val source: String =
        File("src/main/kotlin/com/localkeep/feature/vaultlist/FolderScreen.kt").readText()

    @Test
    fun thePinnedActionReadsTheShellOverlayInsetAnimated() {
        val animated = Regex(
            """animateDpAsState\(\s*shellOverlayInset\(\),\s*lkTween\(LkMotion\.Base\)""",
        )
        assertTrue(
            animated.containsMatchIn(source),
            "the folder screen must animate shellOverlayInset() like the FAB and LkActionScaffold, or the " +
                "plate covers the New folder button and the lift snaps while the plate slides",
        )
    }

    @Test
    fun theLiftIsAppliedToThePinnedFormOnly() {
        val pinnedBranch = source.substringAfter("if (pinned) {\n                        Modifier", "")
            .substringBefore("} else {")
        assertTrue(
            ".padding(bottom = overlayLift)" in pinnedBranch,
            "the pinned form of the action must carry the overlay lift: $pinnedBranch",
        )
        assertTrue(
            "action(false)" in source && "overlayLift" !in source.substringAfter("action(false)").substringBefore("}"),
            "the keyboard-up form rides the list and must not take the lift",
        )
    }
}
