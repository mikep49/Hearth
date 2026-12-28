package dev.hearth.casaos

import androidx.lifecycle.Lifecycle.State
import dev.hearth.casaos.ui.lock.AskOnReturn
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskOnReturnTest {
    private val ask = AskOnReturn()

    private fun leave() {
        assertFalse(ask.shouldAsk(State.STARTED))
        assertFalse(ask.shouldAsk(State.CREATED))
    }

    @Test fun asksOnceEachTimeHearthComesToTheFront() {
        assertFalse(ask.shouldAsk(State.STARTED))
        assertTrue(ask.shouldAsk(State.RESUMED))

        leave()
        assertFalse(ask.shouldAsk(State.STARTED))
        assertTrue(ask.shouldAsk(State.RESUMED))
    }

    @Test fun doesNotAskAgainAfterSomethingShortInFront() {
        ask.shouldAsk(State.RESUMED)
        assertFalse(ask.shouldAsk(State.STARTED))
        assertFalse(ask.shouldAsk(State.RESUMED))
    }

    @Test fun doesNotAskAgainOnReturnFromThePhonesOwnScreen() {
        assertTrue(ask.shouldAsk(State.RESUMED))
        ask.onLeave()
        leave()
        assertFalse(ask.shouldAsk(State.RESUMED))

        // Leaving for real asks again.
        leave()
        assertTrue(ask.shouldAsk(State.RESUMED))
    }

    @Test fun asksNextTimeWhenThePhonesOwnScreenDidNotCoverHearth() {
        ask.shouldAsk(State.RESUMED)
        ask.onLeave()
        assertFalse(ask.shouldAsk(State.STARTED))
        assertFalse(ask.shouldAsk(State.RESUMED))

        leave()
        assertTrue(ask.shouldAsk(State.RESUMED))
    }
}
