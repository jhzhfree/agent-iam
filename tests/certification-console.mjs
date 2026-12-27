// Isolated component smoke test. Run from agent-iam with the gateway web dependencies installed.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{hmr:false,host:'127.0.0.1',port:5223}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try{
  const page=await browser.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror',e=>console.error(e.message))
  page.on('console',m=>{if(m.type()==='error')console.error(m.text())})
  await page.route(url=>url.pathname==='/',route=>route.fulfill({
    contentType:'text/html; charset=utf-8',
    body:`<div id="app"></div><script type="module">
      import Certification from '/src/Certification.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import zh from '/src/zh.json'
      import '/src/style.css?import'
      const members=['订单复核助手','财务对账助手'].map((agent,i)=>({agent,agent_id:'agent-0'+i,
        role_name:'财务审核岗',linked:true,eligibility:'MATCH',enabled:true,stamp:'s'+i,
        scopes:i?'proxy:mcp:ledger':'proxy:api:orders',state:i?'NEW':'DUE'}))
      const routes=members.map((m,i)=>({agent_id:m.agent_id,scope:m.scopes,resource:i?'ERP':'OMS',
        target:i?'ledger.read':'orders.list',expected_mode:i?'autonomous':'on_behalf_of',
        declared:true,policy_enabled:true,covered:!i,finding:i?'UNLISTED':'VERIFIED',fleet:i?'NOT_CHECKED':'MATCH'}))
      const sync=[{id:'job1',batch:'B-14',agent_id:'agent-02',agent:'历史报表助手',ticket:'IAM-018',attempts:5}]
      const rules=[]
      const api=async(path,method,data)=>{
        if(path.endsWith('/separation')){
          if(method==='POST'){
            rules.push({id:'pair',first_scope:data.first,second_scope:data.second,ticket:data.ticket})
            members.forEach(m=>m.blocked=m.scopes)
            sync.length=0
          }
          return rules
        }
        if(path.endsWith('/separation/pair')){
          rules[0].removal_id='req'
          rules[0].mine=true
          return {}
        }
        if(path.endsWith('/retry')&&method==='POST'){window.retried=path;sync[0].next_attempt='2026-05-20T14:00:00Z';return {queued:true}}
        if(method==='POST'){window.sent={path,data};return {batch:'B-7',count:2,sync_failed:0}}
        return path==='certification'?[{id:'erp',name:'企业财务系统',due:2}]:{members,routes,verified:1,sync}
      }
      createApp(Certification,{api}).use(createI18n({legacy:false,locale:'zh',messages:{zh}})).mount('#app')
    </script>`
  }))
  await page.goto(vite.resolvedUrls.local[0])
  await page.locator('.route').getByText('proxy:mcp:ledger',{exact:true}).waitFor()
  page.on('dialog',d=>d.accept())
  const scope=page.locator('#certification')
  const boxes=scope.locator('article input')
  await boxes.first().check()
  await scope.locator('.crbar label input').nth(1).check()
  assert.equal(await boxes.count(),1)
  await scope.locator('.crbar label input').nth(1).uncheck()
  assert(!await boxes.first().isChecked())
  await boxes.first().check()
  await boxes.last().check()
  const revoke=scope.locator('.danger')
  assert(await revoke.isDisabled())
  await scope.locator('.actions input').fill('IAM-031')
  for(const width of [960,390]){
    await page.setViewportSize({width,height:980})
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    if(process.env.SHOTS)await scope.screenshot({path:process.env.SHOTS+'/sync515'+width+'.png'})
  }
  await revoke.click()
  await page.getByRole('status').waitFor()
  assert.deepEqual(await page.evaluate(()=>window.sent),{path:'certification/erp',data:{ticket:'IAM-031',action:'REVOKE',items:[{agent:'agent-00',stamp:'s0'},{agent:'agent-01',stamp:'s1'}]}})
  await page.getByRole('button',{name:'重新排队'}).click()
  await page.getByText(/下次尝试/).waitFor()
  assert.equal(await page.evaluate(()=>window.retried),'certification/erp/sync/job1/retry')
  assert.equal(await page.getByRole('button',{name:'重新排队'}).count(),0)
  await scope.locator('summary').click()
  await scope.locator('.create select').first().selectOption('proxy:api:orders')
  await scope.locator('.create select').last().selectOption('proxy:mcp:ledger')
  await scope.locator('.create input').fill('FIN-42')
  await scope.locator('.create button').click()
  await scope.locator('.blocked').first().waitFor()
  assert.equal(await scope.locator('.blocked').count(),2)
  await boxes.first().check()
  await scope.locator('.actions input').fill('FIN-43')
  assert(await scope.locator('.actions button').first().isDisabled())
  assert(await revoke.isEnabled())
  await scope.getByText('申请解除',{exact:true}).click()
  await scope.getByText('取消解除',{exact:true}).waitFor()
  assert.equal(await scope.getByText('批准解除',{exact:true}).count(),0)
  for(const width of [960,390]){
    await page.setViewportSize({width,height:980})
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    if(process.env.SHOTS)await scope.screenshot({path:process.env.SHOTS+'/sod'+width+'.png'})
  }
  console.log('Certification filters, responsive view and explicit batch selection passed')
}finally{
  await browser.close()
  await vite.close()
}
