package dev.tinycast.android

import android.content.Context
import android.content.Intent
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
import java.io.File
import java.security.KeyStore

/** Runs owned scripts through the shipping runtime. No Store bundle, account or outside service is involved. */
@RunWith(AndroidJUnit4::class)
class ExtensionHostApisDeviceTest {
    companion object {
        private const val ID = "host-api-fixture"
        private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val directory get() = File(target.filesDir, "extensions/$ID")
        private val script = """
            const React=require('react'),api=require('@raycast/api'),node={fs:require('fs'),crypto:require('crypto'),zlib:require('zlib'),child:require('child_process')};
            const Script=Object.getPrototypeOf(async function(){}).constructor;
            const run=props=>new Script('api','node','props',props.arguments.script)(api,node,props);
        """
        // The catalog scans once at startup, so the fixture must exist before the activity does.
        @BeforeClass @JvmStatic fun install() {
            remove(); assertTrue(directory.mkdirs())
            File(directory, "probe.js").writeText(script + """
                module.exports.default=props=>{
                  const [out,setOut]=React.useState('running'),[text,setText]=React.useState('');
                  React.useEffect(()=>{run(props).then(v=>setOut('done:'+JSON.stringify(v===undefined?null:v)),e=>setOut('failed:'+e.message))},[]);
                  return React.createElement(api.List,{filtering:false,onSearchTextChange:setText},React.createElement(api.List.Item,{title:out,subtitle:'typed:'+text}));
                };""")
            File(directory, "quiet.js").writeText("$script module.exports.default=run;")
            val argument = """"arguments":[{"name":"script","type":"text"}]"""
            File(directory, "package.json").writeText("""{"name":"$ID","commands":[{"name":"probe","title":"Host probe","mode":"view",$argument},{"name":"quiet","title":"Quiet probe","mode":"no-view",$argument}]}""")
            File(directory, ".tinycast-store.json").writeText(StoreExtension(ID, ID, "Host fixture", "", "Test", "test", "https://example.com", "", "", 2).json().toString())
        }
        @AfterClass @JvmStatic fun remove() {
            directory.deleteRecursively(); File(target.filesDir, "extension-data/$ID").deleteRecursively()
            target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).edit().clear().commit(); ExtensionTokens(target, ID).clear()
        }
    }
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val store get() = compose.activity.store
    private val catalog get() = store.extensions
    private val extension get() = catalog.installed.single { it.listing.id == ID }

    @Before fun ready() { compose.waitUntil(20000) { !store.loading }; runBlocking { catalog.access.reset(ID) } }
    @After fun leave() { compose.runOnUiThread { store.reset() } }

    private fun run(code: String, command: String = "probe") {
        compose.runOnUiThread {
            store.reset(); store.message = null
            catalog.launch(extension, extension.commands.single { it.name == command }, mapOf("script" to code)); store.dialog = "extension-run"
        }
        compose.waitForIdle()
    }
    private fun output(): String? = activeRoot(catalog.runtimeTree)?.nodes("List.Item")?.firstOrNull()?.props()?.optString("title")
    private fun result(): String {
        compose.waitUntil(30000) { catalog.runtimeError != null || output().let { it != null && it != "running" } }
        assertNull(catalog.runtimeError, catalog.runtimeError)
        return output()!!
    }
    private fun values(): JSONArray = result().let { assertTrue(it, it.startsWith("done:")); JSONArray(it.removePrefix("done:")) }
    private fun failure(): String = result().let { assertTrue(it, it.startsWith("failed:")); it.removePrefix("failed:") }
    private fun prompt(button: String) {
        compose.waitUntil(30000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() }
        val asked = catalog.prompts.current
        // A cautious question ignores an early yes.
        compose.waitUntil(5000) {
            compose.onNodeWithTag("extension-prompt-$button").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
            compose.waitForIdle(); catalog.prompts.current !== asked
        }
    }
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList()

    private fun client(provider: OAuthFixtureProvider) = """
        const client=new api.OAuth.PKCEClient({redirectMethod:api.OAuth.RedirectMethod.Web,providerName:'Fixture',providerId:'fixture'});
        const post=async form=>{const r=await fetch('${provider.tokenUrl}',{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:new URLSearchParams(form).toString()});return [r.status,await r.json()]};
        const signIn=async()=>{const request=await client.authorizationRequest({endpoint:'${provider.authorizeUrl}',clientId:'fixture-client',scope:'read'});
          const {authorizationCode}=await client.authorize(request);
          return {grant_type:'authorization_code',client_id:'fixture-client',code:authorizationCode,code_verifier:request.codeVerifier}};
    """
    private fun page(provider: OAuthFixtureProvider, count: Int = 1): android.net.Uri { compose.waitUntil(10000) { provider.opened.size == count }; return provider.opened.last() }

    @Test fun signInStoresEncryptedTokensThenRefreshesThenSignsOut() = OAuthFixtureProvider().use { provider ->
        run(client(provider) + "const form=await signIn();const [status,t]=await post(form);await client.setTokens(t);const saved=await client.getTokens();return [status,saved.accessToken,saved.scope,saved.isExpired(),(await post(form))[0]]")
        prompt("confirm")
        val redirect = provider.approve(page(provider))
        provider.follow("raycast://oauth?code=forged&state=wrong")
        provider.follow("raycast://oauth?code=forged")
        assertTrue("A forged redirect must not end the sign-in", ExtensionSignIn.waiting)
        // Opening Droidcast from a code app keeps the command that is signing in.
        // So do the Quick Settings tile, the assistant gesture and the palette's keyboard shortcut.
        val shortcut = ShortcutRuntime.requests.issue(ShortcutRules.PALETTE, KeyChord(android.view.KeyEvent.KEYCODE_SPACE, ShortcutRules.CTRL))
        for (open in listOf(Intent(Intent.ACTION_MAIN), Intent(), Intent(Intent.ACTION_ASSIST), Intent(ShortcutRuntime.ACTION).putExtra(ShortcutRuntime.TOKEN, shortcut))) {
            compose.runOnUiThread { compose.activity.onNewIntent(open) }
            compose.waitForIdle()
            assertTrue("${open.action} ended the sign-in", ExtensionSignIn.waiting)
        }
        provider.follow(redirect)
        assertEquals("""[200,"fixture-access-1","read",true,400]""", values().toString())
        assertFalse(ExtensionSignIn.waiting)
        provider.follow(redirect) // Replayed.
        assertEquals(listOf("authorization_code", "authorization_code"), provider.grants.toList())

        val saved = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).all
        assertTrue(saved.containsKey("oauth"))
        assertFalse(saved.toString().contains("fixture-access") || saved.toString().contains("fixture-refresh"))
        assertTrue("extension-oauth-$ID" in keys())
        // The same ciphertext is useless under another extension or provider name.
        val other = ExtensionTokens(target, "other-fixture")
        try {
            assertNull(other.get("fixture")); other.set("fixture", "{}")
            val stolen = JSONObject(saved["oauth"] as String).getString("fixture")
            target.getSharedPreferences("extension-other-fixture", Context.MODE_PRIVATE).edit().putString("oauth", JSONObject().put("fixture", stolen).toString()).commit()
            assertNull(other.get("fixture"))
        } finally { other.clear(); target.deleteSharedPreferences("extension-other-fixture") }

        run(client(provider) + "const old=await client.getTokens();const [status,t]=old.isExpired()?await post({grant_type:'refresh_token',client_id:'fixture-client',refresh_token:old.refreshToken}):[0];await client.setTokens(t);const next=await client.getTokens();return [old.accessToken,status,next.accessToken,next.isExpired()]")
        assertEquals("""["fixture-access-1",200,"fixture-access-3",false]""", values().toString())
        run(client(provider) + "return [Object.keys(await api.LocalStorage.allItems()).length,(await new api.OAuth.PKCEClient({redirectMethod:'web',providerName:'Else'}).getTokens())??null]")
        assertEquals("[0,null]", values().toString())

        compose.runOnUiThread { store.reset(); store.dialog = "extensions" }
        compose.onNodeWithTag("store-installed").performClick()
        compose.onNodeWithTag("store-results").performScrollToNode(hasTestTag("reset-access-$ID"))
        compose.onNodeWithTag("reset-access-$ID").assertTextEquals("Sign out").performClick()
        compose.waitUntil(5000) { !catalog.access[ID].signedIn }
        compose.onNodeWithTag("reset-access-$ID").assertDoesNotExist()
        assertFalse("extension-oauth-$ID" in keys())
        run(client(provider) + "return [(await client.getTokens())??null]")
        assertEquals("[null]", values().toString())
    }

    @Test fun aSignInThatWaitsForTheBrowserSurvivesTurningTheDevice() = OAuthFixtureProvider().use { provider ->
        val device = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        run(client(provider) + "return [(await post(await signIn()))[0]]")
        prompt("confirm"); val redirect = provider.approve(page(provider))
        val width = compose.activity.resources.configuration.screenWidthDp
        try {
            device.setOrientationLeft()
            compose.waitUntil(15000) { compose.activity.resources.configuration.screenWidthDp != width }
            compose.waitForIdle(); Thread.sleep(2000)
            assertTrue(ExtensionSignIn.waiting)
            provider.follow(redirect)
            assertEquals("[200]", values().toString()); assertEquals("no second request", 1, provider.opened.size)
        } finally { device.setOrientationNatural() }
    }

    @Test fun decliningCancellingDeniedAndClosedSignInsAllEnd() = OAuthFixtureProvider().use { provider ->
        run(client(provider) + "await signIn()")
        prompt("dismiss")
        assertEquals("Sign-in was cancelled", failure()); assertTrue(provider.opened.isEmpty())
        run(client(provider) + "await signIn()")
        prompt("confirm"); page(provider)
        prompt("confirm"); page(provider, 2) // Open browser again.
        prompt("dismiss")
        assertEquals("Sign-in was cancelled", failure()); assertFalse(ExtensionSignIn.waiting)
        run(client(provider) + "await signIn()")
        prompt("confirm")
        provider.follow("raycast://oauth?error=access_denied&error_description=Denied&state=" + android.net.Uri.encode(page(provider, 3).getQueryParameter("state")))
        assertEquals("Denied", failure())
        run(client(provider) + "await signIn()")
        prompt("confirm")
        val late = provider.approve(page(provider, 4))
        compose.runOnUiThread { store.reset() }
        compose.waitForIdle()
        assertFalse(ExtensionSignIn.waiting); assertNull(catalog.prompts.current)
        compose.onNodeWithTag("extension-prompt").assertDoesNotExist()
        provider.follow(late)
        assertTrue(provider.grants.isEmpty())
        run(client(provider) + "await client.authorize({url:'${provider.authorizeUrl}?state=x'})")
        assertTrue(failure().contains("S256")); assertEquals(4, provider.opened.size)
        run(client(provider) + "await signIn()")
        prompt("confirm"); page(provider, 5)
        compose.activityRule.scenario.recreate()
        compose.waitUntil(5000) { !ExtensionSignIn.waiting }
        assertFalse("A restarted command must ask again", ExtensionSignIn.waiting)
    }

    @Test fun uninstallRemovesTheSignInAndItsKey() {
        val copy = "host-api-uninstall"
        ExtensionTokens(target, copy).set("fixture", "{}")
        assertTrue("extension-oauth-$copy" in keys())
        runBlocking { catalog.uninstall(extension.copy(listing = extension.listing.copy(id = copy))) }
        assertFalse("extension-oauth-$copy" in keys())
        assertTrue(target.getSharedPreferences("extension-$copy", Context.MODE_PRIVATE).all.isEmpty())
        val error = runCatching { ExtensionTokens(target, copy).set("fixture", "{}") { false } }.exceptionOrNull()
        assertTrue("A closed session stores nothing", error is IllegalStateException && "extension-oauth-$copy" !in keys())
        target.deleteSharedPreferences("extension-$copy")
    }

    @Test fun alertsReturnTheAnswerAndEndWithTheCommand() {
        val alert = "await api.confirmAlert({title:'Remove item?',message:'This cannot be undone.',primaryAction:{title:'Remove',style:api.Alert.ActionStyle.Destructive,onAction:()=>ran.push('remove')},dismissAction:{title:'Keep',onAction:()=>ran.push('keep')}})"
        // A tap leaves touch mode on, where buttons cannot be focused, until a key is pressed.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(true)
        run("const ran=[];const first=$alert;const second=$alert;return [first,second,ran]")
        compose.waitUntil(30000) { catalog.prompts.current != null }
        compose.waitForIdle(); compose.onNodeWithTag("extension-prompt-dismiss").assertIsNotFocused()
        instrumentation.setInTouchMode(false)
        compose.onNodeWithText("Remove item?").assertIsDisplayed(); compose.onNodeWithText("From Host fixture").assertIsDisplayed()
        compose.waitUntil(5000) {
            compose.onNodeWithTag("extension-prompt-dismiss").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false }
        }
        compose.onNodeWithTag("extension-prompt-dismiss").assertIsFocused()
        prompt("confirm"); prompt("dismiss")
        assertEquals("""[true,false,["remove","keep"]]""", values().toString())
        run("await api.confirmAlert({title:'Left open'})")
        compose.waitUntil(30000) { catalog.prompts.current != null }
        compose.runOnUiThread { store.reset() }
        compose.waitForIdle()
        assertNull(catalog.prompts.current); compose.onNodeWithTag("extension-prompt").assertDoesNotExist()
    }

    @Test fun anEnterMeantForSomethingElseDoesNotShareTheAppList() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        run("return await api.getApplications()")
        compose.waitUntil(30000) { catalog.prompts.current != null }
        compose.waitUntil(5000) { listOf("confirm", "dismiss").any { button ->
            compose.onNodeWithTag("extension-prompt-$button").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } } }
        // A slow emulator can lose the first key while the question's window takes over.
        compose.waitUntil(30000) { catalog.prompts.current == null || run { instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER); catalog.prompts.current == null } }
        assertTrue(failure().contains("not to share your app list")); assertFalse(catalog.access[ID].apps)
    }

    @Test fun aHeldEnterOrAnEarlyTapAnswersNothing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun enter(action: Int, down: Long, repeat: Int = 0) = instrumentation.sendKeySync(android.view.KeyEvent(down, android.os.SystemClock.uptimeMillis(), action, android.view.KeyEvent.KEYCODE_ENTER, repeat))
        fun focused(button: String) = compose.waitUntil(10000) {
            compose.onNodeWithTag("extension-prompt-$button").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } }
        instrumentation.setInTouchMode(false)
        run("return [await api.confirmAlert({title:'Continue?'})]")
        compose.waitUntil(30000) { catalog.prompts.current != null }
        focused("confirm"); Thread.sleep(1000)
        // The Enter that started the command is still down when the question appears.
        val down = android.os.SystemClock.uptimeMillis() - 3000
        enter(android.view.KeyEvent.ACTION_DOWN, down, 3); enter(android.view.KeyEvent.ACTION_UP, down)
        compose.waitForIdle(); Thread.sleep(500)
        assertNotNull("A held Enter agreed", catalog.prompts.current)
        val again = android.os.SystemClock.uptimeMillis()
        enter(android.view.KeyEvent.ACTION_DOWN, again); enter(android.view.KeyEvent.ACTION_UP, again)
        assertEquals("[true]", values().toString())

        run("return [(await api.getApplications()).length>3]")
        compose.waitUntil(30000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        catalog.prompts.current!!.shownAt = android.os.SystemClock.uptimeMillis() + 60_000
        compose.onNodeWithTag("extension-prompt-confirm").performClick(); compose.waitForIdle()
        assertNotNull("An early tap agreed", catalog.prompts.current); assertFalse(catalog.access[ID].apps)
        catalog.prompts.current!!.shownAt = 0
        prompt("confirm"); assertEquals("[true]", values().toString())
    }

    @Test fun questionsAskedTogetherAreSharedAndDoNotEndTheCommand() {
        run("const r=await Promise.all([api.getApplications(),api.getDefaultApplication('https://example.com').catch(()=>0),api.getApplications()]);return [r[0].length===r[2].length]")
        prompt("confirm"); assertEquals("[true]", values().toString())
        // A command without a view has 20 seconds to finish, but not while a question is open.
        run("const r=await Promise.all([api.confirmAlert({title:'One'}),api.confirmAlert({title:'Two'})]);await api.LocalStorage.setItem('answers',r.join())", "quiet")
        prompt("confirm")
        compose.waitUntil(5000) { catalog.prompts.current?.title == "Two" }
        Thread.sleep(22000)
        assertNull(catalog.runtimeError, catalog.runtimeError)
        prompt("confirm")
        compose.waitUntil(10000) { catalog.runtimeReady }
        run("return [await api.LocalStorage.getItem('answers')]"); assertEquals("""["true,true"]""", values().toString())
    }

    @Test fun aSignInSavedAsTheCommandClosesCanStillBeRemoved() {
        val saved = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        // Runs on the main thread after the save and before the command hears about it.
        val close = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "oauth") store.reset() }
        saved.registerOnSharedPreferenceChangeListener(close)
        try {
            run("await new api.OAuth.PKCEClient({redirectMethod:'web',providerName:'Fixture',providerId:'fixture'}).setTokens({accessToken:'fixture-access'})")
            compose.waitUntil(30000) { saved.contains("oauth") && catalog.running == null }
        } finally { saved.unregisterOnSharedPreferenceChangeListener(close) }
        compose.waitUntil(5000) { catalog.access[ID].signedIn }
        catalog.access.allowApps(ID)
        compose.runOnUiThread { store.reset(); store.message = null; store.dialog = "extensions" }
        compose.onNodeWithTag("store-installed").performClick()
        compose.onNodeWithTag("store-results").performScrollToNode(hasTestTag("reset-access-$ID"))
        compose.onNodeWithTag("reset-access-$ID").assertTextEquals("Sign out and stop sharing app list").performClick()
        compose.waitUntil(5000) { store.message == "Host fixture is signed out and no longer sees your app list" }
        assertEquals(ExtensionAccess.Grants(), catalog.access[ID]); assertFalse("extension-oauth-$ID" in keys())
    }

    @Test fun aLongSaveDoesNotHoldTheMainThread() {
        val held = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
        val saved = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        val save = kotlin.concurrent.thread { synchronized(saved) { held.countDown(); release.await(6, java.util.concurrent.TimeUnit.SECONDS) } }
        held.await()
        var took = 0L
        try { compose.runOnUiThread {
            val started = System.nanoTime()
            catalog.access.setSubtitle(ID, "probe", "Row 9"); catalog.access.allowApps(ID)
            took = (System.nanoTime() - started) / 1_000_000
        } } finally { release.countDown(); save.join() }
        assertTrue("Waited $took ms for a save", took < 3000)
        assertEquals("Row 9", catalog.access[ID].subtitles["probe"]); assertTrue(catalog.access[ID].apps)
        runBlocking { catalog.access.load(listOf(ID)) } // As after a restart.
        assertEquals("Row 9", catalog.access[ID].subtitles["probe"]); assertTrue(catalog.access[ID].apps)
        catalog.access.setSubtitle(ID, "probe", null)
    }

    @Test fun theClipboardTakesTextOnlyAndKeepsConcealedTextOutOfClips() {
        val clipboard = target.getSystemService(android.content.ClipboardManager::class.java)
        run("""await api.Clipboard.copy('fixture words');const errors=[];
            for(const f of [()=>api.Clipboard.copy({file:'/x'}),()=>api.Clipboard.copy({html:'<b>x</b>'}),()=>api.Clipboard.readText({offset:1}),()=>api.Clipboard.read({offset:2})])try{await f();errors.push('no error')}catch(e){errors.push(e.message)}
            return [await api.Clipboard.readText({offset:0}),...errors]""")
        val found = values()
        assertEquals("fixture words", found.getString(0))
        for (index in 1..2) assertEquals("Clipboard.copy supports only text on Android", found.getString(index))
        for (index in 3..4) assertTrue(found.getString(index), found.getString(index).contains("cannot read older items"))
        fun concealed(): Boolean { var marked = false; compose.runOnUiThread { marked = clipboard.primaryClipDescription?.extras?.getBoolean(CLIP_IS_SENSITIVE) == true }; return marked }
        assertFalse(concealed())
        run("await api.Clipboard.copy('fixture secret',{concealed:true});return [1]"); values()
        assertTrue(concealed())
        compose.runOnUiThread { clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", "")) }
    }

    @Test fun aCommandBehindAnotherAppCannotReadTheClipboardOrOpenLinks() {
        run("""await api.Clipboard.copy('fixture words');const before=await api.Clipboard.readText();
            await api.LocalStorage.setItem('waiting','yes');await new Promise(r=>setTimeout(r,4000));
            const errors=[];for(const f of [()=>api.Clipboard.readText(),()=>api.Clipboard.read(),()=>api.open('https://example.com')])try{await f();errors.push('allowed')}catch(e){errors.push(e.message.includes('foreground'))}
            return [before,...errors]""")
        compose.waitUntil(30000) { target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE).getString("local", "").orEmpty().contains("waiting") }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        Thread.sleep(6000)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertEquals("""["fixture words",true,true,true]""", values().toString())
    }

    @Test fun savesKeepTheirOrderAndStayOffTheMainThread() {
        run("""const cache=new api.Cache({namespace:'n'});for(let i=0;i<8;i++)cache.set('big'+i,String(i).repeat(400000));
            for(let i=0;i<40;i++)api.LocalStorage.setItem('row',i);return [await api.LocalStorage.getItem('row')]""")
        assertEquals("[39]", values().toString())
        val saved = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        val started = System.nanoTime()
        JSONObject(JSONObject(saved.getString("caches", "{}")!!).toString())
        val cost = System.nanoTime() - started
        // Counts main-thread messages that last as long as a save, while the command saves 20 times.
        var held = 0; var from = 0L
        compose.runOnUiThread { android.os.Looper.getMainLooper().setMessageLogging { line ->
            if (line.startsWith(">")) from = System.nanoTime() else if (from != 0L && System.nanoTime() - from > cost / 2) held++ } }
        try {
            run("""const cache=new api.Cache({namespace:'n'});await new Promise(r=>setTimeout(r,1500));await api.LocalStorage.setItem('ready',1);
                for(let i=0;i<20;i++){cache.set('small',String(i));await new Promise(r=>setTimeout(r,30))}
                await api.LocalStorage.setItem('ready',2);return [1]""")
            compose.waitUntil(30000) { JSONObject(saved.getString("local", "{}")!!).optInt("ready") == 1 }
            compose.runOnUiThread { held = 0 }
            compose.waitUntil(30000) { JSONObject(saved.getString("local", "{}")!!).optInt("ready") == 2 }
        } finally { compose.runOnUiThread { android.os.Looper.getMainLooper().setMessageLogging(null) } }
        assertEquals("19", JSONObject(saved.getString("caches", "{}")!!).getJSONObject("n").getString("small"))
        assertTrue("Saves of ${cost / 1_000_000} ms held the main thread $held times", held < 10)
    }

    @Test fun appListNeedsPermissionThatCanBeTakenBack() {
        run("return await api.getApplications()")
        prompt("dismiss"); assertTrue(failure().contains("not to share your app list"))
        run("await api.open('https://example.com','com.example.missing')")
        prompt("confirm"); assertTrue(failure().contains("is not installed on this device"))
        run("const all=await api.getApplications();return [all.length>3,all.every(a=>a.name&&a.bundleId&&a.path),all.some(a=>a.bundleId==='com.android.settings'),all.some(a=>a.bundleId==='${target.packageName}')]")
        assertEquals("[true,true,true,false]", values().toString())
        compose.runOnUiThread { store.reset(); store.dialog = "extensions" }
        compose.onNodeWithTag("store-installed").performClick()
        compose.onNodeWithTag("store-results").performScrollToNode(hasTestTag("reset-access-$ID"))
        compose.onNodeWithTag("reset-access-$ID").assertTextEquals("Stop sharing app list").performClick()
        compose.waitUntil(5000) { !catalog.access[ID].apps }
        compose.waitUntil(5000) { store.message == "Host fixture no longer sees your app list" }
        run("await api.open('file:///data/data/x')"); assertTrue(failure().contains("own package and data folder"))
    }

    @Test fun subtitlePreferencesSearchAndRootNavigation() {
        run("await api.updateCommandMetadata({subtitle:'Row 7'});return [1]"); values()
        assertEquals("Row 7", store.commands().single { it.id == "ext:$ID/probe" }.subtitle)
        assertEquals("Host fixture", store.commands().single { it.id == "ext:$ID/quiet" }.subtitle)
        runBlocking { catalog.access.load(listOf(ID)) } // As after a restart.
        assertEquals("Row 7", catalog.access[ID].subtitles["probe"])
        run("await api.updateCommandMetadata({subtitle:null});return [api.environment.launchType,api.environment.ownerOrAuthorName]")
        assertEquals("""["userInitiated","test"]""", values().toString())
        assertEquals("Host fixture", store.commands().single { it.id == "ext:$ID/probe" }.subtitle)

        run("await api.openCommandPreferences()")
        compose.waitUntil(30000) { store.dialog == "extension-setup" }
        compose.onNodeWithTag("extension-configuration").assertIsDisplayed()

        run("await api.showHUD('Saved it');api.popToRoot({clearSearchBar:true});await api.LocalStorage.setItem('after','pop')")
        compose.waitUntil(30000) { store.dialog == null }
        assertEquals("Saved it", store.message); assertNull(catalog.running)
        run("return [await api.LocalStorage.getItem('after')]"); assertEquals("""["pop"]""", values().toString())
        run("await api.popToRoot();await new Promise(r=>setTimeout(r,800));await api.LocalStorage.setItem('after','quiet');await api.showHUD('Quiet done')", "quiet")
        compose.waitUntil(30000) { store.dialog == null }
        assertEquals("Quiet done", store.message)
        run("return [await api.LocalStorage.getItem('after')]"); assertEquals("""["quiet"]""", values().toString())
    }

    @Test fun clearSearchBarEmptiesTheFieldAndTellsTheCommand() {
        run("await new Promise(r=>setTimeout(r,2500));await api.clearSearchBar();return [1]")
        compose.waitUntil(30000) { output() == "running" }
        compose.onNodeWithTag("extension-search").performTextReplacement("typed words")
        compose.waitUntil(2000) { catalog.runtimeTree.toString().contains("typed:typed words") }
        values()
        compose.waitUntil(5000) { !catalog.runtimeTree.toString().contains("typed words") }
        compose.onNodeWithTag("extension-search").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
    }

    @Test fun cryptoAndScopedFilesMatchNode() {
        run("""const {fs,crypto}=node,dir=api.environment.supportPath;
            const temp=fs.mkdtempSync(dir+'/t-');fs.writeFileSync(temp+'/a','hello');fs.renameSync(temp+'/a',temp+'/b');fs.copyFileSync(temp+'/b',temp+'/c');fs.copyFileSync(temp+'/c',temp+'/c');
            fs.mkdirSync(temp+'/d');fs.writeFileSync(temp+'/d/a','x');fs.renameSync(temp+'/d',temp+'/e');
            const c=crypto.createCipheriv('aes-128-cbc',Buffer.alloc(16,1),Buffer.alloc(16,2));const sealed=c.update('secret','utf8','hex')+c.final('hex');
            const d=crypto.createDecipheriv('aes-128-cbc',Buffer.alloc(16,1),Buffer.alloc(16,2));
            let outside='';try{fs.copyFileSync(temp+'/c','/data/data/${target.packageName}/files/escaped')}catch(e){outside=e.message}
            let missing='';try{fs.renameSync(temp+'/none',temp+'/x')}catch(e){missing=e.code}
            const out=[fs.existsSync(temp+'/a'),fs.readFileSync(temp+'/c','utf8'),crypto.createHmac('sha256','Jefe').update('what do ya want for nothing?').digest('hex').slice(0,8),
              crypto.pbkdf2Sync('password','salt',2,20,'sha1').toString('hex').slice(0,8),d.update(sealed,'hex','utf8')+d.final('utf8'),outside.includes('own package and data folder'),missing,fs.readFileSync(temp+'/e/a','utf8')];
            fs.rmSync(temp,{recursive:true});return out""")
        assertEquals("""[false,"hello","5bdcc146","ea6c014d","secret",true,"ENOENT","x"]""", values().toString())
        assertFalse(File(target.filesDir, "escaped").exists())
    }

    @Test fun unsupportedApisFailByNameInsteadOfHanging() {
        run("""const errors=[];const attempt=async f=>{try{await f();errors.push('no error')}catch(e){errors.push(e.message)}};
            await attempt(()=>api.getSelectedFinderItems());await attempt(()=>api.getFrontmostApplication());await attempt(()=>api.showInFinder('/x'));await attempt(()=>api.trash('/x'));
            await attempt(()=>node.child.execSync('ls'));await attempt(()=>node.zlib.brotliCompressSync(Buffer.from('x')));
            await attempt(()=>api.launchCommand({name:'quiet',type:api.LaunchType.Background}));return errors""")
        val errors = values()
        listOf("getSelectedFinderItems", "getFrontmostApplication", "showInFinder", "trash", "child_process", "zlib brotli", "launchCommand").forEachIndexed { index, name ->
            assertTrue("$name: ${errors.getString(index)}", errors.getString(index).startsWith(name) && errors.getString(index).contains("not supported"))
        }
    }

    @Test fun aFullCacheDropsItsOldestEntriesFirst() {
        val caches = JSONObject()
        for (key in listOf("old", "mid", "new")) writeCache(caches, "a", key, "x".repeat(20), 80)
        writeCache(caches, "a", "old", "x".repeat(20), 80) // Rewriting makes it the newest.
        writeCache(caches, "a", "last", "x".repeat(20), 80)
        assertEquals(listOf("new", "old", "last"), caches.getJSONObject("a").keys().asSequence().toList())
    }
}
