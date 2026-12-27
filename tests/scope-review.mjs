// Isolated component smoke test. Run from agent-iam with the gateway web dependencies installed.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{hmr:false,host:'127.0.0.1',port:5231}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try{
  const page=await browser.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror',e=>console.error(e.message))
  page.on('console',m=>{if(m.type()==='error')console.error(m.text())})
  const html=`<div id="app"></div><script type="module">
      import Inventory from '/src/AssetInventory.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import zh from '/src/zh.json'
      import '/src/style.css?import'
      const api=async path=>fetch('/fixture/'+path).then(r=>r.json())
      createApp(Inventory,{app:'00000000-0000-4000-8000-000000000001',api})
       .use(createI18n({legacy:false,locale:'zh',messages:{zh}})).mount('#app')
    </script>`
  const app='00000000-0000-4000-8000-000000000001',agent='00000000-0000-4000-8000-000000000002'
  const rows=['proxy:api:orders','proxy:mcp:inventory'].map((scope,i)=>({
    scope,execution_mode:i?'autonomous':'on_behalf_of',sources:[i?'mcp:inventory':'api:orders'],
    route_hash:(i?'b':'a').repeat(64),required:true,verified:true,issues:[]
  }))
  const member={scopes:rows.map(r=>r.scope).join(' '),agent_id:agent,linked:true,enabled:true,state:'CURRENT',eligibility:'MATCH'}
  const routes=rows.map(r=>({agent_id:agent,scope:r.scope,expected_mode:r.execution_mode,
    expected_hash:r.route_hash,fleet:'MATCH',covered:true,required:true,declared:true,policy_enabled:true,finding:'VERIFIED'}))
  await page.route('**/fixture/certification/'+app,route=>route.fulfill({json:{members:[member],routes,sync:[]}}))
  page.on('dialog',d=>d.accept())
  await page.goto('http://127.0.0.1:5231/src/zh.json')
  await page.setContent(html)
  const load=()=>page.locator('input[type=file]').setInputFiles({name:'inventory.json',mimeType:'application/json',
    buffer:Buffer.from(JSON.stringify({workloads:[{app,agent,rows,unmapped:[]}]}))})
  await load()
  const check=page.getByRole('button',{name:'核对 IAM 与节点'})
  const draft=page.getByRole('button',{name:'复查并导出全量草稿'})
  await page.getByLabel('清单依据编号').fill('DEMO-523')
  await check.click()
  await page.getByText('当前证据一致').waitFor()
  member.linked=false
  await draft.click()
  await page.getByText(/委托执行未关联员工/).waitFor()
  assert(await draft.isDisabled())
  member.linked=true
  member.role_name="buyer"
  member.role_scopes="proxy:api:orders_archive proxy:mcp:inventory"
  await check.click()
  await page.getByText(/超出角色权限上限/).waitFor()
  assert(await draft.isDisabled())
  member.role_scopes=member.scopes
  await check.click()
  await page.getByText('当前证据一致').waitFor()
  if(process.env.SCOPE_SCREENSHOT)await page.screenshot({path:process.env.SCOPE_SCREENSHOT,fullPage:true})
  await page.locator('input[type=search]').fill('orders')
  const pending=page.waitForEvent('download')
  await draft.click()
  const download=await pending
  const json=JSON.parse(await (await download.createReadStream()).toArray().then(parts=>Buffer.concat(parts).toString()))
  assert.deepEqual(json.entries.map(e=>e.scope),rows.map(r=>r.scope))
  if(process.env.SCOPE_DRAFT)await download.saveAs(process.env.SCOPE_DRAFT)
  rows[1].issues.push('LIVE_HASH')
  await load()
  await page.getByText(/请先处理未映射资产/).waitFor()
  assert(await check.isDisabled())
  console.log('scope review passed')
}finally{await browser.close();await vite.close()}
