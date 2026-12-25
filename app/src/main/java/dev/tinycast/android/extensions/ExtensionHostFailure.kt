package dev.tinycast.android.extensions

import dev.tinycast.android.KeptText
import dev.tinycast.android.R
import dev.tinycast.android.Said
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract

// Failures that reach both an extension's code and a person. The code reads the message, which stays English; the
// person reads [Said.said]. Failures that only an extension's author can do something about are plain English exceptions.

internal class HostRefusal(override val said: KeptText) : IllegalArgumentException(), Said {
    override val message get() = said.english
}

/** [forCode] replaces the English words where the extension must learn less than the person. */
internal class HostFailure(override val said: KeptText, private val forCode: String? = null) : IllegalStateException(), Said {
    override val message get() = forCode ?: said.english
}

/** Extension code gets the code ENOENT for it. */
internal class MissingFile(override val said: KeptText) : FileNotFoundException(), Said {
    override val message get() = said.english
}

internal class ConnectionFailure(override val said: KeptText) : IOException(), Said {
    override val message get() = said.english
}

/** [require] and [check] for failures that a person can read. */
@OptIn(ExperimentalContracts::class)
internal inline fun requireSaid(allowed: Boolean, reason: () -> KeptText) {
    contract { returns() implies allowed }
    if (!allowed) throw HostRefusal(reason())
}
@OptIn(ExperimentalContracts::class)
internal inline fun checkSaid(allowed: Boolean, reason: () -> KeptText) {
    contract { returns() implies allowed }
    if (!allowed) throw HostFailure(reason())
}

/** The last failures a command was told about. If one of them then stops the command, its words can be translated. */
internal class HostFailures {
    private val recent = ArrayDeque<Pair<String, KeptText>>()
    @Synchronized fun remember(failure: Throwable) {
        val said = (failure as? Said)?.said ?: return
        recent.addLast(failure.message.orEmpty() to said)
        if (recent.size > 32) recent.removeFirst()
    }
    @Synchronized private fun find(message: String) = recent.lastOrNull { it.first == message }?.second

    /** What to show for the [report] of an error that the command did not catch: JavaScript's "Error: …" and its stack. */
    fun explain(report: String): KeptText {
        val first = report.lineSequence().first(); val message = first.removePrefix("Error: ")
        val said = find(message)
        // Your own Cancel is no crash, so it is shown without a stack trace.
        if (message.startsWith("You chose not to ")) return said ?: KeptText.raw(message.take(300))
        if (said == null) return KeptText.raw(report.take(3000))
        val stack = report.drop(first.length + 1).take(3000)
        return (if (first == message) said else KeptText(R.string.extensions_error, said)) + stack.takeIf { it.isNotBlank() }?.let(KeptText::raw)
    }
}
