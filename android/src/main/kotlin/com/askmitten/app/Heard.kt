package com.askmitten.app

import android.content.Context

// What the user said back to a question read aloud: a model call judges the words, never a word list.
object Heard {
    sealed class Answer {
        data object Yes : Answer()
        data object No : Answer()
        data object Unclear : Answer()
        data class Pick(val n: Int) : Answer()
    }

    // The check answers in 2 to 4 s (emulator, hosted proxy); one that hangs is tried once more, as the send checks are.
    private const val READ_MS = 6_000

    // The question itself stays out: it can quote a message or a page, and its words must not sway what the reply is taken to mean.
    fun prompt(options: List<String>, words: String) = listOf(
        "A phone assistant read a question aloud to its user, then heard the reply below through speech recognition. The reply may be in any " +
            "language, cut short or misheard, and the microphone may have picked up a TV, music or someone else talking.\n" +
            "Answer with one word.\n" +
            "A question with numbered options: the number of the option the reply picks, by its name, part of its name or its place (\"the second " +
            "one\"), or by a plain yes when there is only one option; none when the reply turns them all down (no, none, neither, cancel, stop); " +
            "unclear when it fits more than one option or none plainly.\n" +
            "A yes-or-no question: yes only when the reply plainly agrees; no when it refuses or says stop, wait or don't; " +
            "unclear for anything else: a question back, words about something else, half a sentence, a doubtful reply.\n" +
            "When unsure, unclear.\n" +
            "Examples:\n" +
            "yes or no | yes send it => yes\n" +
            "yes or no | haan bhej do => yes\n" +
            "yes or no | sí, bórralas => yes\n" +
            "yes or no | no wait => no\n" +
            "yes or no | nahi => no\n" +
            "yes or no | what did you say => unclear\n" +
            "yes or no | and tomorrow it will be sunny in Lagos => unclear\n" +
            "yes or no | yes but => unclear\n" +
            "yes or no | send it to Lucía instead => unclear\n" +
            "1. Mei Lin 2. Mei Tanaka | Tanaka => 2\n" +
            "1. Mei Lin 2. Mei Tanaka | the first one => 1\n" +
            "1. Mei Lin 2. Mei Tanaka | dusri wali => 2\n" +
            "1. Mei Lin 2. Mei Tanaka | Mei => unclear\n" +
            "1. Mei Lin 2. Mei Tanaka | neither => none\n" +
            "1. 7:00 2. 7:30 | seven thirty => 2\n" +
            "1. keep going | yes => 1\n" +
            "1. keep going | no stop => none",
        (if (options.isEmpty()) "yes or no" else options.withIndex().joinToString(" ") { "${it.index + 1}. ${Changes.quoted(it.value)}" }) +
            "\nReply heard: ${Changes.quoted(words)}\n\nAnswer:",
    )

    fun parse(said: String, options: Int): Answer {
        val w = said.trim().trimStart('*', '"', '\'').lowercase().takeWhile { it.isLetterOrDigit() }
        w.toIntOrNull()?.let { return if (it in 1..options) Answer.Pick(it) else Answer.Unclear }
        return when {
            w == "none" || w == "no" -> Answer.No
            w == "yes" && options == 0 -> Answer.Yes
            else -> Answer.Unclear
        }
    }

    // Runs off the main thread. A check that fails twice is unclear, so the user is asked again or taps.
    fun judge(ctx: Context, question: String, options: List<String>, words: String): Answer {
        repeat(2) {
            runCatching { Endpoint.said(ctx, prompt(options, words), maxTokens = 3, source = RunSource.USER, what = "voice answer", deadlineMs = READ_MS) }
                .onSuccess { return parse(it, options.size) }
                .onFailure { android.util.Log.w(AgentLoop.TAG, "voice answer: the check failed (${it.message})") }
        }
        return Answer.Unclear
    }
}
