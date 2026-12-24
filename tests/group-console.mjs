import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {preview} from '../console-web/node_modules/vite/dist/node/index.js'

// The preview serves the built console against the disposable control plane.
export async function assignFromConsole(chromium,dir,app,agent,scopes){
  const server=await preview({root:'console-web',configFile:false,preview:{
    host:'localhost',port:5173,strictPort:true,proxy:{'/api':'http://127.0.0.1:8081'}
  }})
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
  try{
    const page=await browser.newPage()
    page.setDefaultTimeout(15000)
    page.on('response',r=>{if(r.status()>=400)console.log(r.status(),r.url().split('?')[0])})
    page.on('dialog',dialog=>dialog.accept())
    await page.goto('http://localhost:5173/')
    await page.fill('#username','operator')
    await page.fill('#password',readFileSync(dir+'/operator-password','utf8'))
    await page.click('#kc-login')
    const {verifyFactor}=await import('./lab-login.mjs')
    await page.locator('#kc-otp-login-form').waitFor()
    await page.fill('#otp','invalid')
    await page.click('#kc-login')
    await verifyFactor(page,'operator')
    await page.locator('nav').getByText('Proxy access').click()
    console.log('Management OTP challenge, invalid code rejection and console login passed')
    await page.locator('main form').first().locator('select').first().selectOption(app)
    const panel=page.locator('#app-groups')
    const editor=panel.locator('form').first()
    await panel.getByText('Create group',{exact:true}).locator('xpath=self::button[not(@disabled)]').waitFor()
    await editor.locator('input').nth(0).fill('Service desk')
    await editor.locator('input').nth(1).fill(scopes)
    await panel.getByText('Create group',{exact:true}).click()
    const assign=panel.locator('form').last()
    await panel.getByText('Assign group',{exact:true}).waitFor()
    await assign.locator('select').first().selectOption(agent)
    await assign.locator('select').last().selectOption({label:'Service desk'})
    assert.match(await assign.locator('p').innerText(),/proxy:llm:chat/)
    await panel.getByText('Assign group',{exact:true}).click()
    await panel.locator('tbody tr td:nth-child(4)').filter({hasText:/^1$/}).waitFor()
    const directory=page.locator('#directory-links')
    await directory.locator('input').fill('hr-lab')
    await directory.getByText('Find person',{exact:true}).click()
    await directory.getByText('Link person',{exact:true}).click()
    await directory.getByText('Linked',{exact:true}).waitFor()
    console.log('IAM console linked the directory user to the selected binding')
    console.log('IAM console created and assigned an application group')
    await page.locator("nav").getByText("Identity events").click()
    await page.locator("#identity-events tbody").getByText("DIRECTORY_LINKED").first().waitFor()
    assert.match(await page.locator("#disable-summary").innerText(),/Total 0 .*Needs attention 0/)
    console.log("Console identity event timeline passed")
    await page.locator("nav").getByText("Directory sources").click()
    const sources=page.locator("#directory-sources")
    await sources.getByText("Conflicts detected").waitFor()
    const inventory=page.locator("#source-links")
    await inventory.getByText("group-one",{exact:true}).click()
    await inventory.getByText("No Agent binding",{exact:true}).waitFor()
    assert.equal(await inventory.locator("tbody tr").count(),1)
    await sources.getByText("Pause sync",{exact:true}).click()
    await sources.getByText("Paused",{exact:true}).waitFor()
    await sources.getByText("Resume sync",{exact:true}).click()
    await sources.getByText("Pause sync",{exact:true}).waitFor()
    console.log("Directory sources console history and pause/resume passed")
  }finally{
    await browser.close()
    server.httpServer.close()
  }
}

export async function approveFromPortal(chromium,dir,execution){
  const server=await preview({root:'console-web',configFile:false,preview:{
    host:'localhost',port:5173,strictPort:true,proxy:{'/api':'http://127.0.0.1:8081'}
  }})
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
  try{
    const page=await browser.newPage()
    page.setDefaultTimeout(20000)
    page.on('dialog',dialog=>dialog.accept())
    await page.goto('http://localhost:5173/me')
    await page.fill('#username','alice')
    await page.fill('#password',readFileSync(dir+'/alice-password','utf8'))
    await page.click('#kc-login')
    const {verifyFactor}=await import("./lab-login.mjs")
    await page.locator("#kc-otp-login-form").waitFor()
    await page.fill("#otp","invalid")
    await page.click("#kc-login")
    await page.locator("#kc-otp-login-form").waitFor()
    assert.equal(new URL(page.url()).origin,"http://localhost:8080")
    console.log("Workforce password alone and invalid OTP did not complete login")
    await verifyFactor(page,"alice")
    const card=page.locator('.task').filter({hasText:execution})
    await card.getByText('Approve delegation',{exact:true}).click()
    await card.getByText('Approved',{exact:true}).waitFor()
    await page.reload()
    await card.getByText('Approved',{exact:true}).waitFor()
    assert.equal(await page.locator('a[href="https://hr.example.org/login"]').count(),1)
    const {enterpriseSSO}=await import('./lab-login.mjs')
    const appToken=await enterpriseSSO(page)
    console.log('Employee portal consent and second-client OIDC SSO passed')
    return appToken
  }finally{
    await browser.close()
    server.httpServer.close()
  }
}
