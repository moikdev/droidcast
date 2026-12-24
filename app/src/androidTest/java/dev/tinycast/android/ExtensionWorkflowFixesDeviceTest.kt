package dev.tinycast.android

import android.content.Context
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
            File(directory, "package.json").writeText("""{"name":"$ID","preferences":[
                {"name":"language","type":"dropdown","title":"Language","required":true,"data":[${options(30)}]},
                {"name":"size","type":"dropdown","title":"Size","required":false,"default":"value-1","data":[${options(3)}]}],
                "commands":[{"name":"form","title":"Form","mode":"view"},{"name":"ai","title":"Ai","mode":"no-view"},{"name":"plain","title":"Plain","mode":"no-view"},{"name":"files","title":"Files","mode":"no-view"}]}""")
            File(directory, ".tinycast-store.json").writeText(StoreExtension(ID, ID, "Workflow fixes", "", "Test", "test", "https://example.com", "", "", 4).json().toString())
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

    @Test fun aCommandThatWantsAiSaysWhyItCannotHaveIt() {
        target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().putString("preferences", """{"language":"value-1"}""").commit()
        open("ai")
        compose.waitUntil(30000) { catalog.runtimeReady }; compose.waitForIdle()
        compose.onNodeWithTag("extension-status").assertTextEquals("You don't have access to AI.").assertIsDisplayed()
        compose.onNodeWithTag("extension-note").assertTextEquals("Droidcast does not offer AI to extensions yet.").assertIsDisplayed()
        open("plain")
        compose.waitUntil(30000) { catalog.runtimeReady }; compose.waitForIdle()
        compose.onNodeWithTag("extension-status").assertTextEquals("Plain result")
        compose.onNodeWithTag("extension-note").assertDoesNotExist()
    }
}
