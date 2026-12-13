// Use only an isolated demo API preloaded by scripts/performance/seed-search-demo.py.
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const {chromium}=require('playwright');
const port=Number(process.argv[2]);
assert(port>=18770 && port<=18789,'Pass a dedicated local demo port in 18770–18789');
const base='http://127.0.0.1:'+port;
const question='找 2023 至 2025 年软件缺陷预测论文，最好有开源代码。';
const term='软件缺陷预测';
const english='software defect prediction';
const errors=[];
async function run(page) {
  let models=0,searches=0,externalCalls=0;
  let localDoi;
  page.setDefaultTimeout(9000);
  page.on('pageerror',error=>errors.push(error.message));
  await page.route('**/*',async route=>{
    const url=new URL(route.request().url());
    if (url.origin!==base) return route.abort();
    const pathname=url.pathname;
    if (pathname==='/api/works/intent' && route.request().method()==='POST') models++;
    if (pathname==='/api/works') searches++;
    if (pathname==='/api/papers/external-search') {
      const n=++externalCalls;
      if(n===1) await new Promise(resolve=>setTimeout(resolve,10000));
      if(n===2) return route.fulfill({status:504,json:{message:'来源超时'}});
      if(n===4) return route.fulfill({json:{
        items:[null,'10.11111/distinct'].map(doi=>({
          title:'软件缺陷预测中的代码审查 · 2025（课程模拟）',doi,
          versions:[{source:'fixture',url:'https://example.org/demo'}]
        })),sources:{arXiv:'OK',OpenAlex:'OK'}
      }});
      return route.fulfill({json:{
        items:[{title:'test '+n,doi:localDoi,versions:[{source:'fixture',url:'https://example.org/demo'}]}],
        sources:{arXiv:'LIMITED',OpenAlex:'OK'}
      }});
    }
    if(process.argv.includes('--working-web') && pathname.startsWith('/api/web/')) {
      const root=path.resolve('frontend/web');
      const file=path.resolve(root,pathname.slice(9));
      if (file.startsWith(root+path.sep) && fs.existsSync(file) && fs.statSync(file).isFile()) return route.fulfill({path:file});
    }
    return route.continue();
  });
  const find=text=>page.getByRole('button',{name:text,exact:true});
  const go=async suffix=>{
    await page.goto(base+'/api/web/index.html?dataset=demo'+suffix);
    await page.waitForFunction(()=>document.querySelector('#result-summary').textContent.trim());
  };
  const q=page.locator('input[name=q]');
  const status=page.locator('#result-summary');
  const search=()=>page.locator('.search-line button[type=submit]').click();
  await go('');
  await q.fill('machne learning');
  await page.locator('.lab-option').filter({hasText:'machine learning'}).first().click();
  assert.equal(await q.inputValue(),'machine learning');
  await find('恢复原词').click();
  assert.equal(await q.inputValue(),'machne learning');
  await q.fill(question);
  assert.equal(models,0);
  const before=searches;
  await page.locator('#search-intent').click();
  await find('确认检索').waitFor();
  assert.equal(await q.inputValue(),question);
  assert.equal(models,1);
  assert.equal(searches,before);
  const modal=page.locator('.lab-dialog');
  assert.equal(await modal.locator('input').first().inputValue(),term);
  assert.equal(await modal.locator('[name=intent-from]').inputValue(),'2023');
  assert.equal(await modal.locator('[name=intent-to]').inputValue(),'2025');
  assert.equal(await modal.locator('[name=intent-type]').inputValue(),'PAPER');
  assert.match(await modal.innerText(),/开源代码暂无可靠筛选依据/);
  await modal.locator('input').first().fill('机器学习');
  assert.equal(await find('移除扩展词 '+english).count(),0);
  await modal.locator('input').first().fill(term);
  await find('移除扩展词 '+english).click();
  await find('关闭').click();
  await page.locator('#search-intent').click();
  await find('确认检索').click();
  await status.filter({hasText:'36 项'}).waitFor();
  const scope=new URL(page.url()).searchParams;
  assert.equal(scope.get('variant'),english);
  assert.equal(scope.get('q'),term);
  assert.equal(scope.get('type'),'PAPER');
  assert.equal(await page.locator('#results .result-match').count(),10);
  await find('混合检索').click();
  await modal.locator('.lab-list li').first().waitFor();
  assert.equal(await modal.locator('.lab-list li').count(),10);
  await modal.locator('input[type=checkbox]').check();
  await find('重新计算').click();
  await modal.locator('.lab-list li').first().waitFor();
  await find('返回普通结果').click();
  console.log('intent, undo, 36 matches, hybrid and rerank OK');

  await go('&q='+encodeURIComponent(term)+'&from=2099');
  await find('预览放宽条件').click();
  const expand=find('移除起始年份 · 36 项');
  await expand.waitFor();
  assert.equal(new URL(page.url()).searchParams.get('from'),'2099');
  await expand.click();
  await status.filter({hasText:'36 项'}).waitFor();
  await page.locator('#search-pdf').click();
  await modal.getByLabel('DOI',{exact:true}).fill('10.99999/wrong');
  await modal.locator('input[type=checkbox]').check();
  await modal.locator('input[type=file]').setInputFiles({name:'bad.pdf',mimeType:'application/pdf',buffer:Buffer.from('not a PDF')});
  assert.equal(await modal.getByLabel('DOI',{exact:true}).inputValue(),'');
  assert.equal(await modal.locator('input[type=checkbox]').isChecked(),false);
  await modal.locator('input[type=checkbox]').check();
  await find('提取首页').click();
  await modal.locator('[role=status]').filter({hasText:'手动填写'}).waitFor();
  await modal.getByLabel('DOI',{exact:true}).fill('10.99999/course.defects.27');
  await find('按 DOI 检索').click();
  await status.filter({hasText:'1 项'}).waitFor();
  assert.equal(models,2);
  localDoi='10.99999/course.defects.27';
  console.log('relax and manual PDF fallback OK');

  const sendExternal=async()=>{
    await page.locator('#external-search').evaluate(el=>el.open=true);
    await page.locator('#external-search-form [name=problem]').fill('fixture');
    const outgoing=page.waitForRequest(request=>request.url().endsWith('/api/papers/external-search'));
    await page.locator('#external-search-form button[type=submit]').click();
    await outgoing;
  };
  await sendExternal();
  const started=Date.now();
  localDoi='10.99999/course.defects.26';
  await q.fill(localDoi);
  await search();
  await page.locator('#results .result-title').filter({hasText:'跨项目迁移'}).waitFor();
  assert(Date.now()-started<5000,'local results should be independent of a slow external request');
  await sendExternal();
  await find('重试外部检索').click();
  await page.locator('#external-search-status').filter({hasText:'额度'}).waitFor();
  await page.locator('#results .lab-external').waitFor();
  assert.equal(await page.locator('#external-search-results li').count(),0);
  await page.waitForTimeout(Math.max(0,10100-(Date.now()-started)));
  assert.equal(await page.locator('#results .lab-external').count(),1);
  assert.equal(await page.locator('#external-search-results li').count(),0);
  assert.equal(externalCalls,3);
  await sendExternal();
  await page.getByText('查看同题名站内记录').waitFor();
  assert.equal(await page.getByText('查看同题名站内记录').count(),1,'conflicting DOIs must remain separate');
  assert.equal(await page.locator('#results .lab-external').count(),0);
  console.log('off-page same title and conflicting DOI remain separate OK');
  console.log('10s delayed stale source, timeout retry, quota isolation and DOI grouping OK');

  await page.setViewportSize({width:360,height:760});
  await go('&from=2020');
  await q.fill(question);
  await page.locator('#search-intent').click();
  await find('保留 2020').waitFor();
  assert.equal(await modal.locator('[name=intent-from]').inputValue(),'2020');
  await find('改用 2023').click();
  assert.equal(await modal.locator('[name=intent-from]').inputValue(),'2023');
  assert.equal(await modal.evaluate(el=>el.scrollWidth<=el.clientWidth+1),true);
  await find('关闭').click();
  console.log('mobile conflict choice OK');
  assert.deepEqual(errors,[]);
}

async function privateFeed(page) {
  const post=async (path,options={})=>{
    const response=await page.request.fetch(base+'/api/'+path,options);
    assert(response.ok(),path+' '+response.status());
    return response.json();
  };
  const sessions=[];
  try {
    for(const username of ['researcher','reader']){
      const {token}=await post('auth/login',{method:'POST',data:{username,password:process.env.ACADEMIC_DEMO_PASSWORD||'DemoPass2026!'}});
      sessions.push({Authorization:'Bearer '+token});
    }
    const read=(index=0)=>post('me/search-feed?dataset=demo',{headers:sessions[index]});
    const save=(payload,method='PUT')=>post('me/search-feed?dataset=demo',{headers:sessions[0],method,data:payload});
    const original=await read(1);
    const previous=(await read()).preferences;
    try {
      await save({enabled:true,interest:term,muted:[]});
      assert((await read()).items.every(item=>item.reason.includes(term)));
      assert.deepEqual(await read(1),original);
      await page.evaluate(key=>sessionStorage.setItem('academic-workspace-session',key),sessions[0].Authorization.slice(7));
      await page.goto(base+'/api/web/index.html?dataset=demo');
      await page.locator('.lab-feed summary').click();
      await page.locator('.lab-recommendation').first().filter({hasText:term}).waitFor();
      await page.getByRole('button',{name:'减少此类'}).first().click();
      await page.locator('.lab-feed').filter({hasText:'已减少推荐'}).waitFor();
      assert.deepEqual((await read()).preferences.muted,[term]);
      await save({enabled:false,interest:term,muted:[]});
      assert((await read()).items.every(item=>item.reason==='最新发表'));
      await save(undefined,'DELETE');
      assert.equal((await read()).preferences.interest,'');
    } finally { await save(previous); }
  } finally {
    for(const headers of sessions) await page.request.post(base+'/api/auth/logout',{headers});
  }
  assert.deepEqual(errors,[]);
  console.log('account isolation, recommendation, mute, disable, reset OK');
}
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH});
  try {
    const page=await browser.newPage({reducedMotion:'reduce'});
    await run(page);
    await privateFeed(page);
  } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
