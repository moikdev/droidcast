package dev.tinycast.android

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class TextInputOrigin { SELECTION, SHARE }
internal data class TextInputTarget(val extensionId: String, val commandName: String)

internal enum class TextInputProblem(@StringRes private val id: Int) {
    MISSING(R.string.ai_no_text_was_provided_select_or_share_text),
    INVALID_TYPE(R.string.ai_droidcast_needs_plain_text_select_or_share),
    TOO_LONG(R.string.ai_this_text_is_too_long_select_a_shorter),
    EXPIRED(R.string.ai_this_text_review_has_ended_select_or_share),
    NO_COMMAND(R.string.ai_choose_an_extension_command_before_running),
    CHANGED_COMMAND(R.string.ai_the_chosen_command_changed_review_it_and_try),
    UNAVAILABLE(R.string.ai_no_reviewed_text_is_available_for_this);

    val kept get() = KeptText(id)
    val message get() = kept.text
}

/** Its message can reach an extension's code, so that stays English. */
internal class TextInputRejected(val problem: TextInputProblem) : IllegalArgumentException(), Said {
    override val said get() = problem.kept
    override val message get() = problem.kept.english
}

/** Pending text is separate from the capability handed to an approved invocation. */
internal class TextInputPreview internal constructor(text: String, val origin: TextInputOrigin, val readOnly: Boolean) {
    private var content: String? by mutableStateOf<String?>(text)
    var target: TextInputTarget? by mutableStateOf<TextInputTarget?>(null); private set
    val text: String? get() = content
    internal fun choose(value: TextInputTarget?) { target = value }
    internal fun take(): String {
        val result = content ?: throw TextInputRejected(TextInputProblem.EXPIRED)
        revoke()
        return result
    }
    internal fun revoke() { content = null; target = null }
    override fun toString() = "TextInputPreview(origin=$origin, readOnly=$readOnly)"
}

/** The caller must hold the original invocation owner as well as the selected target. */
internal class CommandTextInput internal constructor(
    private val owner: Any, val target: TextInputTarget, text: String, val readOnly: Boolean,
) {
    @Volatile private var content: String? = text
    internal fun read(requester: Any, requestedTarget: TextInputTarget): String {
        if (requester !== owner || requestedTarget != target) throw TextInputRejected(TextInputProblem.UNAVAILABLE)
        return content ?: throw TextInputRejected(TextInputProblem.UNAVAILABLE)
    }
    internal fun revoke() { content = null }
    override fun toString() = "CommandTextInput(readOnly=$readOnly)"
}

/** UI-thread lifecycle; no saved state, preferences, clipboard reads or external execution. */
internal class ReviewedTextInput {
    companion object { const val MAX_CODE_UNITS = 65_536 }
    var preview: TextInputPreview? by mutableStateOf<TextInputPreview?>(null); private set
    private var active: CommandTextInput? = null

    fun receive(value: Any?, origin: TextInputOrigin, readOnly: Boolean = true): TextInputPreview {
        // Even an invalid replacement ends the previous input's authority.
        invalidate()
        val source = value as? CharSequence ?: throw TextInputRejected(
            if (value == null) TextInputProblem.MISSING else TextInputProblem.INVALID_TYPE)
        if (source.length > MAX_CODE_UNITS) throw TextInputRejected(TextInputProblem.TOO_LONG)
        if (source.isEmpty()) throw TextInputRejected(TextInputProblem.MISSING)
        val text = source.toString()
        // Copy mutable CharSequences and validate the resulting snapshot too.
        if (text.length > MAX_CODE_UNITS) throw TextInputRejected(TextInputProblem.TOO_LONG)
        if (text.isEmpty()) throw TextInputRejected(TextInputProblem.MISSING)
        return TextInputPreview(text, origin, origin == TextInputOrigin.SHARE || readOnly).also { preview = it }
    }

    fun choose(expected: TextInputPreview, target: TextInputTarget?) {
        requireCurrent(expected)
        expected.choose(target)
    }

    internal fun checkApproval(expected: TextInputPreview, expectedTarget: TextInputTarget): TextInputTarget {
        requireCurrent(expected)
        val target = expected.target ?: throw TextInputRejected(TextInputProblem.NO_COMMAND)
        if (target != expectedTarget) throw TextInputRejected(TextInputProblem.CHANGED_COMMAND)
        return target
    }

    fun approve(expected: TextInputPreview, expectedTarget: TextInputTarget, owner: Any): CommandTextInput {
        val target = checkApproval(expected, expectedTarget)
        val text = expected.take()
        preview = null
        active?.revoke()
        return CommandTextInput(owner, target, text, expected.readOnly).also { active = it }
    }

    fun cancel(expected: TextInputPreview): Boolean {
        if (preview !== expected) return false
        expected.revoke(); preview = null
        return true
    }

    fun release(input: CommandTextInput) {
        input.revoke()
        if (active === input) active = null
    }

    fun invalidate() {
        preview?.revoke(); preview = null
        active?.revoke(); active = null
    }

    private fun requireCurrent(expected: TextInputPreview) {
        if (preview !== expected || expected.text == null) throw TextInputRejected(TextInputProblem.EXPIRED)
    }
}
