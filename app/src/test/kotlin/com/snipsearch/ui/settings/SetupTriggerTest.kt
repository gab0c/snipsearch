package com.snipsearch.ui.settings

import com.snipsearch.R
import com.snipsearch.assistant.InvocationRouter.PowerButtonAction
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupTriggerTest {
    private val open = PowerButtonAction.OPEN_SNIPSEARCH

    @Test fun powerTakesPriorityOnlyWhenItOpensSnipSearch() {
        assertEquals(OpenGuide(SetupTrigger.Power), openGuide(5, 2, null, false, open))
        assertEquals(OpenGuide(SetupTrigger.Power), openGuide(5, 0, true, true, open))
        for (action in listOf(PowerButtonAction.IGNORE, PowerButtonAction.DELEGATE)) {
            assertEquals(SetupTrigger.Corner, openGuide(5, 2, null, true, action).trigger)
            assertEquals(OpenGuide(SetupTrigger.Tile), openGuide(1, 0, true, true, action))
        }
    }

    @Test fun gestureHelpOnlyOffersPowerWhenItCanBeSwitchedFromTheMenu() {
        val swipeOnly = OpenGuide(SetupTrigger.Corner, R.string.setup_open_gesture_off)
        assertEquals(swipeOnly, openGuide(1, 2, null, false, open))
        assertEquals(swipeOnly, openGuide(4, 2, null, true, open))
        assertEquals(swipeOnly, openGuide(null, 2, null, true, open))
        assertEquals(
            OpenGuide(SetupTrigger.Corner, R.string.setup_open_gesture_or_power),
            openGuide(1, 2, null, true, open),
        )
    }

    @Test fun homeRequiresThreeButtonsAndNoContextualSearch() {
        assertEquals(OpenGuide(SetupTrigger.Home), openGuide(1, 0, false, false, open))
        assertEquals(OpenGuide(SetupTrigger.Tile), openGuide(1, 0, null, false, open))
        assertEquals(OpenGuide(SetupTrigger.Tile, R.string.setup_open_enable_power), openGuide(1, 0, true, true, open))
        for (mode in listOf(null, 1, 99)) {
            assertEquals(OpenGuide(SetupTrigger.Tile), openGuide(null, mode, false, false, open))
        }
    }
}
