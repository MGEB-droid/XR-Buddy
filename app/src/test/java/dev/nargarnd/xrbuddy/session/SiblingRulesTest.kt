package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.session.SiblingBuild.Rules
import dev.nargarnd.xrbuddy.session.SiblingBuild.Start
import dev.nargarnd.xrbuddy.session.SiblingBuild.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who may start when the release and the debug build are both installed. */
class SiblingRulesTest {
    private val idle = State(holding = false, busy = false)
    private val holds = State(holding = true, busy = true)
    private val windingDown = State(holding = false, busy = true)

    @Test fun aloneEveryBuildAutoStarts() {
        assertTrue(Rules.autoStart(installed = false, takesOver = false, holding = false, other = null))
        assertTrue(Rules.autoStart(installed = false, takesOver = true, holding = false, other = null))
    }

    @Test fun releaseAutoStartsOnlyWhenTheDebugBuildIsOutOfTheWay() {
        assertTrue(Rules.autoStart(installed = true, takesOver = false, holding = false, other = idle))
        assertFalse(Rules.autoStart(installed = true, takesOver = false, holding = false, other = holds))
        // Debug session stopping (Restoring): its hold is gone but the display is still being restored.
        assertFalse(Rules.autoStart(installed = true, takesOver = false, holding = false, other = windingDown))
        // No answer: nothing to settle with.
        assertTrue(Rules.autoStart(installed = true, takesOver = false, holding = false, other = null))
    }

    @Test fun debugBuildOnlyResumesItsOwnSession() {
        assertTrue(Rules.autoStart(installed = true, takesOver = true, holding = true, other = holds))
        assertFalse(Rules.autoStart(installed = true, takesOver = true, holding = false, other = idle))
    }

    @Test fun debugBuildTakesOverWhenAskedToStart() {
        assertEquals(Start.TakeOver, Rules.startByHand(takesOver = true, other = holds))
        assertEquals(Start.TakeOver, Rules.startByHand(takesOver = true, other = windingDown))
        assertEquals(Start.Go, Rules.startByHand(takesOver = true, other = idle))
        assertEquals(Start.Go, Rules.startByHand(takesOver = true, other = null))
    }

    @Test fun releaseGivesWayToTheDebugBuild() {
        assertEquals(Start.Refuse, Rules.startByHand(takesOver = false, other = holds))
        assertEquals(Start.Refuse, Rules.startByHand(takesOver = false, other = windingDown))
        assertEquals(Start.Go, Rules.startByHand(takesOver = false, other = idle))
    }

    @Test fun aModeChangeDoesNotStartOnGlassesTheOtherBuildHolds() {
        assertFalse(Rules.startWithoutHold(holds))
        assertTrue(Rules.startWithoutHold(idle))
        assertTrue(Rules.startWithoutHold(null))
    }

    // The other build is only asked while its process runs.
    @Test fun theRunningCheckCommand() {
        assertEquals(
            "pidof dev.nargarnd.xrbuddy >/dev/null && echo running || echo stopped",
            SiblingBuild.runningCommand("dev.nargarnd.xrbuddy"),
        )
    }

    @Test fun onlyAClearAnswerSaysWhetherTheOtherBuildRuns() {
        assertEquals(true, SiblingBuild.parseRunning("running\n"))
        assertEquals(false, SiblingBuild.parseRunning("stopped\n"))
        // No pidof on this phone (sh prints its error, then "stopped"), or no shell at all: unknown.
        assertEquals(null, SiblingBuild.parseRunning("sh: pidof: not found\nstopped\n"))
        assertEquals(null, SiblingBuild.parseRunning(null))
        assertEquals(null, SiblingBuild.parseRunning(""))
    }

    // The other build took the glasses.
    @Test fun aBuildWithoutTheGlassesClosesItsLinkWhenTheOtherTakesThem() {
        assertTrue(Rules.closeLink(holding = false, idle = true))
        // It holds them itself (both claimed at once): its session needs the link.
        assertFalse(Rules.closeLink(holding = true, idle = true))
        // Its session winds down after a yield: the yield path closes the link after the stop.
        assertFalse(Rules.closeLink(holding = false, idle = false))
    }
}
