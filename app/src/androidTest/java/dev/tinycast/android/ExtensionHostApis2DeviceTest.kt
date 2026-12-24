package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Launching other extensions, toast buttons, files, zlib and WebSocket, through the shipping runtime with owned scripts. */
@RunWith(AndroidJUnit4::class)
class ExtensionHostApis2DeviceTest {
    companion object {
        private const val ID = "host-api2-source"; private const val OTHER = "host-api2-target"
        private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
        private fun directory(id: String) = File(target.filesDir, "extensions/$id")
        private fun install(id: String, title: String, owner: String, command: String, code: String, argument: String) {
            assertTrue(directory(id).mkdirs()); File(directory(id), "$command.js").writeText(code)
            File(directory(id), "package.json").writeText("""{"name":"$id","commands":[{"name":"$command","title":"$title command","mode":"view","arguments":[{"name":"$argument","type":"text"}]}]}""")
            File(directory(id), ".tinycast-store.json").writeText(StoreExtension(id, id, title, "", "Test", owner, "https://example.com", "", "", 1).json().toString())
        }
        // The catalog scans once at startup, so the fixtures must exist before the activity does.
        @BeforeClass @JvmStatic fun install() {
            remove()
            install(ID, "Source", "test", "probe", """
                const React=require('react'),api=require('@raycast/api'),zlib=require('node:zlib'),fs=require('fs');
                const Script=Object.getPrototypeOf(async function(){}).constructor;
                module.exports.default=props=>{
                  const [out,setOut]=React.useState('running');
                  React.useEffect(()=>{new Script('api','zlib','fs',props.arguments.script)(api,zlib,fs).then(v=>setOut('done:'+JSON.stringify(v===undefined?null:v)),e=>setOut('failed:'+e.message))},[]);
                  return React.createElement(api.List,{filtering:false},React.createElement(api.List.Item,{title:out}));
                };""", "script")
            install(OTHER, "Target", "neighbor", "child", """
                const React=require('react'),api=require('@raycast/api');
                module.exports.default=props=>React.createElement(api.Detail,{markdown:'received '+JSON.stringify([props.arguments.topic,props.fallbackText,props.launchContext,api.environment.extensionName])});""", "topic")
        }
        @AfterClass @JvmStatic fun remove() = listOf(ID, OTHER).forEach { id ->
            directory(id).deleteRecursively(); File(target.filesDir, "extension-data/$id").deleteRecursively()
            target.getSharedPreferences("extension-$id", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val store get() = compose.activity.store
    private val catalog get() = store.extensions
    private val extension get() = catalog.installed.single { it.listing.id == ID }

    @Before fun ready() { compose.waitUntil(20000) { !store.loading } }
    @After fun leave() { compose.runOnUiThread { store.reset() } }

    private fun run(code: String) {
        compose.runOnUiThread { store.reset(); catalog.launch(extension, extension.commands.single(), mapOf("script" to code)); store.dialog = "extension-run" }
        compose.waitForIdle()
    }
    private fun output(): String? = activeRoot(catalog.runtimeTree)?.nodes("List.Item")?.firstOrNull()?.props()?.optString("title")
    private fun result(): String {
        compose.waitUntil(30000) { catalog.runtimeError != null || output().let { it != null && it != "running" } }
        assertNull(catalog.runtimeError, catalog.runtimeError); return output()!!
    }
    private fun values(): JSONArray = result().let { assertTrue(it, it.startsWith("done:")); JSONArray(it.removePrefix("done:")) }
    private fun failure(): String = result().let { assertTrue(it, it.startsWith("failed:")); it.removePrefix("failed:") }
    private fun awaitPrompt() { compose.waitUntil(30000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() } }
    private fun prompt(button: String) {
        awaitPrompt(); val asked = catalog.prompts.current
        // A cautious question ignores an early yes.
        compose.waitUntil(5000) { compose.onNodeWithTag("extension-prompt-$button").performClick(); compose.waitForIdle(); catalog.prompts.current !== asked }
    }

    private val launch = "await api.launchCommand({name:'child',extensionName:'$OTHER',ownerOrAuthorName:'neighbor',type:api.LaunchType.UserInitiated,arguments:{topic:'café'},fallbackText:'typed',context:{n:[1,{deep:true}]}})"
    @Test fun anotherExtensionRunsOnlyAfterConsentAndGetsTheData() {
        run(launch); awaitPrompt()
        compose.onNodeWithText("Run “Target command”?").assertIsDisplayed()
        compose.onNodeWithText("Source wants to run this command from Target. It also sends information to it.").assertIsDisplayed()
        assertEquals(ID, catalog.running!!.first.listing.id)
        prompt("dismiss"); assertEquals("You chose not to run this command", failure()); assertEquals(ID, catalog.running!!.first.listing.id)
        run(launch); prompt("confirm")
        compose.waitUntil(30000) { activeRoot(catalog.runtimeTree)?.props()?.optString("markdown")?.startsWith("received ") == true }
        assertEquals(OTHER, catalog.running!!.first.listing.id)
        assertEquals("""["café","typed",{"n":[1,{"deep":true}]},"$OTHER"]""", activeRoot(catalog.runtimeTree)!!.props().getString("markdown").removePrefix("received "))
        assertNull(catalog.prompts.current)
    }

    @Test fun anEnterMeantForSomethingElseDoesNotRunTheOtherExtension() {
        instrumentation.setInTouchMode(false)
        run(launch); awaitPrompt()
        compose.waitUntil(5000) { listOf("confirm", "dismiss").any { button ->
            compose.onNodeWithTag("extension-prompt-$button").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } } }
        // A slow emulator can lose the first key while the question's window takes over.
        compose.waitUntil(30000) { catalog.prompts.current == null || run { instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER); catalog.prompts.current == null } }
        assertEquals("You chose not to run this command", failure()); assertEquals(ID, catalog.running!!.first.listing.id)
    }

    @Test fun itsOwnCommandRunsWithoutAQuestion() {
        run("await api.launchCommand({name:'probe',type:api.LaunchType.UserInitiated,arguments:{script:\"return ['second run']\"}})")
        assertEquals("""["second run"]""", values().toString())
        assertNull(catalog.prompts.current); assertEquals(ID, catalog.running!!.first.listing.id)
    }

    @Test fun aLaunchThatCannotWorkFailsWithoutAskingOrAfterTheTargetIsGone() {
        run("const e=[];for(const o of [{name:'child',extensionName:'nowhere',ownerOrAuthorName:'x'},{name:'child',extensionName:'$OTHER',ownerOrAuthorName:'x'},{name:'nope',extensionName:'$OTHER',ownerOrAuthorName:'neighbor'},{name:'child',extensionName:'$OTHER'},{name:'child',extensionName:'$OTHER',ownerOrAuthorName:'neighbor',arguments:{other:'x'}}])try{await api.launchCommand({type:'userInitiated',...o});e.push('launched')}catch(x){e.push(x.message)}return e")
        val errors = values()
        listOf("x/nowhere is not installed", "x/$OTHER is not installed", "unavailable", "ownerOrAuthorName", "undeclared").forEachIndexed { index, part -> assertTrue(errors.getString(index), part in errors.getString(index)) }
        val installed = directory(OTHER); val moved = File(target.cacheDir, "moved-target")
        run(launch); awaitPrompt()
        assertTrue(installed.renameTo(moved))
        try { prompt("confirm"); assertTrue(failure().contains("unavailable")); assertEquals(ID, catalog.running!!.first.listing.id) } finally { assertTrue(moved.renameTo(installed)) }
        run(launch); awaitPrompt(); compose.runOnUiThread { store.reset() }; compose.waitForIdle()
        assertNull(catalog.running); assertNull(catalog.prompts.current)
    }

    @Test fun toastButtonsGetTheLiveToastAndStaleOnesDoNothing() {
        run("""const old=await api.showToast({title:'Old',primaryAction:{title:'Old action',onAction:()=>api.LocalStorage.setItem('ran','old')}});
            const toast=await api.showToast({style:api.Toast.Style.Failure,title:'Could not load',message:'No network',
              primaryAction:{title:'Retry',onAction:async t=>{t.style=api.Toast.Style.Success;t.title='Loaded';t.message=String(t===toast);t.primaryAction={title:'Hide',onAction:t=>t.hide()};t.secondaryAction=undefined}},
              secondaryAction:{title:'Copy error',onAction:()=>api.Clipboard.copy('fixture error')}});
            old.title='Changed old';await old.hide();return [1]""")
        values(); compose.waitForIdle()
        val first = catalog.runtimeToast!!
        compose.onNodeWithTag("extension-toast").assertIsDisplayed(); compose.onNodeWithText("Could not load").assertIsDisplayed()
        // What TalkBack announces has to say that it failed.
        compose.onNodeWithText("Could not load").assertContentDescriptionEquals("Failed").assert(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion))
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(target.getExternalFilesDir(null), "toast-failure.png"))
        compose.onNodeWithText("Changed old").assertDoesNotExist()
        compose.onNodeWithTag("extension-toast-action-1").assertTextEquals("Copy error").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))
        compose.onNodeWithTag("extension-toast-action-0").assertTextEquals("Retry").performClick()
        compose.waitUntil(10000) { catalog.runtimeToast?.let { it.title == "Loaded" && it.message == "true" && it.actions.map { a -> a.title } == listOf("Hide") } == true }
        assertEquals("success", catalog.runtimeToast!!.style); assertNotSame(first, catalog.runtimeToast)
        compose.waitForIdle(); compose.onNodeWithTag("extension-toast-action-0").assertTextEquals("Hide").performClick()
        compose.waitUntil(10000) { catalog.runtimeToast == null }
        compose.waitForIdle(); compose.onNodeWithTag("extension-toast").assertDoesNotExist()
        run("await api.showToast({title:'Ready',primaryAction:{title:'Break',onAction:()=>{throw new Error('fixture broke')}}});return [(await api.LocalStorage.getItem('ran'))??null]")
        assertEquals("[null]", values().toString())
        compose.waitForIdle(); compose.onNodeWithTag("extension-toast-action-0").performClick()
        compose.waitUntil(10000) { catalog.runtimeError?.contains("fixture broke") == true }
        compose.waitForIdle(); compose.onNodeWithTag("extension-toast").assertDoesNotExist()
        compose.runOnUiThread { store.reset() }; assertNull(catalog.runtimeToast)
        run("await api.showToast({title:'Plain'});return [1]"); values()
        compose.waitForIdle(); compose.onNodeWithTag("extension-toast").assertDoesNotExist(); assertEquals("Plain", catalog.runtimeStatus)
    }

    @Test fun aPressThatBeganOnAnotherToastRunsNothing() {
        run("""await api.LocalStorage.removeItem('ran');await api.showToast({title:'First',primaryAction:{title:'Keep',onAction:()=>api.LocalStorage.setItem('ran','first')}});
            while(await api.LocalStorage.getItem('swap')!=='now')await new Promise(r=>setTimeout(r,50));await api.LocalStorage.removeItem('swap');
            await api.showToast({title:'Second',primaryAction:{title:'Delete',onAction:()=>api.LocalStorage.setItem('ran','second')}});return [1]""")
        compose.waitUntil(30000) { catalog.runtimeToast?.title == "First" }
        compose.waitForIdle(); compose.onNodeWithTag("extension-toast-action-0").performTouchInput { down(center) }
        val saved = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        synchronized(saved) { saved.edit().putString("local", JSONObject(saved.getString("local", "{}")!!).put("swap", "now").toString()).commit() }
        compose.waitUntil(10000) { catalog.runtimeToast?.title == "Second" }
        values(); compose.waitForIdle()
        compose.onNodeWithTag("extension-toast-action-0").assertTextEquals("Delete")
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle(); Thread.sleep(1500)
        assertFalse(JSONObject(saved.getString("local", "{}")!!).has("ran"))
        compose.onNodeWithTag("extension-toast-action-0").performClick()
        compose.waitUntil(10000) { JSONObject(saved.getString("local", "{}")!!).optString("ran") == "second" }
    }

    @Test fun aToastDoesNotOutliveTheEngineThatShowedIt() {
        run("""if(await api.LocalStorage.getItem('rotated'))return ['again'];await api.LocalStorage.setItem('rotated',1);
            await api.showToast({title:'Before',primaryAction:{title:'Act',onAction:()=>{}}});return [1]""")
        try {
            values(); assertEquals("Before", catalog.runtimeToast!!.title)
            compose.activityRule.scenario.recreate()
            compose.waitUntil(30000) { output()?.contains("again") == true }
            assertNull(catalog.runtimeToast); compose.waitForIdle(); compose.onNodeWithTag("extension-toast").assertDoesNotExist()
        } finally { target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().remove("local").commit() }
    }

    @Test fun ownFilesOpenThroughOneReadOnlyAddress() {
        val started = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.component?.packageName == target.packageName) return null
                started += intent; return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            run("""const dir=api.environment.supportPath,e=[];fs.mkdirSync(dir+'/out',{recursive:true});fs.writeFileSync(dir+'/out/a b.txt','fixture text');fs.writeFileSync(dir+'/fake.APK','x');
                await api.open(dir+'/out/a b.txt');await api.open('file://'+encodeURI(dir)+'/out/a%20b.txt');await api.open(dir+'/out');
                for(const p of ['/data/data/${target.packageName}/databases','${directory(OTHER).path}/child.js',dir+'/../$OTHER',dir+'/none.txt',dir+'/fake.APK','raycast://extensions/neighbor/$OTHER'])try{await api.open(p);e.push('opened')}catch(x){e.push(x.message)}
                return e""")
            val errors = values()
            listOf("own package", "own package", "own package", "does not exist", "app packages", "Look for “$OTHER”").forEachIndexed { index, part -> assertTrue(errors.getString(index), part in errors.getString(index)) }
            assertEquals(3, started.size); assertEquals(started[0].data, started[1].data)
            val file = started[0].data!!
            assertEquals("text/plain", started[0].type); assertEquals(DocumentsContract.Document.MIME_TYPE_DIR, started[2].type)
            started.forEach { assertEquals("content", it.data!!.scheme); assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, it.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)) }
            val resolver = target.contentResolver
            assertEquals("fixture text", resolver.openInputStream(file)!!.use { it.readBytes().decodeToString() })
            assertThrows(FileNotFoundException::class.java) { resolver.openOutputStream(file, "w") }
            resolver.query(file, null, null, null, null)!!.use { assertTrue(it.moveToFirst()); assertEquals("a b.txt", it.getString(it.getColumnIndexOrThrow("_display_name"))); assertEquals(12, it.getInt(it.getColumnIndexOrThrow("_size"))) }
            val children = DocumentsContract.buildChildDocumentsUri(file.authority, DocumentsContract.getDocumentId(started[2].data))
            resolver.query(children, null, null, null, null)!!.use { assertEquals(1, it.count) }
            // As after uninstalling: the address someone still holds stops working.
            val moved = File(target.cacheDir, "moved-source")
            assertTrue(directory(ID).renameTo(moved))
            try { assertThrows(FileNotFoundException::class.java) { resolver.openInputStream(file) } } finally { assertTrue(moved.renameTo(directory(ID))) }
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun zlibMatchesNode() {
        run("""const text='café 🌱 '.repeat(2000),out=[];
            for(const [w,r] of [['gzip','gunzip'],['deflate','inflate'],['deflateRaw','inflateRaw']]){const small=zlib[w+'Sync'](text);out.push(small.length<1000&&zlib[r+'Sync'](small).toString()===text)}
            out.push(zlib.brotliDecompressSync(Buffer.from('0b028068656c6c6f03','hex')).toString());
            out.push(await new Promise((ok,no)=>zlib.brotliDecompress(Buffer.from('0b028068656c6c6f03','hex'),(e,v)=>e?no(e):ok(v.toString()))));
            out.push(await new Promise((ok,no)=>{const s=zlib.createBrotliDecompress(),parts=[];s.on('data',c=>parts.push(c));s.on('error',no);s.on('end',()=>ok(Buffer.concat(parts).toString()));s.write(Buffer.from('0b0280','hex'));s.end(Buffer.from('68656c6c6f03','hex'))}));
            for(const f of [()=>zlib.gunzipSync(Buffer.from('nope, not gzip')),()=>zlib.inflateSync(zlib.deflateSync(text).subarray(0,20)),()=>zlib.brotliDecompressSync(Buffer.alloc(40,255))])try{f();out.push('no error')}catch(e){out.push(e.code)}
            return out""")
        assertEquals("""[true,true,true,"hello","hello","hello","Z_DATA_ERROR","Z_BUF_ERROR","Z_DATA_ERROR"]""", values().toString())
    }

    /** Echoes frames over real TLS on localhost and says goodbye when asked. */
    private class EchoServer : AutoCloseable {
        private val tls = LoopbackTls("websocket-fixture"); val url = "wss://localhost:${tls.server.localPort}/echo"
        @Volatile var ended = 0; @Volatile var request = ""
        init { thread(isDaemon = true) { while (!tls.server.isClosed) runCatching { val socket = tls.server.accept(); thread(isDaemon = true) { try { socket.use { serve(it) } } catch (_: Exception) { } finally { ended++ } } } } }
        private fun serve(socket: java.net.Socket) {
            val input = DataInputStream(socket.getInputStream()); val output = socket.getOutputStream(); val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.readByte().toInt().toChar())
            request = head.toString()
            val key = Regex("Sec-WebSocket-Key: (\\S+)").find(head)!!.groupValues[1]
            val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
            output.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n${if ("Sec-WebSocket-Protocol:" in head) "Sec-WebSocket-Protocol: fixture\r\n" else ""}\r\n".toByteArray())
            while (true) {
                val opcode = input.readUnsignedByte() and 15; val length = input.readUnsignedByte() and 127; check(length < 126)
                val mask = ByteArray(4).also(input::readFully); val bytes = ByteArray(length).also(input::readFully)
                for (index in bytes.indices) bytes[index] = (bytes[index].toInt() xor mask[index % 4].toInt()).toByte()
                if (bytes.decodeToString() == "big") {
                    output.write(byteArrayOf(0x81.toByte(), 127) + java.nio.ByteBuffer.allocate(8).putLong(BIG.length.toLong()).array() + BIG.toByteArray()); output.flush(); continue
                }
                val bye = bytes.decodeToString() == "bye"
                output.write(byteArrayOf((0x80 or if (bye) 8 else opcode).toByte(), if (bye) 5 else length.toByte()) + if (bye) byteArrayOf(0x0f, 0xa0.toByte()) + "end".toByteArray() else bytes); output.flush()
                if (opcode == 8) return
            }
        }
        override fun close() = tls.close()
        companion object { val BIG = "\"".repeat(1_000_000) }
    }

    @Test fun largeMessagesAreNotPreparedOnTheMainThread() = EchoServer().use { server ->
        val started = System.nanoTime(); JSONObject.quote(JSONObject.quote(EchoServer.BIG)); val cost = System.nanoTime() - started
        var held = 0; var from = 0L
        compose.runOnUiThread { android.os.Looper.getMainLooper().setMessageLogging { line ->
            if (line.startsWith(">")) from = System.nanoTime() else if (from != 0L && System.nanoTime() - from > cost / 2) held++ } }
        try {
            run("""const s=new WebSocket('${server.url}');await new Promise((ok,no)=>{s.onopen=ok;s.onerror=e=>no(new Error(e.message))});let total=0;
                for(let i=0;i<8;i++)total+=await new Promise((ok,no)=>{s.onmessage=e=>ok(e.data.length);s.onclose=e=>no(new Error(e.reason));s.send('big')});return [total]""")
            assertEquals("[8000000]", values().toString())
        } finally { compose.runOnUiThread { android.os.Looper.getMainLooper().setMessageLogging(null) } }
        assertTrue("Work of ${cost / 1_000_000} ms held the main thread $held times", held < 4)
    }

    @Test fun webSocketTalksOverTlsAndEndsWithTheCommand() = EchoServer().use { server ->
        run("""const s=new WebSocket('${server.url}',['fixture']),got=[];
            await new Promise((ok,no)=>{s.onopen=ok;s.onerror=e=>no(new Error(e.message))});got.push(s.protocol);
            const next=()=>new Promise((ok,no)=>{s.onmessage=e=>ok(e.data);s.onclose=e=>no(new Error(JSON.stringify([got,e.code,e.reason])))});
            let n=next();s.send('hé 🌱');got.push(await n);n=next();s.send(new Uint8Array([1,2,255]));got.push([...new Uint8Array(await n)]);
            s.send('bye');got.push(await new Promise(ok=>{s.onclose=e=>ok([e.code,e.reason,e.wasClean])}));got.push(s.readyState);return got""")
        assertEquals("""["fixture","hé 🌱",[1,2,255],[4000,"end",true],3]""", values().toString())
        assertTrue(server.request.startsWith("GET /echo HTTP/1.1"))
        compose.waitUntil(5000) { server.ended == 1 }
        run("const s=new WebSocket('${server.url}');await new Promise((ok,no)=>{s.onopen=ok;s.onerror=e=>no(new Error(e.message))});return ['open']"); values()
        assertEquals(1, server.ended)
        compose.runOnUiThread { store.reset() }
        compose.waitUntil(5000) { server.ended == 2 }
    }

    @Test fun webSocketRefusesPlainAddressesAndUntrustedServers() {
        val attempt = "const attempt=url=>new Promise(ok=>{const s=new WebSocket(url);s.onopen=()=>ok('open');s.onerror=e=>ok(e.message)});"
        run("$attempt return [await attempt('ws://localhost:9/'),await attempt('wss://localhost:9/')]")
        val errors = values(); assertTrue(errors.toString(), "wss://" in errors.getString(0) && "Could not connect" in errors.getString(1))
        // The certificate is trusted here, but only for localhost.
        EchoServer().use { server ->
            run("$attempt return [await attempt('${server.url.replace("localhost", "127.0.0.1")}')]")
            assertTrue(values().getString(0).contains("certificate"))
        }
    }
}
