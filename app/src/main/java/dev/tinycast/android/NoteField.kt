package dev.tinycast.android

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.CharacterStyle
import android.text.style.SuggestionSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import dev.tinycast.android.extensions.extensionLinkUri
import kotlin.math.abs

/**
 * The Markdown source of a note, styled in place. The platform field lays out only the lines that change, so a long note
 * stays quick, and it leaves the word a keyboard is still composing alone.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class NoteField(context: Context, private val draft: NoteDraft, private val formats: Boolean) : EditText(context), NoteBodyView, TextWatcher {
    private val styler = NoteStyler(this)
    // Styles lines just before they are shown, after the keyboard has finished its batch of changes.
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
        if (formats && styler.cover()) return@OnPreDrawListener false
        if (follow >= 0 && !isLayoutRequested) bringPointIntoView(follow.coerceAtMost(length()))
        if (revealing && !isLayoutRequested) revealing = showSelection()
        true
    }
    var formatting by mutableStateOf(NoteFormatting()); private set
    // The superclass calls into this one before its fields exist.
    private var ready = false
    private var syncing = false
    private var gesture = false
    private var removed = ""
    private var before = NoteSpan(0, 0)
    private var changedAt = 0
    private var added = 0
    private var pressedBox: NoteLine? = null
    private var pressedLink: String? = null
    private var pressedX = 0f
    private var pressedY = 0f
    var openLink: (String) -> Unit = {}
    /** Set while the find bar is open. */
    var find: NoteFind? = null
        set(value) { field = value; revealing = value != null && value.current >= 0; invalidate() }
    private var revealing = false
    private val matchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matchPath = Path()
    private val window = Rect()
    /** Where the cursor went, until a frame shows it there. */
    private var follow = 0
    private var lastEnd = 0
    private val resized = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom - top < oldBottom - oldTop) { if (isFocused) bringCaretIntoView() else if ((find?.current ?: -1) >= 0) { revealing = true; invalidate() } }
    }

    init {
        id = R.id.note_text
        hint = "Start writing…"
        background = null
        gravity = Gravity.TOP
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        // The draft keeps the text. A long note would not fit in the saved state of an Activity.
        isSaveEnabled = false
        setTextColor(PaletteTheme.ink.toArgb())
        setHintTextColor(PaletteTheme.secondary.toArgb())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setLineSpacing(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 5f, resources.displayMetrics), 1f)
        val edge = (18 * resources.displayMetrics.density).toInt()
        setPadding(edge, edge * 2 / 3, edge, edge * 2 / 3)
        setText(draft.body)
        styler.reset(draft.body)
        select(draft.selection)
        follow = selectionEnd
        addTextChangedListener(this)
        ready = true
        report()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        NoteEdit.between(text.toString(), draft.body)?.let(::receive)
        draft.views += this
        viewTreeObserver.addOnPreDrawListener(beforeDraw)
        (parent as? View)?.addOnLayoutChangeListener(resized)
        // Only the matches on screen are marked, so scrolling needs a new drawing.
        (parent as? View)?.setOnScrollChangeListener { _, _, _, _, _ -> if (find != null) invalidate() }
    }
    override fun onDetachedFromWindow() {
        draft.views -= this
        viewTreeObserver.removeOnPreDrawListener(beforeDraw)
        (parent as? View)?.removeOnLayoutChangeListener(resized)
        (parent as? View)?.setOnScrollChangeListener(null)
        super.onDetachedFromWindow()
    }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(info); info.hintText = "Note" }

    // MARK: Text and selection

    override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) {
        if (syncing) return
        removed = text.substring(start, start + count)
        before = NoteSpan(selectionStart.coerceAtLeast(0), selectionEnd.coerceAtLeast(0)).let { if (it.start > it.end) NoteSpan(it.end, it.start) else it }
    }
    override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) { if (ready) { changedAt = start; added = count } }
    override fun afterTextChanged(text: Editable) {
        if (syncing) return
        val source = text.toString()
        val edit = NoteEdit(changedAt, removed, source.substring(changedAt, changedAt + added))
        removed = ""
        if (edit.old == edit.new) return
        stripStyles(text, changedAt, changedAt + added)
        styler.changed(source, edit)
        find?.edited(edit)
        draft.typed(edit, source, before, this, whole = gesture)
        report()
    }
    /** Text dropped in from another app can bring its own fonts and colors. */
    private fun stripStyles(text: Editable, start: Int, end: Int) {
        for (span in text.getSpans(start, end, CharacterStyle::class.java))
            if (span !is NoteLookSpan && span !is SuggestionSpan && text.getSpanFlags(span) and Spanned.SPAN_COMPOSING == 0) text.removeSpan(span)
    }
    /** An edit made in another window, in the preview, or by undo. */
    override fun receive(edit: NoteEdit) {
        syncing = true
        try { text.replace(edit.start, edit.start + edit.old.length, edit.new) } finally { syncing = false }
        styler.changed(text.toString(), edit)
        find?.edited(edit)
        report()
    }
    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        if (!ready || start < 0 || end < 0) return
        // Dragging the first handle of a selection moves only its start.
        follow = if (end == lastEnd && start < end) start else end
        lastEnd = maxOf(start, end)
        draft.selection = selection()
        report()
    }
    private fun report() {
        // While an edit is being applied the parsed lines are still those of the text before it.
        if (ready && formats && styler.markdown.text.length == length()) formatting = NoteEditing(styler.markdown).formatting(selection())
    }
    /** The one of this field. The draft has the one of whichever window moved its cursor last. */
    private fun selection() = NoteSpan(minOf(selectionStart, selectionEnd).coerceAtLeast(0), maxOf(selectionStart, selectionEnd).coerceAtLeast(0))
    private fun select(span: NoteSpan) = setSelection(span.start.coerceIn(0, length()), span.end.coerceIn(0, length()))
    private val composing get() = BaseInputConnection.getComposingSpanStart(text) in 0 until BaseInputConnection.getComposingSpanEnd(text)

    // MARK: Editing

    fun undo() = travel { draft.undo() }
    fun redo() = travel { draft.redo() }
    private fun travel(step: () -> NoteSpan?) { finishingWord { step()?.let(::select) }; bringCaretIntoView() }

    /** A key or a command that has got past the keyboard. False leaves it to Android. */
    private fun onKey(action: NoteAction): Boolean = plan(action)?.let { finishingWord { put(it) } } != null
    /** The same key as the keyboard sends it. During a word it means something about that word. */
    private fun onTyped(action: NoteAction): Boolean = !composing && onKey(action)

    /** A button or a shortcut. The word being typed is finished first. */
    fun format(action: NoteAction) { onKey(action); bringCaretIntoView() }

    private fun plan(action: NoteAction) = if (!formats || styler.markdown.text.length != length()) null else NoteEditing(styler.markdown).plan(action, selection())
    private fun put(plan: NoteEditPlan) {
        gesture = true
        try { text.replace(plan.start, plan.end, plan.replacement) } finally { gesture = false }
        select(plan.selection)
        draft.history.landed(plan.selection)
    }
    /** The keyboard starts over after the edit. Earlier, it would keep the old text and later replace the wrong part. */
    private fun finishingWord(edit: () -> Unit) {
        val wasComposing = composing
        if (wasComposing) BaseInputConnection.removeComposingSpans(text)
        edit()
        if (wasComposing) context.getSystemService(InputMethodManager::class.java).restartInput(this)
    }
    /**
     * Android goes to the cursor after every new layout, so styling the lines someone scrolls to would throw them back.
     * It also puts that off while a layout is pending, at times for good. [beforeDraw] repeats it until the cursor is in view,
     * because lines that get their styles on the way there can push it further.
     */
    override fun bringPointIntoView(offset: Int): Boolean {
        if (ready && follow < 0) return false
        return super.bringPointIntoView(offset).also { scrolled -> if (!scrolled && !isLayoutRequested) follow = -1 }
    }
    private fun bringCaretIntoView() { follow = selectionEnd.coerceAtLeast(0); invalidate() }

    // MARK: Find

    /** Selects a match and scrolls to it, also while the focus is in the find bar. */
    fun reveal(match: NoteSpan) { select(match); revealing = true; invalidate() }
    fun replace(span: NoteSpan, with: String) = finishingWord { (span.start + with.length).let { put(NoteEditPlan(span.start, span.end, with, NoteSpan(it, it))) } }

    /** True when it scrolled. Lines that get their styles on the way can move the match again. */
    private fun showSelection(): Boolean {
        val scroll = parent as? ScrollView ?: return false
        val layout = layout ?: return false
        val span = selection()
        val top = totalPaddingTop + layout.getLineTop(layout.getLineForOffset(span.start))
        val bottom = totalPaddingTop + layout.getLineBottom(layout.getLineForOffset(span.end))
        if (top >= scroll.scrollY && bottom <= scroll.scrollY + scroll.height) return false
        val before = scroll.scrollY
        scroll.scrollTo(0, (top + bottom - scroll.height) / 2)
        return scroll.scrollY != before
    }
    override fun onDraw(canvas: Canvas) {
        find?.let { drawMatches(canvas, it) }
        super.onDraw(canvas)
    }
    private fun drawMatches(canvas: Canvas, find: NoteFind) {
        val layout = layout ?: return
        if (find.matches.size == 0 || !getLocalVisibleRect(window)) return
        val first = layout.getLineStart(layout.getLineForVertical(window.top - totalPaddingTop))
        val last = layout.getLineEnd(layout.getLineForVertical(window.bottom - totalPaddingTop))
        val stroke = 1.5f * resources.displayMetrics.density
        canvas.save(); canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        for (index in find.matches.within(first, last)) {
            val match = find.matches[index]
            if (match.end > length()) break
            layout.getSelectionPath(match.start, match.end, matchPath)
            val current = index == find.current
            matchPaint.style = Paint.Style.FILL
            matchPaint.color = (if (current) PaletteTheme.tint(0x99FF9F0A, 0xBFFF9F0A) else PaletteTheme.tint(0x4DFFD60A, 0x73FFD60A)).toArgb()
            canvas.drawPath(matchPath, matchPaint)
            // The current one also differs in shape, not only in color.
            if (current) { matchPaint.style = Paint.Style.STROKE; matchPaint.strokeWidth = stroke; matchPaint.color = PaletteTheme.ink.toArgb(); canvas.drawPath(matchPath, matchPaint) }
        }
        canvas.restore()
    }

    // MARK: Keys

    override fun onCreateInputConnection(info: EditorInfo): InputConnection? = super.onCreateInputConnection(info)?.let { connection ->
        object : InputConnectionWrapper(connection, true) {
            override fun commitText(text: CharSequence, position: Int): Boolean =
                position == 1 && (text.contentEquals("\n") && onTyped(NoteAction.Newline) || text.contentEquals(" ") && onTyped(NoteAction.TypedSpace)) || super.commitText(text, position)
            override fun deleteSurroundingText(before: Int, after: Int): Boolean =
                before == 1 && after == 0 && onTyped(NoteAction.DeleteBackward) || super.deleteSurroundingText(before, after)
            override fun deleteSurroundingTextInCodePoints(before: Int, after: Int): Boolean =
                before == 1 && after == 0 && onTyped(NoteAction.DeleteBackward) || super.deleteSurroundingTextInCodePoints(before, after)
        }
    }
    /**
     * Gboard answers Ctrl+Z with an undo of its own for the last word, which damages text that was formatted since.
     * The Activity still sees every key, as a double tap on Ctrl can be a shortcut.
     */
    override fun onKeyPreIme(code: Int, event: KeyEvent): Boolean =
        if (travels(code, event) || formats && command(event) && chord(code, event) != null) { rootView.dispatchKeyEvent(event); true } else super.onKeyPreIme(code, event)
    private fun command(event: KeyEvent) = event.isCtrlPressed xor event.isMetaPressed
    private fun travels(code: Int, event: KeyEvent) = command(event) && !event.isAltPressed && (code == KeyEvent.KEYCODE_Z || code == KeyEvent.KEYCODE_Y && !event.isShiftPressed)
    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        if (travels(code, event)) {
            if (code == KeyEvent.KEYCODE_Z && !event.isShiftPressed) undo() else redo()
            return true
        }
        val chord = if (formats && command(event)) chord(code, event) else null
        if (chord != null) { if (event.repeatCount == 0) format(chord); return true }
        val plain = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed
        val handled = plain && when (code) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> !event.isShiftPressed && onKey(NoteAction.Newline)
            KeyEvent.KEYCODE_DEL -> !event.isShiftPressed && onKey(NoteAction.DeleteBackward)
            KeyEvent.KEYCODE_SPACE -> !event.isShiftPressed && onKey(NoteAction.TypedSpace)
            KeyEvent.KEYCODE_TAB -> onKey(if (event.isShiftPressed) NoteAction.Outdent else NoteAction.Indent)
            else -> false
        }
        return handled || super.onKeyDown(code, event)
    }
    override fun onTextContextMenuItem(id: Int): Boolean = when (id) {
        android.R.id.undo -> { undo(); true }
        android.R.id.redo -> { redo(); true }
        android.R.id.paste -> {
            val pasted = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.text
            pasted != null && onKey(NoteAction.PasteUrl(pasted.toString())) || super.onTextContextMenuItem(android.R.id.pasteAsPlainText)
        }
        else -> super.onTextContextMenuItem(id)
    }

    // MARK: Checkboxes and links

    /** A tap on `[ ]` ticks it and leaves the cursor where it was. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { pressedBox = boxAt(event.x, event.y); pressedLink = linkAt(event.x, event.y); pressedX = event.x; pressedY = event.y }
        val box = pressedBox ?: return onLinkTouch(event) || super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                pressedBox = null
                if (event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout() && boxAt(event.x, event.y)?.start == box.start) onKey(NoteAction.Tick(styler.markdown.indexAt(box.start)))
            }
            MotionEvent.ACTION_CANCEL -> pressedBox = null
        }
        return true
    }
    /** True when a tap opened a link. Until then Android sees every event, so holding and scrolling work as elsewhere. */
    private fun onLinkTouch(event: MotionEvent): Boolean {
        val link = pressedLink ?: return false
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        if (event.pointerCount > 1 || abs(event.x - pressedX) > slop || abs(event.y - pressedY) > slop || event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) pressedLink = null
        else if (event.actionMasked == MotionEvent.ACTION_UP) {
            pressedLink = null
            // Android must not also put the cursor there and open the keyboard.
            MotionEvent.obtain(event).let { it.action = MotionEvent.ACTION_CANCEL; super.onTouchEvent(it); it.recycle() }
            openLink(link)
            return true
        }
        return false
    }
    /** As in Tinycast, a link opens unless the cursor is in its line. There a tap moves the cursor, so the link can be edited. */
    private fun linkAt(x: Float, y: Float): String? {
        val layout = layout ?: return null
        if (!formats || styler.markdown.text.length != length()) return null
        val row = layout.getLineForVertical(y.toInt() - totalPaddingTop)
        val across = x - totalPaddingLeft
        if (y - totalPaddingTop !in layout.getLineTop(row).toFloat()..layout.getLineBottom(row).toFloat() || across !in layout.getLineLeft(row)..layout.getLineRight(row)) return null
        val near = layout.getOffsetForHorizontal(row, across)
        val line = styler.markdown.lines[styler.markdown.indexAt(layout.getLineStart(row))]
        if (line.contentEnd - line.start > NoteStyler.MAX_LINE) return null
        if (isFocused && styler.markdown.indexAt(line.start) in styler.markdown.indexesOf(selection())) return null
        val link = styler.markdown.linkAt(line, near) ?: return null
        return link.takeIf { runCatching { extensionLinkUri(it) }.isSuccess }
    }
    private fun boxAt(x: Float, y: Float): NoteLine? {
        val layout = layout ?: return null
        if (!formats || styler.markdown.text.length != length()) return null
        val row = layout.getLineForVertical(y.toInt() - totalPaddingTop)
        val line = styler.markdown.lines[styler.markdown.indexAt(layout.getLineStart(row))]
        if (line.checkbox < 0 || layout.getLineForOffset(line.checkbox) != row || y - totalPaddingTop > layout.getLineBottom(row)) return null
        val left = layout.getPrimaryHorizontal(line.checkbox); val right = layout.getPrimaryHorizontal(line.checkbox + 3)
        val slop = 4 * resources.displayMetrics.density
        return line.takeIf { x - totalPaddingLeft in minOf(left, right) - slop..minOf(left, right) + abs(right - left) + slop }
    }

    fun focusForTyping(keyboard: Boolean) {
        requestFocus()
        if (keyboard) post { context.getSystemService(InputMethodManager::class.java).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) }
    }

    companion object {
        /** Digits go by key, because Shift changes the character. */
        private fun chord(code: Int, event: KeyEvent): NoteAction? = when {
            !event.isShiftPressed && !event.isAltPressed -> when (code) {
                KeyEvent.KEYCODE_B -> NoteAction.Inline(NoteInlineStyle.BOLD)
                KeyEvent.KEYCODE_I -> NoteAction.Inline(NoteInlineStyle.ITALIC)
                KeyEvent.KEYCODE_E -> NoteAction.Inline(NoteInlineStyle.CODE)
                KeyEvent.KEYCODE_K -> NoteAction.Link
                else -> null
            }
            event.isShiftPressed && !event.isAltPressed -> when (code) {
                KeyEvent.KEYCODE_X -> NoteAction.Inline(NoteInlineStyle.STRIKETHROUGH)
                KeyEvent.KEYCODE_B -> NoteAction.Quote
                KeyEvent.KEYCODE_7 -> NoteAction.ListOf(NoteListStyle.ORDERED)
                KeyEvent.KEYCODE_8 -> NoteAction.ListOf(NoteListStyle.BULLET)
                KeyEvent.KEYCODE_9 -> NoteAction.ListOf(NoteListStyle.TASK)
                else -> null
            }
            event.isAltPressed && !event.isShiftPressed -> when (code) {
                KeyEvent.KEYCODE_C -> NoteAction.CodeBlock
                KeyEvent.KEYCODE_1 -> NoteAction.Heading(1)
                KeyEvent.KEYCODE_2 -> NoteAction.Heading(2)
                KeyEvent.KEYCODE_3 -> NoteAction.Heading(3)
                KeyEvent.KEYCODE_0 -> NoteAction.Heading(0)
                else -> null
            }
            else -> null
        }
    }
}
