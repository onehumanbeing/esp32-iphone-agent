package ai.manina.agent.run

import kotlinx.coroutines.currentCoroutineContext

/**
 * A step the app couldn't do goes back to the model with what failed, as on iOS, and the run goes on: the model sees
 * the next screen and picks another way (another element, a scroll, Back, Home, the app's icon). Before, each of these
 * ended the run as "needs your help" on the first try (on our test phone: an app start the phone blocked, a typed
 * search whose results repeated the text, a search box with a rotating hint).
 *
 * The person is asked only for what only they may do ([CheckAction.person]: a password or code field, a system
 * prompt, a keyboard to turn on) or once the same refusal came back [ASK_AFTER] times in the run, the model having
 * tried other ways in between.
 */
internal object BackToModel {
    /**
     * The same refusal this many times in a run before the person is asked (iOS asks at the 3rd failed open,
     * AgentLoop+OpenStuck). Each one costs a step; a run that works needs none.
     */
    const val ASK_AFTER = 3

    /** Taps through a moving screen after this many refused looks in a row ([MovingScreen]); iOS never refuses them. */
    const val MOVING_AFTER = 2

    /** Refused looks in a row, the screen moving even under [MovingScreen], before the person is asked. */
    const val MOVING_ASK_AFTER = 6

    /** What the model reads for a refusal: what failed, and that nothing (or what) was done. */
    fun note(message: String): String = when (message) {
        RunLoop.TYPE_MANUAL ->
            "Nothing was typed: no text field showed a cursor after the last tap. Tap the text field itself, then type."
        RunLoop.OPEN_HELP -> "The app didn't open."
        RunLoop.TYPE_HELP -> "Nothing was typed: say exactly the text to type, as the task or the plan writes it."
        "Check the target." -> "Nothing was done: the point is outside the screen."
        "Check the stroke.", "Check the stroke and pointer." ->
            "The stroke couldn't be drawn on this phone. Do it another way (taps, a scroll, a button)."
        "Perform this gesture yourself." ->
            "This precise gesture can't be drawn on this phone. Do it another way (taps, buttons, a menu)."
        "Check the field." -> "Nothing was typed: the field already had text. Clear it or tap another field."
        SECRET_TEXT -> "Nothing was typed: this text looks like a password, a code or a number the task doesn't give. Type only text the task or the plan gives."
        SECRET_FIELD -> "Nothing was typed: the field is for a password or code, or the screen asks for one and no cursor confirmed the field. Tap the field you mean (a search box), or go on without typing."
        TYPE_CHARS -> "Nothing was typed: the board types letters, digits, spaces, '-' and '.' here, other symbols only as the task writes them, and words it can't type (Chinese) only as a short search. Type a simpler text, or tap through the menus instead."
        NOT_TYPED -> "Nothing reached the field: the text isn't in it (another field may have had focus, or the keyboard held it as a suggestion). Tap the field you mean, then type again."
        PART_TYPED -> "Typing stopped part way: the field didn't show the text typed so far. Part of it may be in the field: look at it."
        "unsure" -> "Nothing was done: that step was too unsure to take. Check what the screen shows now (an empty result, a wrong page, a dialog) and pick the action that fits it."
        "lost" -> "Nothing was done: the plan's step doesn't fit this screen. Read what it shows and act on it (a search that found nothing: other words, in the phone's language)."
        "Tap the on-screen button instead of a key." -> "Nothing was done: only the Return key can be pressed here. Tap the button on the screen."
        else -> "Not done: ${message.trimEnd('.')}."
    } + " Look at the screen and choose the next action."

    /** Text with characters the board doesn't type into a field (Delivery.enter, Safety.safeQuery). */
    const val TYPE_CHARS = "The board can't type some of this text's characters: enter it yourself."

    /** Text near a password, code or card, or digits the task doesn't give (Safety.sensitive): never typed. */
    const val SECRET_TEXT = "Enter this text yourself: it looks like a password, a code or a number the task doesn't give."

    /** A password or code field, or one named on a screen whose field no caret confirmed: never typed into. */
    const val SECRET_FIELD = "Enter the password or code yourself."

    /** Typing stopped between chunks: the field didn't show what was typed so far. */
    const val NOT_TYPED = "The text didn't reach the field: check the field and enter the text yourself."

    const val PART_TYPED = "Typing stopped part way: the field didn't show the text typed so far."

    /** The typed text wasn't read back in the field (iOS HanTyper.trustedNote): the model looks before going on. */
    const val TYPED_UNSURE =
        "typed, but Manina couldn't read it back; look at the field before going on (type again only what is missing or wrong)"
}

/** The current step taps and types through a screen that keeps moving (BackToModel.MOVING_AFTER). */
internal class MovingScreen private constructor() : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<MovingScreen> {
        val element = MovingScreen()
        suspend fun on() = currentCoroutineContext()[Key] != null
    }
}
