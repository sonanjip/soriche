package io.github.taehunkim.soriche.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.taehunkim.soriche.learning.ManualWork

/**
 * Debug only, the settings buttons from adb:
 * `adb shell am broadcast -a io.github.taehunkim.soriche.debug.FORCE_LEARN -n io.github.taehunkim.soriche/.debug.ForceLearnReceiver`
 * is "Learn now"; the action `...debug.FORCE_CLASSIFY` is "Classify now".
 */
class ForceLearnReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action?.endsWith("FORCE_CLASSIFY") == true) ManualWork.classify(context) else ManualWork.learn(context)
    }
}
