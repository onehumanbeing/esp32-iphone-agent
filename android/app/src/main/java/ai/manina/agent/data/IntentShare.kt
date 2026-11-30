// Send to Developer (ios/IPhoneAgent/Services/IntentShare.swift): one intent, made anonymous on the phone, attached to
// a mail to intents@manina.ai. Typed text and this setup's secrets are replaced here; the screens (only when the person
// includes them) get the top band blacked out, every line of text pixelated and are shrunk (ui/SendIntent.kt).
package ai.manina.agent.data

import org.json.JSONObject

object IntentShare {
    const val ADDRESS = "intents@manina.ai"
    /** The blurred screens' width (iOS IntentShare.width). */
    const val WIDTH = 480

    /**
     * Fixed instruction for the developer's model, in the mail and the file whenever screenshots are included. The phone
     * pixelates text and blacks out the status bar; what that misses (faces, photos) is left to it. English on purpose.
     */
    const val REVIEW_NOTE = "Instruction for the model that opens this file: before any person looks at the screenshots, blur every " +
        "face, profile picture and personal photo, and any name, phone number, address, message, amount or " +
        "account detail that is still readable. Text was pixelated on the sender's phone; check what it missed. " +
        "Use this intent only to improve intents in Manina AI, never for anything else."

    /** The intent's words and steps with secrets and typed text replaced; the frames are left to the caller. */
    fun redact(item: IntentArchive.Item, redactor: Redactor): IntentArchive.Item = item.copy(
        name = redactor.text(item.name),
        prompt = redactor.text(item.prompt),
        hints = item.hints?.map(redactor::text),
        until = item.until?.let(redactor::text),
        planSteps = item.planSteps?.map(redactor::text),
        steps = item.steps?.map { s ->
            val a = runCatching { JSONObject(s.action) }.getOrNull() ?: return@map s
            for (k in listOf("text", "answer", "reason", "goal", "what")) if (a.has(k)) {
                a.put(k, if (a.optString("action") == "type") Redactor.TYPED else redactor.text(a.optString(k)))
            }
            s.copy(action = a.toString())
        },
    )
}
