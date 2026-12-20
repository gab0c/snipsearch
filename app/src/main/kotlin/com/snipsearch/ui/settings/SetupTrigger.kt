package com.snipsearch.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import androidx.annotation.StringRes
import com.snipsearch.R
import com.snipsearch.assistant.InvocationRouter.PowerButtonAction
import com.snipsearch.assistant.PowerButtonPolicy

internal enum class SetupTrigger(@StringRes val instruction: Int, @StringRes val illustration: Int) {
    Power(R.string.setup_open_power, R.string.setup_open_power_illustration),
    Home(R.string.setup_open_home, R.string.setup_open_home_illustration),
    Corner(R.string.setup_open_gesture, R.string.setup_open_illustration),
    Tile(R.string.setup_open_tile, R.string.setup_open_tile_illustration),
}

internal data class OpenGuide(val trigger: SetupTrigger, @StringRes val hint: Int? = null)

// PhoneWindowManager behavior values, distinct from the invocation_type delivered to the session.
private const val POWER_MENU = 1
private const val POWER_ASSISTANT = 5
private const val THREE_BUTTON = 0
private const val GESTURAL = 2

/** The individual corner swipe and Home switches are private, so always offer the tile too. */
internal fun openGuide(
    powerBehavior: Int?,
    navigationMode: Int?,
    contextualSearch: Boolean?,
    powerSettingAvailable: Boolean,
    powerAction: PowerButtonAction,
): OpenGuide {
    val opensHere = powerAction == PowerButtonAction.OPEN_SNIPSEARCH
    val canEnablePower = opensHere && powerBehavior == POWER_MENU && powerSettingAvailable
    return when {
        opensHere && powerBehavior == POWER_ASSISTANT -> OpenGuide(SetupTrigger.Power)
        navigationMode == THREE_BUTTON && contextualSearch == false -> OpenGuide(SetupTrigger.Home)
        navigationMode == GESTURAL -> OpenGuide(
            SetupTrigger.Corner,
            if (canEnablePower) R.string.setup_open_gesture_or_power else R.string.setup_open_gesture_off,
        )
        else -> OpenGuide(SetupTrigger.Tile, if (canEnablePower) R.string.setup_open_enable_power else null)
    }
}

internal fun Context.readOpenGuide(): OpenGuide {
    val power = readSetting { Settings.Global.getString(contentResolver, "power_button_long_press") }
        ?.toIntOrNull() ?: frameworkInteger("config_longPressOnPowerBehavior")
    val navigation = readSetting { Settings.Secure.getString(contentResolver, "navigation_mode") }
        ?.toIntOrNull() ?: frameworkInteger("config_navBarInteractionMode")
    val contextualSearch = if (navigation == THREE_BUTTON) readSetting {
        packageManager.hasSystemFeature("com.google.android.feature.CONTEXTUAL_SEARCH") ||
            !Settings.Secure.getString(contentResolver, "contextual_search_package").isNullOrBlank()
    } else null
    val powerSettingAvailable = power == POWER_MENU && readSetting {
        val id = frameworkResource("config_longPressOnPowerForAssistantSettingAvailable", "bool")
        id != 0 && resources.getBoolean(id)
    } == true
    return openGuide(power, navigation, contextualSearch, powerSettingAvailable, PowerButtonPolicy().action())
}

private fun Context.frameworkInteger(name: String): Int? = readSetting {
    frameworkResource(name, "integer").takeIf { it != 0 }?.let(resources::getInteger)
}

// These optional Android defaults have no public resource IDs. Use this user's resource overlays.
@SuppressLint("DiscouragedApi")
private fun Context.frameworkResource(name: String, type: String) = resources.getIdentifier(name, type, "android")

private inline fun <T> readSetting(read: () -> T): T? = try {
    read()
} catch (_: RuntimeException) {
    // An OEM may restrict a settings key or omit a framework resource.
    null
}
