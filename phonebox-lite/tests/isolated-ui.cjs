// No real desktop shortcuts, media controls, notes, or network services are used.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const acorn = require('acorn');
const staticDir = path.resolve(__dirname, '../static');
const origin = 'http://phonebox-isolated.invalid';
const mime = {'.html':'text/html','.js':'text/javascript','.css':'text/css','.svg':'image/svg+xml','.jpg':'image/jpeg'};
const state = {
  host:'Desktop', at:Date.now(), ageMs:0, cpu:26, memory:{percent:51,used:8*2**30,total:16*2**30},
  disk:{free:180*2**30,name:'C'},network:{down:530000,up:50000},
  weather:{available:true,city:'Example city',temp:24,condition:'Clear'},
  media:{available:true,title:'Example track',artist:'Example artist',status:'Playing',position:12,duration:240,canToggle:true,canNext:true,canPrevious:true},
  photo:{},album:[],note:'',focus:null,displayView:null,photoOptions:{mode:'auto',interval:30,x:50,y:50,clock:'top',shade:15}
};
let notesFail=false, offline=false, olderRequested=false;
async function routeRequest(route) {
  const request=route.request(), pathname=new URL(request.url()).pathname;
  if(pathname==='/api/state'||pathname==='/api/lite') return route.fulfill({status:offline?503:200,json:state});
  if(pathname==='/api/focus') {
    if(request.method()==='POST') state.focus=request.postDataJSON();
    return route.fulfill({json:{focus:state.focus}});
  }
  if(pathname==='/api/view') {state.displayView=request.postDataJSON().view;return route.fulfill({json:{ok:true}});}
  if(pathname==='/api/notes') {
    if(request.method()==='POST'&&!notesFail)state.note=request.postDataJSON().text;
    return route.fulfill({status:notesFail?503:200,json:{text:state.note,ok:!notesFail}});
  }
  if(pathname==='/api/lyrics') {
    const title=state.media.title;
    if(title==='Older track'){olderRequested=true;await new Promise(r=>setTimeout(r,2200));}
    return route.fulfill({json:{key:title+'|'+state.media.artist,synced:[{time:0,text:title+' line one'},{time:8,text:title+' line two'},{time:16,text:title+' line three'}],plain:''}});
  }
  if(pathname.startsWith('/screen/')||pathname==='/api/control')return route.fulfill({json:{ok:true}});
  const file=path.resolve(staticDir,pathname==='/desktop/'?'homeview.html':pathname==='/'?'viewer.html':pathname.slice(1));
  if(file.startsWith(staticDir+path.sep)&&fs.existsSync(file)&&fs.statSync(file).isFile())return route.fulfill({body:fs.readFileSync(file),contentType:mime[path.extname(file)]||'application/octet-stream'});
  return route.fulfill({status:404,body:'Not available in isolated test'});
}
async function until(check, timeout=8500){const end=Date.now()+timeout;while(Date.now()<end){if(await check())return;await new Promise(r=>setTimeout(r,100));}throw Error('Condition not met');}
(async()=>{
  acorn.parse(fs.readFileSync(path.join(staticDir,'viewer.js'),'utf8'),{ecmaVersion:5});
  const browser=await chromium.launch({headless:true});
  try {
    const context=await browser.newContext({viewport:{width:1024,height:600}});
    await context.route('**/*',routeRequest);
    await context.addInitScript(()=>{localStorage.setItem('pbl-key','a'.repeat(64));localStorage.setItem('pbl-mode','tablet');localStorage.setItem('desk-design','orange-v2');});
    const errors=[];
    const tablet=await context.newPage();tablet.on('pageerror',e=>errors.push(e.message));
    await tablet.goto(origin+'/');await tablet.locator('#native-pane').waitFor({state:'visible'});
    await tablet.locator('#native-pane').click({position:{x:10,y:10}});
    await tablet.locator('[data-nt="focus"]').click();await tablet.locator('#nt-f-5').click();await tablet.locator('#nt-f-go').click();
    assert.equal(await tablet.locator('#nt-f-go').innerText(),'Pause');
    await until(()=>state.focus?.end>0);
    await tablet.reload();await tablet.locator('#nt-f-go').waitFor({state:'visible'});
    assert.equal(await tablet.locator('#nt-f-go').innerText(),'Pause');
    assert.equal(state.focus.duration,300);
    // The other renderer follows the shared destination and timer.
    const desktop=await context.newPage();desktop.on('pageerror',e=>errors.push(e.message));
    await desktop.goto(origin+'/desktop/');await desktop.locator('#page-focus.active').waitFor();
    await until(async()=> (await desktop.locator('#focus-toggle').innerText())==='Pause');
    notesFail=true;await tablet.locator('#native-pane').click({position:{x:10,y:10}});
    await tablet.locator('[data-nt="notes"]').click();await tablet.locator('#nt-note-box').fill('Keep this draft');
    await until(async()=> (await tablet.locator('#nt-note-stat').innerText()).includes('waiting to sync'));
    await tablet.reload();await tablet.locator('#nt-note-box').waitFor();assert.equal(await tablet.locator('#nt-note-box').inputValue(),'Keep this draft');
    notesFail=false;await until(()=>state.note==='Keep this draft');
    await tablet.locator('#native-pane').click({position:{x:10,y:10}});
    await tablet.locator('[data-nt="music"]').click();await until(async()=> (await tablet.locator('#nt-lyr-list').innerText()).includes('Example track line two'));
    state.media.title='Older track';await until(()=>olderRequested);state.media.title='Newer track';
    await until(async()=> (await tablet.locator('#nt-lyr-list').innerText()).includes('Newer track line two'));
    await tablet.waitForTimeout(2400);assert.ok((await tablet.locator('#nt-lyr-list').innerText()).includes('Newer track'));
    await tablet.setViewportSize({width:600,height:1024});
    assert.ok((await tablet.locator('#nt-lyr-box').boundingBox()).width>500);
    offline=true;await until(async()=> (await tablet.locator('#status').textContent())==='RECONNECTING');
    assert.ok((await tablet.locator('#nt-o-cond').textContent()).startsWith('Desktop offline'));
    const sizes=await desktop.locator('nav button').evaluateAll(nodes=>nodes.map(n=>n.getBoundingClientRect().height));
    assert.ok(sizes.every(size=>size>=44)); assert.deepEqual(errors,[]);
    console.log('PASS: ES5, shared timer/view, reload, offline draft/retry, track race, portrait, connection status, control sizing.');
    if(process.env.PHONEBOX_PREVIEW_DIR){
      const folder=process.env.PHONEBOX_PREVIEW_DIR; fs.mkdirSync(folder,{recursive:true}); offline=false;
      await desktop.mouse.click(400,250); await desktop.locator('nav [data-view="home"]').click();
      await desktop.locator('#page-home.active').waitFor(); await desktop.waitForTimeout(500);
      await desktop.screenshot({path:path.join(folder,'PhoneBox-Premium-Home.png')});
      await desktop.locator('nav [data-view="music"]').click();
      await desktop.locator('#lyrics-toggle').click();
      await until(async()=> (await desktop.locator('#lyrics-list').innerText()).includes('Newer track'));
      await desktop.waitForTimeout(700); await desktop.screenshot({path:path.join(folder,'PhoneBox-Premium-Lyrics.png')});
    }
  } finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
