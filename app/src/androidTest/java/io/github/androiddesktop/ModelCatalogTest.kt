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
            const iris = {id:'iris', name:'Iris', enabled:true, imageInput:false};
            const vision = {id:'iris-vision', name:'Iris Vision', enabled:true, imageInput:true, contextTokens:65536};
            const first = {id:'local-one', name:'First', enabled:true, connected:true, items:[iris, vision]};
            const second = {id:'local-two', name:'Second', enabled:true, connected:true, items:[vision]};
            const state = { config:{model:'iris', providerId:first.id}, models:{providers:[first, second]} };
            const calls = [];
            const update = officialModelProvider.createPage({make, button, icon, field, inputField, row, group, select,
              getState:()=>state, send:(type,data)=>calls.push([type,data]), notice:()=>{}, actions:{}}, 'models', document.body);
            update(state);
            const box = document.querySelector('.model-catalog');
            box.style.width = '760px';
            const search = box.querySelector('input[type=search]');
            const choices = () => box.querySelectorAll('button[data-model-id]');
            applyDisplayProfile({displayMode:'Desktop'});
            const grid = () => getComputedStyle(box.querySelector('.model-group')).gridTemplateColumns.split(' ').length;
            const results = [choices().length, grid()];
            search.value = 'VISION iris';
            search.dispatchEvent(new Event('input'));
            results.push(choices().length);
            search.value = '';
            search.dispatchEvent(new Event('input'));
            box.querySelector('.catalog-image-filter').click();
            results.push(choices().length);
            choices()[1].click();
            applyDisplayProfile({displayMode:'Android'});
            results.push(grid(), choices()[1].getAttribute('aria-pressed'), choices()[0].getAttribute('aria-pressed'),
              choices()[1].offsetHeight >= 48, calls.length);
            box.querySelector('.catalog-confirm button').click();
            results.push(calls[0][0], calls[0][1].operation, calls[0][1].provider, calls[0][1].model);
            second.enabled = false;
            update(state);
            results.push(choices().length, box.querySelector('.catalog-confirm').hidden);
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
                assertEquals("3,2,2,2,1,true,false,true,0,model-provider,select,local-two,iris-vision,1,true", result)
            }
        }
    }
}
