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
  const errors=[]
  page.on('pageerror',e=>errors.push(e.message))
  const origin=new URL(vite.resolvedUrls.local[0]).origin
  await page.route('**/*',route=>{
    const url=new URL(route.request().url())
    if(url.origin!==origin)return route.abort()
    if(url.pathname.startsWith('/api/')){
      if(route.request().method()!=='GET')return route.abort()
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
  await language.selectOption('en-US')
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
