package com.askmitten.app

import android.content.Context
import android.util.Log

// The cheap model judges, since users write in any language; whatever it can't settle leaves a draft.
object Sends {
    private const val JUDGE = "You check tasks that a phone assistant runs later by itself, while its user isn't looking. Answer with one word, yes or no.\n"
    private const val MAX_SAID = 4000

    // "draft a nudge in the thread and notify me" once read as a send, so the examples name drafting and writing as not sending.
    fun asking(task: String) = listOf(
        JUDGE + "Say yes only if the task plainly orders every message it writes to go out, by text, chat or email, to anyone including the user's own inbox. " +
            "Drafting, writing or preparing one isn't sending it, and neither is telling or reminding the user. If the user is to see or approve any message " +
            "first, or it's unclear, say no. Examples:\n" +
            "text Priya I'm late: yes\nreply that the shop is closed: yes\nforward it to Wei: yes\nescríbele a Tomás que ya llegué: yes\n" +
            "write back to the client about the invoice: no\ndraft a follow-up in that thread and notify me: no\ntell me to call or text Priya: no\n" +
            "text Priya I'm late, but let me see it first: no\nprépare un message pour Aisha: no\nemail me the headlines: yes\nsend it to my Saved Messages: yes\n" +
            "reply that it's noted, and draft a quote for me to check: no",
        "Task: $task\n\nYes or no?",
    )

    fun agreeing(task: String, said: String) = listOf(
        JUDGE + "The user's words became a saved task that sends a message. Say yes if the user asked for that message to go out to that person: send, text, reply, forward, tell or let them know. " +
            "Say no if they wanted only a draft or something written or prepared, for any message in it, or to see, check or approve it before it goes, or said not to send, or asked for no message to anyone. Examples:\n" +
            "text Priya at 6 that I'm late, and tell me once it's sent: yes\nwhen Wei writes, answer that I'm in a meeting: yes\nmanda a Tomás los buenos días a las 8: yes\n" +
            "email me the headlines every morning: yes\nwhen Wei writes, write an answer and show me: no\nwhen Wei writes, say I got it and draft the price for me to check: no\n" +
            "at 6 get a text to Priya ready: no\nlet me know when Wei writes: no\nremind me to text Priya: no",
        "The user said: $said\n\nThe saved task: $task\n\nYes or no?",
    )

    // Null when the check gave no answer, twice. Termux runs use the user's own key, which has no such check.
    private fun check(ctx: Context, prompt: List<String>): Boolean? {
        if (!Prefs.inApp(ctx)) return null
        repeat(2) {
            runCatching { Endpoint.yes(ctx, prompt) }.onSuccess { return it }.onFailure { Log.w("mitten", "send check failed: ${it.javaClass.simpleName}") }
        }
        return null
    }

    fun asked(ctx: Context, task: String) = check(ctx, asking(task))

    // Never judged on cut words: the part left out could be "but show me first".
    fun agreed(ctx: Context, task: String, said: String) = if (said.length > MAX_SAID) null else check(ctx, agreeing(task, said))

    const val LIMIT_LOST = "error: nothing saved yet. This task would send a message by itself, but the user asked for a draft, to see it, to be asked first or not to send. " +
        "Keep that in the task in their own words, such as \"draft a reply, don't send it, and show me the draft\", and save it again. " +
        "If they did ask for it to be sent, use their words for that and save it again"

    const val DRAFT_NOTE = "if this task itself writes a message to someone, it leaves it as a draft and never sends it, and your reply must say: I'll leave it as a draft for you to send.\n"

    // For the run of a task that may not send.
    const val DRAFT_ONLY = "This task may not send messages: if it has you write one, leave it typed in its app as a draft, don't send it or ask to, " +
        "and end by telling the user what the draft says and that it is ready for them to send."

    const val REFUSED = "error: not sent: this saved task didn't ask to send a message, so it stays a draft for the user to send. Leave it typed where it is, don't try " +
        "another way and don't ask. Finish the rest of the task, then tell the user what the draft says and that it's ready to send"
}
