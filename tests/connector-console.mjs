// Isolated browser check of MCP file handling. No identity or upstream services required.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{host:'127.0.0.1',port:5220}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try{
  const page=await browser.newPage()
  page.setDefaultTimeout(15000)
  await page.route(vite.resolvedUrls.local[0],route=>route.fulfill({
    contentType:'text/html',
    body:`<div id="app"></div><script type="module">
      import Connectors from '/src/Connectors.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import en from '/src/en.json'
      createApp(Connectors,{scope:'proxy:mcp:search',onApply:(...args)=>window.draft=args,
        onInvalidate:()=>window.draft=null}).use(createI18n({legacy:false,locale:'en',messages:{en}})).mount('#app')
    </script>`
  }))
  await page.goto(vite.resolvedUrls.local[0])
  const upload=async values=>{
    const inputSchema={type:'object',required:['state'],properties:{state:{type:'string',enum:values}}}
    await page.setInputFiles('#cnFile',{name:'tools.json',mimeType:'application/json',
      buffer:Buffer.from(JSON.stringify({tools:[{name:'orders.search',inputSchema}]}))})
    await page.selectOption('#cnName','orders.search')
  }
  await upload(['open'])
  await upload(['new','open'])
  await page.getByText('Δ orders.search').waitFor()
  await page.fill('#cnBase','https://example.org?key=test')
  assert(await page.isDisabled('#cnApply'))
  await page.fill('#cnBase','https://example.org/mcp')
  await page.click('#cnApply')
  assert.deepEqual(await page.evaluate(()=>window.draft),
    ['https://example.org/mcp','orders.search','{"state":["new","open"]}','bearer'])
  await page.fill('#cnBase','https://changed.example.org/mcp')
  assert.equal(await page.evaluate(()=>window.draft),null)
  await page.setViewportSize({width:390,height:840})
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
  console.log('MCP catalog changes, draft invalidation and mobile width passed')
}finally{
  await browser.close()
  await vite.close()
}
