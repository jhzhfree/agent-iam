// Exercise the actual console shell with an isolated identity and read-only fixtures.
import assert from 'node:assert/strict'
import {createServer} from '../console-web/node_modules/vite/dist/node/index.js'
const {chromium}=await import((process.env.GATEWAY_DIR||'../../ai-governance-gateway')+'/web/node_modules/playwright/index.mjs')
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
    if(process.env.SHOTS)await page.screenshot({path:process.env.SHOTS+'/iam'+width+'.png'})
  }
  await language.selectOption('en-US')
  await page.locator('.shell nav button').last().click()
  assert.equal(await page.locator('.shell nav button').last().getAttribute('aria-current'),'page')
  assert.deepEqual(errors,[])
  console.log('Console shell, viewport, language and navigation passed')
} finally {
  await browser.close()
  await vite.close()
}
