// The planner's one-line alarm and timer times (it writes them for platform "android", api plannerPrompt):
// "设置闹钟 07:30" / "Set alarm 07:30" (24-hour) and "设置计时器 00:10:00" / "Set timer 00:10:00". The app sets them
// through the clock app's own editor (AlarmClock intents), not by swiping the time wheels: the act model can't turn
// a wheel to a value (Redmi Note 11, Android 12: handed back at "设置闹钟 07:30").
package ai.manina.agent.run

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock

sealed class ClockLine {
    data class Alarm(val hour: Int, val minute: Int) : ClockLine()
    data class Timer(val seconds: Int) : ClockLine()

    companion object {
        private val ALARM = Regex("""^\s*(?:设置闹钟|Set alarm)\s*(\d{1,2})[:：](\d{2})\s*$""", RegexOption.IGNORE_CASE)
        private val TIMER = Regex("""^\s*(?:设置计时器|Set timer)\s*(\d{1,2})[:：](\d{2})[:：](\d{2})\s*$""", RegexOption.IGNORE_CASE)

        fun parse(line: String): ClockLine? {
            ALARM.find(line)?.destructured?.let { (h, m) ->
                val hour = h.toInt(); val minute = m.toInt()
                return if (hour in 0..23 && minute in 0..59) Alarm(hour, minute) else null
            }
            TIMER.find(line)?.destructured?.let { (h, m, s) ->
                val total = h.toInt() * 3600 + m.toInt() * 60 + s.toInt()
                return if (m.toInt() < 60 && s.toInt() < 60 && total > 0) Timer(total) else null
            }
            return null
        }
    }

    /** The clock app's editor with this time filled in (not saved: the plan's next line saves or starts it). */
    fun intent(): Intent = when (this) {
        is Alarm -> Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        is Timer -> Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
    }

    /**
     * CLEAR_TASK: an editor the agent already opened (the plan's "+" line) is closed, so after the save the person is
     * not left on a second, blank editor (Back didn't close it on MIUI). False when no clock app takes it or Android
     * refuses the start: the act model then tries the wheels.
     */
    fun start(context: Context): Boolean = runCatching {
        context.startActivity(intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }.isSuccess
}
