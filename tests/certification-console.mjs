// Isolated component smoke test. Run from agent-iam with the gateway web dependencies installed.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{hmr:false,host:'127.0.0.1',port:5223}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try{
  const page=await browser.newPage()
  await page.route('**/favicon.ico',r=>r.fulfill({status:204}))
  page.on('response',r=>{if(r.status()>=400)console.error(r.url())})
  page.setDefaultTimeout(10000)
  page.on('pageerror',e=>console.error(e.message))
  page.on('console',m=>{if(m.type()==='error')console.error(m.text())})
  const html=`<div id="app"></div><script type="module">
      import Certification from '/src/Certification.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import zh from '/src/zh.json'
      import '/src/style.css?import'
      const members=['订单复核助手','财务对账助手'].map((agent,i)=>({agent,agent_id:'agent-0'+i,
        valid_until:i?null:new Date(Date.now()-3600000).toISOString(),role_name:'财务审核岗',linked:true,eligibility:'MATCH',enabled:true,stamp:'s'+i,
        scopes:i?'proxy:mcp:ledger':'proxy:api:orders',state:i?'NEW':'DUE'}))
      const routes=members.map((m,i)=>({agent_id:m.agent_id,scope:m.scopes,resource:i?'ERP':'OMS',
        target:i?'ledger.read':'orders.list',expected_mode:i?'autonomous':'on_behalf_of',
        declared:true,policy_enabled:true,covered:!i,finding:i?'UNLISTED':'VERIFIED',fleet:i?'NOT_CHECKED':'MATCH'}))
      const sync=[{id:'job1',batch:'B-14',agent_id:'agent-02',agent:'历史报表助手',ticket:'IAM-018',attempts:5}]
      const rules=[]
      members[0].scopes+=' proxy:mcp:inventory'
      const reviews=[]
      const api=async(path,method,data)=>{
        if(path.startsWith('certification/erp/sync/batches/'))return path.endsWith('1')?
          {total:23,completed:22,queued:1,manual:0}:{total:0,completed:0,queued:0,manual:0}
        if(path.endsWith('/scope-reviews')){
          if(method==='POST')reviews.push({...data,agent_id:data.agent,id:'req1',requester:'alice',state:'PENDING',mine:true,unchanged:true,declared:true,expires_at:'2027-01-01T00:00:00Z'})
          return reviews.map(r=>({...r,mine:!window.independent}))
        }
        if(path.endsWith('/scope-reviews/req1')){
          window.decision=data.action
          reviews[0].state='REMOVED'
          reviews[0].declared=false
          members[0].scopes='proxy:mcp:inventory'
          return {state:'REMOVED'}
        }
        if(path==='certification/erp/usage')return routes.map((r,i)=>({
          ...r,activity:i?'NO_RECORD':'OBSERVED',decisions:i?0:18,last_seen:i?null:'2026-12-26T10:00:00Z',
          lease:i?'UNBOUNDED':'EXPIRING',valid_until:i?null:'2026-12-30T00:00:00Z',sampled_at:'2026-12-27T00:00:00Z'
        }))
        if(path.endsWith('/revoke-credentials')&&method==='POST'){
          window.requested=path
          return {state:'PENDING',id:'REQ-526'}
        }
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
        return path==='certification'?[{id:'erp',name:'企业财务系统',due:2,manual:1,queued:2}]:{members,routes,verified:1,sync,
          completed:[{...sync[0],id:'job0',batch:'DONE-123',completed_at:'2026-12-25T10:00:00Z'}]}
      }
      createApp(Certification,{api}).use(createI18n({legacy:false,locale:'zh',messages:{zh}})).mount('#app')
    </script>`
  await page.goto(vite.resolvedUrls.local[0]+'src/zh.json')
  await page.setContent(html)
  await page.locator('.route').getByText('proxy:mcp:ledger',{exact:true}).waitFor()
  const review=page.locator('.usage')
  await review.getByText('最小权限复核').click()
  await review.getByText('分析授权记录').click()
  await review.getByText(/无授权记录待复核/).click()
  assert.equal(await review.locator('.record').count(),1)
  assert.match(await review.locator('.record').innerText(),/ledger/)
  await review.getByText(/7 天内到期/).click()
  assert.match(await review.locator('.record').innerText(),/orders/)
  await review.getByText(/声明路由/).click()
  assert.equal(await page.evaluate(()=>window.requested),undefined)
  await review.getByText(/独立操作/).click()
  if(process.env.USAGE_SCREENSHOT)await review.screenshot({path:process.env.USAGE_SCREENSHOT})
  const request=review.getByText('申请撤销全部凭证').first()
  page.once('dialog',d=>d.dismiss())
  await request.click()
  assert.equal(await page.evaluate(()=>window.requested),undefined)
  page.on('dialog',d=>d.accept())
  await request.click()
  await review.getByText(/REQ-526/).waitFor()
  assert.equal(await page.evaluate(()=>window.requested),'agents/agent-00/revoke-credentials')
  await review.getByText('最小权限复核').click()
  const removal=page.locator('.removal')
  await removal.locator('summary').click()
  await removal.locator('select').selectOption('agent-00 proxy:api:orders')
  await removal.getByText(/保留的绑定权限.*inventory/).waitFor()
  await removal.locator('input').fill('SEC-527')
  await removal.getByText('提交撤权申请').click()
  await removal.getByText('撤回申请').waitFor()
  assert.equal(await removal.getByText('批准并移除').count(),0)
  await page.evaluate(()=>{window.independent=true})
  await removal.getByText('刷新工单').click()
  await removal.getByText('批准并移除').waitFor()
  if(process.env.REMOVAL_SCREENSHOT)await removal.screenshot({path:process.env.REMOVAL_SCREENSHOT})
  await removal.getByText('批准并移除').click()
  await page.waitForFunction(()=>window.decision==='APPROVE')
  await removal.locator('summary').click()
  await removal.getByText('当前绑定已无此权限').waitFor()
  await removal.locator('summary').click()
  const scope=page.locator('#certification')
  assert.match(await scope.locator('option[value="erp"]').first().innerText(),/需要人工处理 1 · 排队中 2/)
  await scope.locator('.synced summary').click()
  assert(await scope.getByText(/DONE-123/).isVisible())
  await scope.locator('.synced summary').click()
  const batch=scope.locator('.batchLookup')
  await batch.locator('input').fill('bad')
  assert(await batch.locator('button').isDisabled())
  await batch.locator('input').fill('00000000-0000-0000-0000-000000000001')
  await batch.locator('button').click()
  await batch.getByText(/已完成 22 .*23/).waitFor()
  await batch.locator('input').fill('00000000-0000-0000-0000-000000000002')
  assert.equal(await batch.locator('output').count(),0)
  await batch.locator('button').click()
  await batch.getByText(/未找到该批次/).waitFor()
  const boxes=scope.locator('article input')
  await boxes.first().check()
  await scope.locator('.crbar label input').nth(2).check()
  assert.equal(await boxes.count(),1)
  await scope.locator('.crbar label input').nth(2).uncheck()
  assert(!await boxes.first().isChecked())
  await boxes.first().check()
  await boxes.last().check()
  const revoke=scope.locator('.danger')
  await scope.locator('.actions input').fill('IAM-031')
  assert(await scope.locator('.actions button').first().isDisabled())
  await scope.getByLabel('已过期或 7 天内到期',{exact:true}).check()
  await scope.getByText(/续期后须重新签发凭证/).waitFor()
  assert.equal(await boxes.count(),1)
  if(process.env.LEASE_SCREENSHOT)await scope.screenshot({path:process.env.LEASE_SCREENSHOT})
  await scope.getByLabel('已过期或 7 天内到期',{exact:true}).uncheck()
  await boxes.first().check()
  await boxes.last().check()
  await scope.locator('.actions input').fill('')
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
  await scope.locator('.sod > summary').click()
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
