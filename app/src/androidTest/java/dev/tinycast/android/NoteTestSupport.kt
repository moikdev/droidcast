package dev.tinycast.android

import android.app.Activity
import android.content.Context
import android.widget.EditText

/** The text of a note is in a platform field, which has no Compose text semantics. */
internal fun Activity.noteField(): EditText = findViewById(R.id.note_text)
internal fun Activity.noteText() = noteField().text.toString()

/** Leaves no unsaved text for the next test. Call it on the main thread, before putting the old notes back. */
internal fun clearNoteDrafts(context: Context) = NoteDrafts.get(context).run { open(null).let { it.title = ""; it.body = "" }; flush() }
