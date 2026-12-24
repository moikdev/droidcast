package dev.tinycast.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

/** Color and currency answers above the search results. [Command.icon] tells the kinds apart. */
internal object LeadCards {
    const val COLOR = "color"
    const val PENDING = "rates-pending"
    const val FAILED = "rates-failed"
    private val date get() = DateTimeFormatter.ofPattern(tr(R.string.launcher_date_pattern), Languages.locale)

    /** [results] are already the matches for [query]. A leading # also searches notes, which keep working below the card. */
    fun add(results: MutableList<Command>, query: String, rates: ExchangeRates) {
        val askedAt = rates.askedAt(query)
        val card = color(query) ?: CurrencyConversion.parse(query)?.let { conversion(it, rates, askedAt) } ?: return
        if (Calculator.evaluateSearch(query) != null) return
        // `#add` and `#2024` are colors and note searches. A note with that word in its title, or a number at its start, stays first.
        val word = query.trim().removePrefix("#")
        val first = if (!query.startsWith('#')) 0 else results.takeWhile { if (word.all(Char::isLetter)) it.title.contains(word, true) else it.title.startsWith(word, true) }.size
        results.add(first, card)
    }

    private fun color(query: String) = ColorValue.parse(query)?.let {
        Command("result", it.hex, query.trim(), Kind.CALC, COLOR, payload = it.hex)
    }

    private fun conversion(conversion: CurrencyConversion, rates: ExchangeRates, askedAt: Long): Command {
        fun card(title: String, icon: String) = Command("result", title, conversion.expression, Kind.CALC, icon)
        return when (val state = rates.state(conversion.feeds, askedAt)) {
            ExchangeRates.State.Pending -> card(tr(R.string.launcher_getting_rates), PENDING)
            is ExchangeRates.State.Failed -> card(if (state.offline) tr(R.string.launcher_couldnt_get_rates_check_your_connection) else tr(R.string.launcher_the_rate_service_isnt_working_right_now), FAILED)
            is ExchangeRates.State.Ready -> {
                val answer = conversion.convert(state.quotes::get) ?: return card(tr(R.string.launcher_no_rate_for_to, conversion.from.code, conversion.to.code), FAILED)
                val note = answer.date?.let {
                    listOfNotNull(tr(R.string.launcher_couldnt_update).takeIf { !state.current }, tr(R.string.launcher_rates_from, date.format(it)), conversion.feeds.joinToString { feed -> feed.source }).joinToString(" · ")
                }.orEmpty()
                card(CurrencyConversion.format(answer.value, conversion.to, grouped = true), "calculator")
                    .copy(payload = CurrencyConversion.format(answer.value, conversion.to, grouped = false), note = note)
            }
        }
    }

    fun actionTitle(command: Command) = when (command.icon) {
        COLOR -> tr(R.string.launcher_copy_color)
        PENDING -> tr(R.string.launcher_getting_rates)
        FAILED -> tr(R.string.launcher_try_again)
        else -> tr(R.string.launcher_copy_answer)
    }
    fun colorFormats(command: Command): List<String> = if (command.icon == COLOR) ColorValue.parse(command.subtitle)?.formats.orEmpty() else emptyList()
    fun retry(query: String, rates: ExchangeRates) { CurrencyConversion.parse(query)?.let { rates.refresh(it.feeds, force = true) } }
}

/** Draws color and rate cards; [calculator] draws everything that has a plain answer. */
@Composable
internal fun LeadCard(command: Command, query: String, rates: ExchangeRates, active: Boolean, run: () -> Unit, actions: () -> Unit, calculator: @Composable () -> Unit) {
    if (command.icon == LeadCards.PENDING) LaunchedEffect(query) {
        delay(200) // Someone still typing may be on the way to another query.
        CurrencyConversion.parse(query)?.let { rates.refresh(it.feeds) }
    }
    when (command.icon) {
        LeadCards.COLOR -> {
            val color = ColorValue.parse(command.subtitle) ?: return // The payload is already rounded to 8 bits.
            Row(Modifier.leadCard(active, run, actions, tr(R.string.launcher_color, color.formats.joinToString())), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                Swatch(color)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(command.title, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
                    color.formats.drop(1).forEach { Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary) }
                }
            }
        }
        LeadCards.PENDING, LeadCards.FAILED -> Column(
            Modifier.leadCard(active, run, actions, "${command.subtitle}. ${command.title}", clickLabel = if (command.icon == LeadCards.FAILED) tr(R.string.try_again) else null).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            Text(command.subtitle, fontSize = 18.sp, lineHeight = 24.sp)
            Text(command.title, fontSize = 14.sp, lineHeight = 20.sp, color = PaletteTheme.secondary)
            if (command.icon == LeadCards.FAILED) Text(tr(R.string.try_again), fontSize = 14.sp, lineHeight = 20.sp, color = PaletteTheme.accent)
        }
        else -> calculator()
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.leadCard(active: Boolean, run: () -> Unit, actions: () -> Unit, description: String, clickLabel: String? = null): Modifier {
    val shape = RoundedCornerShape(PaletteTheme.rowRadius)
    return fillMaxWidth().heightIn(min = 118.dp).clip(shape).background(if (active) PaletteTheme.selection else PaletteTheme.hover)
        .border(1.dp, PaletteTheme.separator, shape)
        .combinedClickable(onClickLabel = clickLabel, onClick = run, onLongClick = actions, onLongClickLabel = tr(R.string.open_actions), role = Role.Button)
        .semantics { selected = active; contentDescription = description }.testTag("result-result").padding(18.dp)
}

@Composable
private fun Swatch(color: ColorValue) {
    val shape = RoundedCornerShape(PaletteTheme.rowRadius)
    Box(Modifier.size(82.dp).clip(shape).drawBehind {
        // A checkerboard shows how much of a translucent color lets through.
        if (color.hasAlpha) {
            drawRect(Color.White)
            val cell = 8.dp.toPx()
            for (y in 0..(size.height / cell).toInt()) for (x in 0..(size.width / cell).toInt())
                if ((x + y) % 2 == 1) drawRect(Color(0xFFBDBDBD), Offset(x * cell, y * cell), Size(cell, cell))
        }
        drawRect(Color(color.argb))
    }.border(1.dp, PaletteTheme.border, shape))
}
