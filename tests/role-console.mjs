// Isolated component smoke test. Run from agent-iam with the gateway web dependencies installed.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{hmr:false,host:'127.0.0.1',port:5219}})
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
      import RoleConditions from '/src/RoleConditions.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import zh from '/src/zh.json'
      import '/src/style.css?import'
      const role={name:'订单审批员',revision:4,id:'orders',required_department:'销售部',position_group_id:'sales'}
      const rows=['MATCH','DEPARTMENT','POSITION','UNLINKED'].map((eligibility,i)=>({
        agent_id:'00000000-0000-0000-0000-00000000000'+i,eligibility,
        name:['订单复核助手','合同助手','客户服务助手','定时对账助手'][i]}))
      let sequence=0
      const api=async(path,method,data)=>{
        if(method==='PUT'||method==='POST'){window.last={path,data};return}
        if(path.endsWith('/positions'))return [{id:'sales',external_id:'sales-review',display_name:'销售复核岗',revision:6}]
        if(path.endsWith('/history'))return ['EXPIRED','REJECTED','APPROVED'].map((outcome,i)=>({
          id:'00000000-0000-0000-0000-00000000000'+i,outcome,revision:i===2?3:4,
          requester:'admin-02',decided_by:i?'admin-03':null,baseline_known:true,
          created_at:'2026-05-0'+(7-i*2)+'T02:00:00Z',completed_at:i?'2026-05-0'+(7-i*2)+'T05:00:00Z':'2026-05-10T02:00:00Z',
          prior_department:i===2?'运营部':'销售部',department:i===2?'销售部':'财务部'}))
        if(path.endsWith('/conditions'))return location.search?[{id:'request',expires_at:'2026-05-14T02:00:00Z',revision:4,department:'财务部',requester:'admin-02',mine:location.search==='?mine'}]:[]
        return location.search?{stamp:"version"+(++sequence),rows:rows.map((r,i)=>({...r,review_id:location.search==='?changed'?'old':'request',
          proposed:['DEPARTMENT','MATCH','DEPARTMENT','UNLINKED'][i]}))}:rows
      }
      createApp(RoleConditions,{base:'applications/demo/groups',role,api}).use(createI18n({legacy:false,locale:'zh',messages:{zh}})).mount('#app')
    </script>`
  }))
  await page.goto(vite.resolvedUrls.local[0])
  page.on('dialog',d=>d.accept())
  await page.getByText('条件匹配',{exact:true}).waitFor()
  assert.equal(await page.locator('.member').count(),4)
  for(const width of [960,390]){
    await page.setViewportSize({width,height:925})
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    if(process.env.SHOTS)await page.locator('#role-conditions').screenshot({path:process.env.SHOTS+'/role'+width+'.png'})
  }
  assert(await page.locator('.apply').isDisabled())
  await page.locator('input').fill('财务部')
  await page.locator('.apply').click()
  assert.deepEqual(await page.evaluate(()=>window.last),{path:'applications/demo/groups/orders/conditions',
    data:{revision:4,department:'财务部',position:'sales',position_revision:6,clear:false}})
  await page.goto(vite.resolvedUrls.local[0]+'?peer')
  const approve=page.getByText('批准并生效',{exact:true})
  await approve.waitFor()
  for(const text of ['新增资格 · 1','失去资格 · 1','资格不变 · 2'])await page.getByText(text,{exact:true}).waitFor()
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
  await page.getByText('审批截止',{exact:false}).waitFor()
  await page.getByRole('button',{name:'审批记录'}).click()
  await page.getByText('已过期',{exact:true}).waitFor()
  assert.equal(await page.locator('article').count(),3)
  assert.equal(await approve.count(),0)
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
  if(process.env.SHOTS)await page.locator('#role-conditions').screenshot({path:process.env.SHOTS+'/ledger390.png'})
  await page.setViewportSize({width:960,height:925})
  if(process.env.SHOTS)await page.locator('#role-conditions').screenshot({path:process.env.SHOTS+'/ledger960.png'})
  await page.getByText('返回角色条件',{exact:true}).click()
  await page.getByText('刷新预览',{exact:true}).click()
  await approve.click()
  assert.deepEqual(await page.evaluate(()=>window.last),{path:'applications/demo/groups/orders/conditions/request',data:{approve:true,stamp:"version2"}})
  await page.goto(vite.resolvedUrls.local[0]+'?changed')
  assert(await approve.isDisabled())
  await page.goto(vite.resolvedUrls.local[0]+'?mine')
  await page.getByText('撤回',{exact:true}).waitFor()
  assert.equal(await approve.count(),0)
  console.log('Role checks, responsive layout and versioned save passed')
}finally{
  await browser.close()
  await vite.close()
}
