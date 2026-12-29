// Exercise the actual console shell with an isolated identity and read-only fixtures.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
// Never open real deployment links during a test.
process.env.VITE_SUITE_LINKS=JSON.stringify({
  gateway:'https://gateway.example.com/',iam:'https://iam.example.com/',
  octop:'https://agent.example.com/console/',eac:'https://eac.example.com/',akb:'https://kb.example.com/'
})
const vite=await createServer({root:'console-web',server:{hmr:false,host:'127.0.0.1',port:5221}})
await vite.listen()
const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
try {
  const page=await browser.newPage()
  page.setDefaultTimeout(8000)
  const errors=[]
  let unavailable=false
  let resolved=false
  let extra=0
  let eac={configured:true,available:true,counts:{pending:8,urgent:2}}
  let gateway={available:true,counts:{pending:12,urgent:3}}
  const review={id:'request-001',agent_id:'agent-01',name:'采购助手',requested_by:'demo',status:'PENDING',mine:false,created_at:'2026-04-01T08:00:00Z',expires_at:'2026-04-01T08:15:00Z'}
  const gap={app_id:'crm',agent_id:'sales',scope:'read:api:orders',application:'订单平台',agent:'销售助手',state:'TODO',required:true,finding:'MISSING',revision:1}
  page.on('pageerror',e=>errors.push(e.message))
  const origin=new URL(vite.resolvedUrls.local[0]).origin
  await page.route('**/*',route=>{
    const url=new URL(route.request().url())
    if(url.origin!==origin)return route.abort()
    if(url.pathname.startsWith('/api/')){
      if(route.request().method()!=='GET')return route.abort()
      if(url.pathname.endsWith('/eac-inbox'))return route.fulfill({json:eac})
      if(url.pathname.endsWith('/gateway-inbox'))return route.fulfill({json:gateway})
      if(url.pathname.endsWith('/revocations')){
        if(unavailable)return route.fulfill({status:503,json:{}})
        return route.fulfill({json:[review,
          {...review,id:'request-002',mine:true,name:'合同助手'},
          {...review,id:'request-003',status:'REVOKED',gateway_receipt:'PENDING',name:'报销助手'},
          {...review,id:'request-004',status:'CANCELLED'},
          ...Array.from({length:extra},(_,i)=>({...review,id:'page-'+i}))
        ]})
      }
      if(url.pathname.endsWith('/operations'))return route.fulfill({json:[
        {...gap,agent:resolved?'销售助手（已更新）':gap.agent},
        {...gap,agent_id:'excluded',required:false},{...gap,agent_id:'verified',finding:'VERIFIED'}
      ]})
      return route.fulfill({json:url.pathname.endsWith('/overview')?{
        gateway_available:true,gateway:{llm:83,mcp:27,agent:15,api:42},
        iam:{sampled_at:'2026-04-01T08:00:00Z',denied:2,pending:3,actionable:2,urgent:1,sync_issues:0}
      }:[]})
    }
    if(url.pathname.endsWith('/keycloak-js.js'))return route.fulfill({
      contentType:'application/javascript',
      body:'export default class { tokenParsed={preferred_username:"Demo"}; async init(){} async updateToken(){} }'
    })
    return route.continue()
  })
  await page.goto(origin)
  const language=page.locator('.header-actions select')
  await language.selectOption('zh-CN')
  for(const width of [1366,390,320]){
    await page.setViewportSize({width,height:850})
    await page.locator('.shell nav [aria-current=page]').waitFor()
    assert.equal(await page.evaluate(()=>getComputedStyle(document.documentElement).getPropertyValue('--suite-brand').trim()),'#0f766e')
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth), 'Overflow at '+width)
    const trigger=page.getByRole('button',{name:'切换平台'})
    await trigger.click()
    const modal=page.getByRole('dialog',{name:'切换平台'})
    await modal.waitFor()
    assert.equal(await modal.locator('a').count(),4)
    assert.equal(await modal.locator('a[href*="iam.example.com"]').count(),0)
    assert.equal(await modal.locator('a[href="https://agent.example.com/console/"]').count(),1)
    assert(await modal.evaluate(el=>el.scrollWidth<=el.clientWidth && el.getBoundingClientRect().right<=innerWidth))
    assert(await modal.locator('a').evaluateAll(links=>links.every(a=>a.target==='_blank' && a.relList.contains('noreferrer') && a.relList.contains('noopener'))))
    if(process.env.SHOTS)await page.screenshot({path:process.env.SHOTS+'/suite'+width+'.png'})
    await page.keyboard.press('Escape')
    await modal.waitFor({state:'detached'})
    assert(await trigger.evaluate(el=>el===document.activeElement))
    if(process.env.SHOTS)await page.screenshot({path:process.env.SHOTS+'/iam'+width+'.png'})
  }
  const inbox=page.locator('.inbox')
  const openInbox=async()=>{
    await page.locator('nav').getByRole('button',{name:'治理待办'}).click()
    await page.locator('.inbox[aria-busy=false]').waitFor()
    await page.locator('.gateway-inbox[aria-busy=false]').waitFor()
    await page.locator('.eac-inbox[aria-busy=false]').waitFor({state:'attached'})
  }
  await openInbox()
  assert.equal(await inbox.locator('article').count(),4)
  assert.equal(await page.locator('.work main > .table').count(),0)
  for(const width of [1366,390,320]){
    await page.setViewportSize({width,height:850})
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Inbox overflow '+width)
    if(process.env.SHOTS)await page.screenshot({path:process.env.SHOTS+'/inbox'+width+'.png',fullPage:true})
  }
  const eacCard=inbox.locator('.eac-inbox')
  assert.deepEqual(await eacCard.locator('strong').allTextContents(),['8','2'])
  for(const snapshot of [{configured:false,available:false},{configured:true,available:false},{configured:true,available:true,counts:{pending:0,urgent:0}}]){
    eac=snapshot
    const fresh=page.waitForResponse(r=>r.url().endsWith('/eac-inbox'))
    await page.locator('.heading button').click()
    await fresh
    await page.locator('.eac-inbox[aria-busy=false]').waitFor({state:'attached'})
    await page.locator('.gateway-inbox[aria-busy=false]').waitFor()
    await page.locator('.inbox[aria-busy=false]').waitFor()
    assert.equal(await eacCard.isVisible(),snapshot.configured)
    assert.deepEqual(await eacCard.locator('strong').allTextContents(),snapshot.available?['0','0']:['—','—'])
    assert.deepEqual(await inbox.locator('.gateway-inbox strong').allTextContents(),['12','3'])
  }
  const counts=inbox.locator('.gateway-inbox strong')
  assert.deepEqual(await counts.allTextContents(),['12','3'])
  for(const [snapshot,expected] of [
    [{available:false,counts:{}},['—','—']],
    [{available:true,counts:{pending:1,urgent:2}},['—','—']],
    [{available:true,counts:{pending:0,urgent:0}},['0','0']]
  ]){
    gateway=snapshot
    const refreshed=page.waitForResponse(r=>r.url().endsWith('/gateway-inbox'))
    await page.locator('.heading button').click()
    await refreshed
    await page.locator('.gateway-inbox[aria-busy=false]').waitFor()
    await page.locator('.eac-inbox[aria-busy=false]').waitFor({state:'attached'})
    await page.locator('.inbox[aria-busy=false]').waitFor()
    assert.deepEqual(await counts.allTextContents(),expected)
    assert.equal(await inbox.locator('article').count(),4)
  }
  await inbox.locator('.totals button').last().click()
  assert.equal(await inbox.locator('article').count(),1)
  await inbox.getByRole('button',{name:/合同助手/}).click()
  await page.locator('[data-review="request-002"]').waitFor()
  assert.equal(await page.locator('.rv-approve').count(),0)
  await openInbox()
  await inbox.getByRole('searchbox').fill('request-001')
  assert.equal(await inbox.locator('article').count(),1)
  await inbox.locator('article button').click()
  await page.locator('[data-review="request-001"] .rv-approve').waitFor()
  await openInbox()
  unavailable=true
  await page.locator('.heading button').click()
  await inbox.getByRole('alert').waitFor()
  assert.equal(await inbox.locator('article').count(),1)
  assert.equal(await inbox.locator('.totals strong').first().textContent(),'—')
  unavailable=false
  resolved=true
  await inbox.locator('article button').click()
  await page.locator('#operations dialog[open]').getByText(/销售助手（已更新）/).waitFor()
  await page.keyboard.press('Escape')
  await openInbox()
  extra=9
  await page.locator('.heading button').click()
  await inbox.getByRole('button',{name:'下一页'}).click()
  assert.equal(await inbox.locator('article').count(),5)
  await inbox.getByRole('searchbox').fill('page-7')
  assert.equal(await inbox.locator('article').count(),1)
  await language.selectOption('en-US')
  await page.getByRole('heading',{name:'Governance inbox'}).waitFor()
  await page.getByRole('button',{name:'Switch platform'}).click()
  await page.getByRole('dialog',{name:'Switch platform'}).getByRole('button',{name:'Close'}).click()
  await page.locator('dialog.suite-picker').waitFor({state:'detached'})
  assert(await page.evaluate(async()=>{
    const {suiteFor}=await import('/src/suite.ts')
    return ['', 'invalid', 'null', '[]', '{"iam":"https://iam.example.com"}',
      ...['http://example.com','//example.com','javascript:void(0)','https://a:b@host','https://host/?session=test','https://host/#fragment','https://['].map(gateway=>JSON.stringify({gateway}))
    ].every(value=>!suiteFor('iam',value).enabled)
  }))
  await page.locator('.shell nav button').last().click()
  assert.equal(await page.locator('.shell nav button').last().getAttribute('aria-current'),'page')
  assert.deepEqual(errors,[])
  console.log('Console shell, viewport, language and navigation passed')
} finally {
  await browser.close()
  await vite.close()
}
