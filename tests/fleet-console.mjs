// Isolated component smoke test. Run from agent-iam with the gateway web dependencies installed.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{host:'127.0.0.1',port:5219}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try{
  const page=await browser.newPage()
  page.setDefaultTimeout(10000)
  await page.route(vite.resolvedUrls.local[0],route=>route.fulfill({
    contentType:'text/html',
    body:`<div id="app"></div><script type="module">
      import Fleet from '/src/Fleet.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import en from '/src/en.json'
      const sampled=Math.floor(Date.now()/1000)
      const nodes=['east','west'].map((name,i)=>({name,ack:sampled,status:'READY',actual:(i?'a':'b').repeat(64)}))
      const api=async()=>({state:'CURRENT',ttl:2,matched:1,snapshot:{sampled,nodes,pending:false},
        baseline:{revision:3,expected_hash:'a'.repeat(64),finding:'PENDING'}})
      createApp(Fleet,{path:'fixture',revision:3,api}).use(createI18n({legacy:false,locale:'en',messages:{en}})).mount('#app')
    </script>`
  }))
  await page.goto(vite.resolvedUrls.local[0])
  await page.getByText('Issues only').click()
  assert.equal(await page.locator('details').count(),1)
  await page.getByText('east',{exact:true}).click()
  assert.equal(await page.locator('details[open] code').first().innerText(),'b'.repeat(64))
  await page.setViewportSize({width:390,height:840})
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
  await page.getByText('0 / 2').waitFor()
  console.log('Fleet filter, digest comparison, mobile width and expiry passed')
}finally{
  await browser.close()
  await vite.close()
}
