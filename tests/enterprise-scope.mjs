// Isolated component smoke test. Run from agent-iam with the gateway web dependencies installed.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
const vite=await createServer({root:'console-web',server:{hmr:false,host:'127.0.0.1',port:5241}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try{
  const page=await browser.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror',e=>console.error(e.message))
  page.on('console',m=>{if(m.type()==='error')console.error(m.text())})
  const html=`<div id="app"></div><script type="module">
      import Inventory from '/src/Assets.vue'
      import {createApp} from '/node_modules/.vite/deps/vue.js'
      import {createI18n} from '/node_modules/.vite/deps/vue-i18n.js'
      import zh from '/src/zh.json'
      import '/src/style.css?import'
      const api=async path=>fetch('/fixture/'+path).then(r=>r.json())
      createApp(Inventory,{api,onInspect:id=>window.selected=id})
       .use(createI18n({legacy:false,locale:'zh',messages:{zh}})).mount('#app')
    </script>`
  const apps=['采购中心','合同审批','知识服务','费用报销'].map((name,i)=>({name,id:'app'+i}))
  let partial=true,risks=false
  await page.route('**/fixture/**',route=>{
    const path=new URL(route.request().url()).pathname
    if(path.includes('/assets'))return route.fulfill({json:{items:[],total:0}})
    if(path.endsWith('/certification'))return route.fulfill({json:apps})
    const i=Number(path.slice(-1))
    if(i===3&&partial)return route.fulfill({json:{error:true}})
    const agent=['采购助手','业务审批助手','知识检索','业务审批助手'][i]
    const member={agent_id:'agent'+(i===3?1:i),agent,state:'CURRENT',linked:i!==1,role_name:['采购员','审核员','员工','会计'][i],enabled:true,eligibility:'MATCH'}
    const mode=i%2?'on_behalf_of':'autonomous'
    const r={agent_id:member.agent_id,agent,scope:['proxy:api:orders','proxy:mcp:contracts','proxy:llm:search','proxy:agent:claims'][i],
      expected_mode:mode,execution_mode:mode,expected_hash:'a'.repeat(64),required:true,declared:true,policy_enabled:true,
      finding:'VERIFIED',covered:i!==2,fleet:i===2?'DRIFT':'MATCH',target:['orders.list','contract.check','rag','claims'][i],resource:'internal'}
    member.scopes=r.scope
    member.role_scopes=risks&&i===1?r.scope+'_archive':r.scope
    if(risks&&i===3)member.blocked=r.scope
    return route.fulfill({json:{members:[member],routes:[r],sync:[]}})
  })
  await page.goto('http://127.0.0.1:5241/src/zh.json')
  await page.setContent(html)
  await page.getByRole('button',{name:'跨应用防护视图'}).click()
  await page.getByRole('alert').waitFor()
  assert.equal(await page.locator('.numbers strong').allTextContents().then(x=>x.join(',')),'4,1 / 3,2,1')
  await page.getByText('委托执行未关联员工').waitFor()
  partial=false
  await page.getByText('重新核对').click()
  await page.getByText('2 / 4',{exact:true}).waitFor()
  assert.equal(await page.getByRole('alert').count(),0)
  risks=true
  await page.getByText('重新核对').click()
  await page.getByText('1 / 4',{exact:true}).waitFor()
  await page.locator('article').filter({hasText:'合同审批'}).getByText('授权路径').click()
  await page.locator('.trace').getByText(/超出角色权限上限/).waitFor()
  if(process.env.SCOPE_SCREENSHOT)await page.screenshot({path:process.env.SCOPE_SCREENSHOT,fullPage:true})
  await page.locator('.trace').getByText(/费用报销/).click()
  await page.locator('.trace').getByText(/该权限触发职责分离限制/).waitFor()
  await page.setViewportSize({width:390,height:844})
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=390))
  await page.getByLabel('仅看待处理项').check()
  assert.equal(await page.locator('article').count(),3)
  await page.locator('select').selectOption('on_behalf_of')
  await page.locator('input[type=search]').fill('contract.check')
  assert.equal(await page.locator('article').count(),1)
  await page.getByText('查看应用').click()
  assert.equal(await page.evaluate(()=>window.selected),'app1')
  await page.setViewportSize({width:390,height:844})
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=390))
  console.log('enterprise coverage passed')
}finally{await browser.close();await vite.close()}
