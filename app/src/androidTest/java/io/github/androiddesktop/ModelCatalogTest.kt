package io.github.androiddesktop

import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelCatalogTest {
    @Test fun selectModelWithOfflineCatalog() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        fun asset(name: String) = app.assets.open("neko-agent/$name").bufferedReader().use { it.readText() }
        val controls = asset("agent.js").substringAfter("function make(").substringBefore("function activeSession(")
        val settings = asset("agent-settings.js").substringAfter("  function row(").substringBefore("  function pageContent(")
        val plugin = asset("official-model-provider.js")
        val display = asset("agent.js").substringAfter("function applyDisplayProfile(").substringBefore("function notice(")
        val fixture = """
            <!doctype html><meta charset="utf-8">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'">
            <style>${asset("agent.css")}${asset("agent-settings.css")}</style>
            <style id="model-provider-style">${asset("official-model-provider.css")}</style>
            <body><script type="module">
            function make($controls
            function row($settings
            function applyDisplayProfile($display
            $plugin
            const state = { config:{model:'iris', providerEnabled:true, chatgptEnabled:false},
              models:{items:[{id:'iris',name:'Iris',imageInput:false},{id:'iris-vision',name:'Iris Vision',imageInput:true,contextTokens:65536}]} };
            const calls = [];
            const page = createModelProviderPage({make, button, icon, field, inputField, row, group, select,
              getState:()=>state, send:(type,data)=>calls.push([type,data]), notice:()=>{}, actions:{}});
            const update = page.render(document.body);
            update(state);
            const box = document.querySelector('.model-catalog');
            const search = box.querySelector('input');
            const choices = () => box.querySelectorAll('button[data-model-id]');
            applyDisplayProfile({displayMode:'Desktop'});
            const grid = () => getComputedStyle(box.querySelector('.list')).gridTemplateColumns.split(' ').length;
            const results = [choices().length, grid()];
            search.value = 'VISION iris';
            search.dispatchEvent(new Event('input'));
            results.push(choices().length);
            search.value = '';
            search.dispatchEvent(new Event('input'));
            box.querySelector('.controls button').click();
            results.push(choices().length);
            choices()[0].click();
            applyDisplayProfile({displayMode:'Android'});
            results.push(grid(), choices()[0].getAttribute('aria-pressed'), choices()[0].offsetHeight >= 48, calls.length);
            box.querySelector('.settings-row button').click();
            results.push(calls[0][0], calls[0][1].model);
            state.config.providerEnabled = false;
            update(state, {config:{providerEnabled:true,model:'iris'},models:state.models});
            results.push(box.hidden);
            document.title = results.join(',');
            </script></body>
        """.trimIndent()
        withMigrationWindow { scenario ->
            lateinit var web: WebView
            val complete = CountDownLatch(1)
            scenario.onActivity { activity ->
                web = WebView(activity)
                web.settings.javaScriptEnabled = true
                web.settings.blockNetworkLoads = true
                web.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { complete.countDown() }
                }
                activity.addContentView(web, ViewGroup.LayoutParams(-1, -1))
                web.loadDataWithBaseURL("https://fixture.invalid/", fixture, "text/html", "UTF-8", null)
            }
            assertTrue(complete.await(10, TimeUnit.SECONDS))
            scenario.onActivity {
                val result = web.title
                (web.parent as ViewGroup).removeView(web)
                web.destroy()
                assertEquals("2,2,1,1,1,true,true,0,save-config,iris-vision,true", result)
            }
        }
    }
}
