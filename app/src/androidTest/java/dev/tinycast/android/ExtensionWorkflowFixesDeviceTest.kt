package dev.tinycast.android

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

/** Gaps found by running Store commands (#95), reproduced with an owned extension. */
@RunWith(AndroidJUnit4::class)
class ExtensionWorkflowFixesDeviceTest {
    companion object {
        private const val ID = "workflow-fixes"
        private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val directory get() = File(target.filesDir, "extensions/$ID")
        private fun options(count: Int) = (1..count).joinToString(",") { """{"title":"Option ${it.toString().padStart(2, '0')}","value":"value-$it"}""" }
        // The catalog scans once at startup, so the fixture must exist before the activity does.
        @BeforeClass @JvmStatic fun install() {
            remove(); assertTrue(directory.mkdirs())
            File(directory, "form.js").writeText("""
                const React=require('react'),api=require('@raycast/api');
                module.exports.default=()=>{const [v,set]=React.useState('value-1');
                  return React.createElement(api.Form,null,
                    React.createElement(api.Form.Dropdown,{id:'long',title:'Long',value:v,onChange:set},Array.from({length:30},(_,i)=>React.createElement(api.Form.Dropdown.Item,{key:i,value:'value-'+(i+1),title:'Option '+String(i+1).padStart(2,'0')}))),
                    React.createElement(api.Form.Description,{text:'chosen '+v+' '+api.getPreferenceValues().language}))};""")
            File(directory, "ai.js").writeText("""
                const api=require('@raycast/api');
                module.exports.default=async()=>{api.environment.canAccess(api.BrowserExtension);
                  if(!api.environment.canAccess(api.AI))await api.showToast({style:api.Toast.Style.Failure,title:"You don't have access to AI."})};""")
            File(directory, "plain.js").writeText("""
                const api=require('@raycast/api');
                module.exports.default=async()=>{api.environment.canAccess(api.BrowserExtension);await api.showHUD('Plain result')};""")
            File(directory, "files.js").writeText("""
                const api=require('@raycast/api'),fs=require('fs'),path=require('path');
                const cell=new Int32Array(new SharedArrayBuffer(4));
                module.exports.default=async()=>{
                  const code=run=>{try{run();return 'no error'}catch(e){return e.code||e.message}};
                  const home=api.environment.supportPath,file=path.join(home,'list.lock'),data=path.join(home,'data.txt');
                  const lock=fs.openSync(file,'wx');
                  const out=[Object.prototype.toString.call(cell.buffer),code(()=>fs.openSync(file,'wx'))];
                  fs.closeSync(lock);fs.rmSync(file);out.push(code(()=>fs.closeSync(lock)),code(()=>fs.openSync(file)));
                  const w=fs.openSync(data,'w');fs.writeSync(w,Buffer.from('café 東京'));fs.closeSync(w);
                  const r=fs.openSync(data),part=Buffer.alloc(5);fs.readSync(r,part,0,5,0);out.push(part.toString(),code(()=>fs.writeSync(r,Buffer.from('x'))));
                  const manifest=path.join(api.environment.assetsPath,'..','package.json');
                  fs.closeSync(fs.openSync(manifest));out.push(code(()=>fs.openSync(manifest,'a')),code(()=>fs.openSync('/data/system/users/0.xml')));
                  // A lock that is taken is asked for again after a short wait.
                  const start=Date.now();out.push(Atomics.wait(cell,0,1,5000),Atomics.wait(cell,0,0,50),Date.now()-start>=45&&Date.now()-start<4000,code(()=>Atomics.wait(cell,0,0)));
                  await api.showHUD(out.join(' | '))};""")
            // The order in which axios and similar libraries look for a way to send a request.
            File(directory, "request.js").writeText("""
                const api=require('@raycast/api'),https=require('https');
                const browser=url=>new Promise((done,fail)=>{const x=new XMLHttpRequest();x.open('GET',url);x.onload=()=>done('browser '+x.status);x.onerror=()=>fail(new Error('Network Error'));x.send()});
                const node=url=>new Promise((done,fail)=>https.get(url,r=>{r.resume();r.on('end',()=>done('node '+r.statusCode))}).on('error',e=>fail(e)));
                module.exports.default=async()=>{const send=typeof XMLHttpRequest!=='undefined'?browser:node;
                  await api.showHUD(await send('https://www.raycast.com/robots.txt').catch(e=>e.message))};""")
            // Node's fetch unpacks an answer even when the caller chose the compression.
            File(directory, "compressed.js").writeText("""
                const api=require('@raycast/api');
                module.exports.default=async()=>api.showHUD(await fetch('https://www.raycast.com/',{headers:{'Accept-Encoding':'gzip, deflate, br'}})
                  .then(async r=>r.status+' '+(await r.text()).slice(0,15).toLowerCase()).catch(e=>e.message));""")
            File(directory, "address.js").writeText("""
                const api=require('@raycast/api'),net=require('net');
                module.exports.default=()=>api.showHUD(['8.8.8.8','256.1.1.1','2001:db8::1','::ffff:1.2.3.4','1:2','example.com','']
                  .map(value=>net.isIP(value)+(net.isIPv4(value)?'a':'')+(net.isIPv6(value)?'b':'')).join(' '));""")
            // A catalog of 1,900 pictures with ten actions each: one tree is about 6 million characters.
            File(directory, "large.js").writeText("""
                const React=require('react'),api=require('@raycast/api'),h=React.createElement;
                const items=Array.from({length:1900},(_,i)=>i);
                module.exports.default=()=>{const [n,set]=React.useState(0);
                  React.useEffect(()=>{if(n<40){const t=setTimeout(()=>set(n+1),50);return()=>clearTimeout(t)}},[n]);
                  return h(api.Grid,{columns:5},items.map(i=>h(api.Grid.Item,{key:i,id:'item-'+i,title:i?'Family '+i:'Change '+n,content:api.Icon.Star,
                    actions:h(api.ActionPanel,null,Array.from({length:10},(_,a)=>h(api.Action.CopyToClipboard,{key:a,title:'Copy version '+a+'…',shortcut:{modifiers:['cmd','shift'],key:'abcdefghij'[a]},
                      content:'https://example.com/'+i+'/'+a+'?'+'text='.repeat(24)})))})))};""")
            // Many forms empty themselves as soon as they are sent.
            File(directory, "sent.js").writeText("""
                const React=require('react'),api=require('@raycast/api'),h=React.createElement;
                module.exports.default=()=>{const [name,set]=React.useState('');
                  return h(api.Form,{actions:h(api.ActionPanel,null,h(api.Action.SubmitForm,{title:'Send',onSubmit:()=>set('')}))},
                    h(api.Form.TextField,{id:'name',title:'Name',storeValue:true,value:name,onChange:set}))};""")
            File(directory, "package.json").writeText("""{"name":"$ID","preferences":[
                {"name":"language","type":"dropdown","title":"Language","required":true,"data":[${options(30)}]},
                {"name":"size","type":"dropdown","title":"Size","required":false,"default":"value-1","data":[${options(3)}]}],
                "commands":[{"name":"form","title":"Form","mode":"view"},{"name":"ai","title":"Ai","mode":"no-view"},{"name":"plain","title":"Plain","mode":"no-view"},{"name":"files","title":"Files","mode":"no-view"},{"name":"request","title":"Request","mode":"no-view"},{"name":"address","title":"Address","mode":"no-view"},{"name":"compressed","title":"Compressed","mode":"no-view"},{"name":"large","title":"Large","mode":"view"},{"name":"sent","title":"Sent","mode":"view"}]}""")
            File(directory, ".tinycast-store.json").writeText(StoreExtension(ID, ID, "Workflow fixes", "", "Test", "test", "https://example.com", "", "", 6).json().toString())
        }
        @AfterClass @JvmStatic fun remove() {
            directory.deleteRecursively(); File(target.filesDir, "extension-data/$ID").deleteRecursively()
            target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val store get() = compose.activity.store
    private val catalog get() = store.extensions

    @Before fun ready() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().clear().commit()
        compose.waitUntil(20000) { !store.loading }
    }
    @After fun leave() { compose.runOnUiThread { store.reset() } }

    private fun open(command: String) {
        compose.runOnUiThread { val extension = catalog.installed.single { it.listing.id == ID }; store.openExtension(extension, extension.commands.single { it.name == command }) }
        compose.waitForIdle()
    }
    private fun choose(query: String, label: String) {
        compose.onNodeWithTag("inline-menu-search").performTextInput(query); compose.waitForIdle()
        compose.onNodeWithContentDescription("Option 01").assertDoesNotExist()
        compose.onNodeWithContentDescription(label).performClick(); compose.waitForIdle()
    }

    @Test fun longChoiceListsCanBeSearchedAndShortOnesStayPlain() {
        open("form")
        compose.onNodeWithTag("preference-choice-size").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu").assertExists(); compose.onNodeWithTag("inline-menu-search").assertDoesNotExist()
        compose.onNodeWithContentDescription("Option 02").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("preference-choice-language").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("Search for options…", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("inline-menu-search").performTextInput("zzz"); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-empty").assertTextEquals("No matching options")
        compose.onNodeWithTag("inline-menu-search").performTextClearance()
        choose("27", "Option 27")
        compose.onNodeWithTag("run-extension-setup").performClick()
        compose.waitUntil(30000) { catalog.runtimeError != null || activeRoot(catalog.runtimeTree) != null }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        val saved = JSONObject(target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).getString("preferences", "{}")!!)
        assertEquals("value-27", saved.getString("language")); assertEquals("value-2", saved.getString("size"))
        compose.onNodeWithTag("extension-choice-long").performClick(); compose.waitForIdle()
        choose("19", "Option 19")
        compose.waitUntil(10000) { activeRoot(catalog.runtimeTree)?.nodes("Form.Description")?.single()?.props()?.optString("text") == "chosen value-19 value-27" }
    }

    @Test fun lockFilesAndSharedMemoryWorkAsInNode() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("files")
        compose.waitUntil(30000) { catalog.runtimeReady || catalog.runtimeError != null }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        assertEquals(listOf("[object SharedArrayBuffer]", "EEXIST", "EBADF", "ENOENT", "café", "EBADF", "ENOTSUP", "ENOTSUP",
            "not-equal", "timed-out", "true", "Atomics.wait needs a time limit on Android"), catalog.runtimeStatus.split(" | "))
        assertEquals("café 東京", File(target.filesDir, "extension-data/$ID/data.txt").readText())
        assertFalse(File(target.filesDir, "extension-data/$ID/list.lock").exists())
    }

    @Test fun aLibraryThatPrefersTheBrowsersRequestsUsesNodesInstead() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("request")
        compose.waitUntil(30000) { catalog.runtimeReady || catalog.runtimeError != null }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        assertEquals("node 200", catalog.runtimeStatus)
    }

    @Test fun aCompressedAnswerArrivesUnpackedWhenTheCallerAskedForCompression() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("compressed")
        compose.waitUntil(30000) { catalog.runtimeReady || catalog.runtimeError != null }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        assertEquals("200 <!doctype html>", catalog.runtimeStatus)
    }

    @Test fun addressesAreToldFromHostNamesAsInNode() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("address")
        compose.waitUntil(30000) { catalog.runtimeReady || catalog.runtimeError != null }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        assertEquals("4a 0 6b 6b 0 0 0", catalog.runtimeStatus)
    }

    @Test fun aLargeViewThatChangesOftenShowsItsNewestState() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("large")
        compose.waitUntil(120000) { catalog.runtimeError != null || activeRoot(catalog.runtimeTree)?.nodes("Grid.Item")?.firstOrNull()?.props()?.optString("title") == "Change 40" }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        compose.onAllNodesWithText("Change 40", useUnmergedTree = true).onFirst().assertExists()
        // The panel of an item travels as text in a view this large, and is complete when opened.
        compose.onNodeWithTag("extension-actions").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-search").performTextInput("version 9"); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu").assertExists()
        compose.onAllNodesWithText("Copy version 9…", useUnmergedTree = true).onFirst().assertExists()
    }

    /** The emptied form replaces the sent one before a busy app has drawn either. */
    @Test fun aFormThatEmptiesItselfWhenSentStillRemembersWhatWasSent() {
        val saved = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        saved.edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("sent")
        compose.waitUntil(30000) { catalog.runtimeError != null || activeRoot(catalog.runtimeTree) != null }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        fun name() = activeRoot(catalog.runtimeTree)?.nodes("Form.TextField")?.single()?.props()?.optString("value")
        compose.onNodeWithTag("extension-field-name").performTextInput("Ada")
        compose.waitUntil(10000) { name() == "Ada" }; compose.waitForIdle()
        val send = compose.onNodeWithTag("extension-primary").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { send(); Thread.sleep(1500) }
        compose.waitUntil(10000) { name() == "" && saved.contains("form-values-sent") }
        assertEquals("Ada", JSONObject(saved.getString("form-values-sent", "{}")!!).getString("name"))
    }

    @Test fun aCommandThatWantsAiSaysWhyItCannotHaveIt() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("ai")
        compose.waitUntil(30000) { catalog.runtimeReady }; compose.waitForIdle()
        compose.onNodeWithTag("extension-status").assertTextEquals("You don't have access to AI.").assertIsDisplayed()
        compose.onNodeWithText("Droidcast has no AI provider yet.", useUnmergedTree = true).assertIsDisplayed()
        open("plain")
        compose.waitUntil(30000) { catalog.runtimeReady }; compose.waitForIdle()
        compose.onNodeWithTag("extension-status").assertTextEquals("Plain result")
        compose.onNodeWithTag("extension-ai-setup").assertDoesNotExist()
    }
}
