@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.IDN

/** One search a provider ran for a reply. [query] is empty until the provider names it. */
internal data class AiSearchUse(val query: String = "", val state: State = State.RUNNING) {
    enum class State { RUNNING, DONE, FAILED, STOPPED }
    fun ended() = if (state == State.RUNNING) copy(state = State.STOPPED) else this

    companion object {
        private const val MAX_SAVED = 100
        fun encode(uses: List<AiSearchUse>): String = JSONArray(uses.take(MAX_SAVED).map { JSONArray(listOf(it.query, it.state.name)) }).toString()
        /** A search still marked as running belongs to a process that ended. Searches that can't be read are left out, so the chat still opens. */
        fun decode(text: String): List<AiSearchUse> = try { JSONArray(text).run { List(length()) { getJSONArray(it).run { AiSearchUse(getString(0), State.valueOf(getString(1))).ended() } } } }
            catch (_: JSONException) { emptyList() } catch (_: IllegalArgumentException) { emptyList() }
    }
}

/** A page a reply links to. */
internal data class AiSource(val title: String, val url: String) { val host get() = AiSearch.host(url).orEmpty() }

/** Web search that the provider runs itself. Droidcast never contacts a search engine. Ported from upstream's provider rules, citation links and source list. */
internal object AiSearch {
    /** Upstream's limit for one request. OpenAI's only limit also counts the pages a model opens, so it gets none. */
    const val MAX_USES = 5
    private const val MAX_SOURCES = 8
    private const val MAX_QUERY = 300
    private val hosts = mapOf(AiProvider.ANTHROPIC to "api.anthropic.com", AiProvider.OPENAI to "api.openai.com", AiProvider.OPENROUTER to "openrouter.ai")

    /** A search tool exists only at the provider's own address, not at a gateway that copies its format. A server on this device counts as the provider it was set up as. */
    fun offered(provider: AiProvider, endpoint: AiEndpoint): Boolean {
        val host = hosts[provider] ?: return false
        return endpoint.local || endpoint.host == host || provider == AiProvider.OPENROUTER && endpoint.host.endsWith(".$host")
    }
    fun offered(config: AiConfig) = offered(config.provider, config.endpoint)

    /** The basic version: later ones filter through code execution, which not every model runs. */
    fun anthropicTool(): JSONObject = JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", MAX_USES)

    private val address = Regex("https?://([^/?#\\s<>\"\\\\\\p{Cntrl}]+)[^\\s<>\"\\\\\\p{Cntrl}]*", RegexOption.IGNORE_CASE)
    private val hostName = Regex("[a-z0-9._-]{1,253}")
    /** The host a browser would open, or null for anything but a web address. What comes before an @ is not the host. */
    fun host(url: String): String? {
        val name = (if (url.length > 2048) null else address.matchEntire(url)?.groupValues?.get(1)?.substringAfterLast('@')?.substringBefore(':')) ?: return null
        // Other alphabets are shown in the coded form that is looked up, so letters that look alike can't pass for another site.
        return try { IDN.toASCII(name, IDN.ALLOW_UNASSIGNED).lowercase().removePrefix("www.").takeIf(hostName::matches) } catch (_: IllegalArgumentException) { null }
    }

    fun query(value: Any?): String = AiFiles.plain((value as? String).orEmpty()).take(MAX_QUERY)

    private val fence = Regex("```[\\s\\S]*?(```|$)")
    private val code = Regex("`[^`\\n]*`")
    // Bounded, so a reply full of brackets can't make this slow.
    private val link = Regex("\\[([^\\]\\n]{1,300})]\\((https?://[^)\\s]{1,2048})\\)")
    private val bare = Regex("https?://[^\\s<>\"'`)\\]]{1,2048}")
    private fun key(url: String) = url.lowercase().trimEnd('/')

    /** Every page a reply links to, once, in the order it names them. A code sample's addresses are not sources. */
    fun sources(text: String): List<AiSource> {
        if ("http" !in text) return emptyList()
        val prose = text.replace(fence, "").replace(code, "")
        val linked = link.findAll(prose).map { it.range.first to AiSource(it.groupValues[1].trim(), it.groupValues[2].replace("%28", "(").replace("%29", ")")) }.toList()
        val rest = prose.replace(link) { " ".repeat(it.value.length) }
        val loose = bare.findAll(rest).map { found -> found.value.trimEnd('.', ',', ';', ':', '!', '?', '*', '_').let { found.range.first to AiSource(it, it) } }
        return (linked + loose).sortedBy { it.first }.map { it.second }.filter { it.host.isNotEmpty() }
            .map { source -> AiFiles.plain(source.title).let { source.copy(title = if (it.isEmpty() || it.startsWith("http")) source.host else it) } }
            .distinctBy { key(it.url) }.take(MAX_SOURCES)
    }
}

/** Collects what a provider says about its searches and sources while a reply streams in. */
internal class AiSearchLog {
    private class Entry(val id: String, val index: Int, var query: String) { val input = StringBuilder(); var state = AiSearchUse.State.RUNNING }
    private val entries = mutableListOf<Entry>()
    private val linked = HashSet<String>()
    val uses: List<AiSearchUse> get() = entries.map { AiSearchUse(it.query, it.state) }

    fun start(id: String, index: Int, query: Any? = null) {
        if (entries.size >= MAX_SEARCHES) throw AiFailure(R.string.ai_the_provider_searched_too_many_times_so)
        entries += Entry(id, index, AiSearch.query(query))
    }
    /** Part of the JSON that holds the query. False when [index] isn't a search. */
    fun input(index: Int, part: String): Boolean {
        val entry = entries.lastOrNull { it.index == index } ?: return false
        if (entry.input.length + part.length <= MAX_INPUT) entry.input.append(part)
        return true
    }
    /** The block that asked for a search is complete, so its query can be read. */
    fun asked(index: Int) {
        val entry = entries.lastOrNull { it.index == index && it.input.isNotEmpty() } ?: return
        try { AiSearch.query(JSONObject(entry.input.toString()).opt("query")).ifEmpty { null }?.let { entry.query = it } } catch (_: JSONException) { } catch (_: StackOverflowError) { }
    }
    fun finish(id: String, failed: Boolean, query: Any? = null) {
        val entry = entries.lastOrNull { it.id == id } ?: return
        entry.state = if (failed) AiSearchUse.State.FAILED else AiSearchUse.State.DONE
        AiSearch.query(query).ifEmpty { null }?.let { entry.query = it }
    }
    fun drop(id: String) { entries.removeAll { it.id == id } }
    /** A search that was asked for but not run belongs to no finished reply. */
    fun dropRunning() { entries.removeAll { it.state == AiSearchUse.State.RUNNING } }

    /** The Markdown link to put after the words that cite [url], or null when [text] already has it. */
    fun link(text: CharSequence, url: String): String? {
        val host = AiSearch.host(url) ?: return null
        if (linked.size >= MAX_LINKS || !linked.add(url) || text.contains(url)) return null
        return " ([$host](${url.replace("(", "%28").replace(")", "%29")}))"
    }
    private companion object { const val MAX_SEARCHES = 200; const val MAX_LINKS = 100; const val MAX_INPUT = 8_000 }
}

/** Shows what the open chat uses, and turns web search on or off for it. */
@Composable
internal fun AiChatOptions(ai: Ai, config: AiConfig) {
    val offered = AiSearch.offered(config)
    if (!offered) { if (ai.chat.messages.isNotEmpty()) AiChatCaption(ai, config); return }
    @Composable fun Toggle() = AiChip(if (ai.searching) tr(R.string.ai_web_search_on) else tr(R.string.ai_web_search_off), ai.searching, "ai-search-toggle") { ai.searchWeb(!ai.searching) }
    @Composable fun Details() {
        if (ai.chat.messages.isNotEmpty()) AiChatCaption(ai, config)
        if (ai.searching) Text(tr(R.string.ai_can_send_words_from_this_chat_to_a_web, config.provider.label), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary,
            modifier = Modifier.testTag("ai-search-note").semantics { liveRegion = LiveRegionMode.Polite })
    }
    // Large text needs the whole width.
    if (LocalDensity.current.fontScale >= 1.3f) Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Toggle(); Details() }
    else Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Toggle(); Column(Modifier.weight(1f)) { Details() } }
}

@Composable
internal fun AiSearchRow(use: AiSearchUse) {
    val failed = use.state == AiSearchUse.State.FAILED
    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().testTag("ai-search")) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (use.state == AiSearchUse.State.RUNNING) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            else Glyph(if (failed) "close" else "search", if (failed) MaterialTheme.colorScheme.error else PaletteTheme.secondary, 16)
            Column(Modifier.weight(1f)) {
                Text(when (use.state) { AiSearchUse.State.RUNNING -> tr(R.string.ai_searching_the_web); AiSearchUse.State.DONE -> tr(R.string.ai_searched_the_web); AiSearchUse.State.FAILED -> tr(R.string.ai_web_search_failed); AiSearchUse.State.STOPPED -> tr(R.string.ai_web_search_stopped) },
                    fontSize = 12.sp, fontWeight = FontWeight.Medium, color = if (failed) MaterialTheme.colorScheme.error else PaletteTheme.ink, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (use.query.isNotEmpty()) Text(use.query, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = PaletteTheme.secondary)
            }
        }
    }
}

/** The pages a finished reply links to. Nothing is loaded from them until one is opened in the browser. */
@Composable
internal fun AiSources(text: String, searched: Boolean) {
    val found by produceState<List<AiSource>?>(null, text) { value = withContext(Dispatchers.Default) { AiSearch.sources(text) } }
    val sources = found ?: return
    val links = LocalUriHandler.current
    if (sources.isEmpty()) { if (searched) AiNote(tr(R.string.ai_the_provider_named_no_sources_for_this_reply), false, "ai-no-sources"); return }
    Text(tr(R.string.ai_sources), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp).semantics { heading() })
    FlowRow(Modifier.testTag("ai-sources"), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        sources.forEach { source ->
            fun open() { runCatching { links.openUri(source.url) } }
            // The title is the model's own words, so the host is always shown with it.
            Surface(onClick = ::open, color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp),
                modifier = Modifier.heightIn(min = 48.dp).widthIn(max = 280.dp).testTag("ai-source").clearAndSetSemantics {
                    contentDescription = if (source.title == source.host) tr(R.string.ai_source, source.host) else tr(R.string.ai_source_2, source.title, source.host)
                    role = Role.Button; onClick(tr(R.string.ai_open_in_browser)) { open(); true }
                }) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalArrangement = Arrangement.Center) {
                    // A long host ends with the part that says whose site it is, so it is never cut.
                    if (source.title != source.host) Text(source.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(source.host, fontSize = if (source.title == source.host) 13.sp else 12.sp, color = if (source.title == source.host) PaletteTheme.ink else PaletteTheme.secondary)
                }
            }
        }
    }
}

/** Part of a preset, shown only when the provider that is set up can search. */
@Composable
internal fun AiSearchPresetSwitch(provider: AiProvider, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).toggleable(on, role = Role.Switch, onValueChange = change).testTag("ai-edit-search"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(tr(R.string.ai_web_search), fontSize = 14.sp)
            Text(tr(R.string.ai_starts_chats_with_web_search_on_so_can_send, provider.label), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
        }
        Switch(on, null)
    }
}
