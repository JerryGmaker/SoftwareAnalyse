// Offline rendering/interaction checks. Every route uses a local file or the fixture below.
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');
const {chromium} = require('playwright');

const origin = 'http://127.0.0.1';
const root = path.join(__dirname,'../frontend/web');
const work = (id, year=2025) => ({
  id, title:'Paper '+id, year, contentRevision:4, type:'PAPER', lifecycleState:'ACTIVE',
  institutions:['org'], authors:[], fields:['Software'], keywords:['Graph','Graph Tools'], contributors:[]
});
const citation = (id, year=2025) => ({
  ...work(id,year), source:'Journal', identifier:'10.5555/'+id, position:1, evidenceUrl:'https://example.org/journal'
});
const graph = id => {
  const root = id==='center';
  const references = root ? Array.from({length:49},(_,i)=>citation('REF'+i,2010+i%10)) : [citation('center'),citation('older',2002)];
  return {revision:7, work:work(id), references, referenceEntries:references.length, referencesState:'PARTIAL',
    referenceTotal:63, records:[], citing:root?[citation('later',2026)]:[], citingTotal:root?1:0, matchable:true,
    unmatched:[], verifiedAuthors:[]};
};

async function run() {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page = await browser.newPage({viewport:{width:390,height:844}});
    page.setDefaultTimeout(4000);
    const errors=[];
    page.on('pageerror',e=>errors.push(e.message));
    await page.route('**/*',async route=>{
      const url = new URL(route.request().url());
      if(url.origin!==origin) return route.abort();
      const {pathname,searchParams:query}=url;
      if(pathname.startsWith('/api/web/')) {
        const file=pathname.slice('/api/web/'.length);
        if(!/^(?:assets\/)?[\w.-]+$/.test(file)||!fs.existsSync(path.join(root,file))) return route.abort();
        return route.fulfill({path:path.join(root,file),...(file.endsWith('.js')?{contentType:'text/javascript;charset=utf-8'}:{})});
      }
      if(pathname.startsWith('/api/research/works/')) {
        const id=pathname.split('/').at(-1);
        if(id!=='center') assert.equal(query.get('revision'),'7');
        return route.fulfill({json:graph(id)});
      }
      if(pathname==='/api/research/report') return route.fulfill({json:{
        dataset:'demo',revision:7,basis:'signature',truncated:false,tree:[],
        items:[work('first'),work('second',2024)],institutions:{org:{name:'Research Lab',country:'中国',evidenceUrl:'https://example.org/lab'}}
      }});
      if(pathname==='/api/research/monitor') return route.fulfill({status:403,json:{message:'此操作需要管理员权限'}});
      return route.abort();
    });
    const show = async state=>page.goto(origin+'/api/web/relations.html?dataset=demo&'+state);
    const click = label=>page.getByText(label,{exact:true}).first().click();
    const responsive = async()=>assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    const edges = page.locator('.stage [data-edge]');
    await show('id=center');
    await page.getByText('第 1 / 2 批',{exact:false}).waitFor();
    assert.equal(await edges.count(),47);
    await responsive();
    await click('下一批节点');
    assert.equal(await edges.count(),3);
    await page.locator('[name=direction]').selectOption('in');
    assert.equal(await edges.count(),1);
    await edges.first().press('Enter');
    assert.match(await page.locator('.inspector').innerText(),/10.5555\/later/);
    await page.locator('[name=direction]').selectOption('all');
    await click('展开一层');
    await page.getByText('已读取同一目录版本。').waitFor();
    assert.equal(await page.locator('.stage a[aria-label="Paper older"]').count(),1);
    await click('回退一层');
    assert.equal(await page.locator('.stage a[aria-label="Paper older"]').count(),0);
    await page.locator('[name=end]').fill('2000');
    await page.locator('[name=end]').press('Tab');
    assert.equal(await edges.count(),0);
    await page.getByText('当前条件下没有已核验关系。',{exact:false}).waitFor();
    await show('view=report');
    await page.getByText('关键词共现',{exact:true}).waitFor();
    await responsive();
    await page.locator('.bar').first().click();
    assert.match(await page.locator('#content h2').last().innerText(),/2024 · 1 项/);
    const [download] = await Promise.all([page.waitForEvent('download'),click('导出 Excel')]);
    assert.match(download.suggestedFilename(),/R7\.xlsx$/);
    assert.equal(fs.readFileSync(await download.path()).subarray(0,2).toString(),'PK');
    await page.evaluate(()=>{window.print=()=>{window.scopeCapture=document.querySelector('.print-only').textContent;};});
    await click('打印 / PDF');
    const print=await page.evaluate(()=>window.scopeCapture);
    assert.ok(print.includes('revision=7')&&print.includes('Paper second')&&!print.includes('Paper first'));
    await show('view=monitor');
    await page.getByText('此操作需要管理员权限',{exact:false}).waitFor();
    assert.equal(await page.locator('#content table').count(),0);
    assert.deepEqual(errors,[]);
    console.log('Research UI: graph batches, navigation, evidence, report export and permissions passed.');
  } finally {await browser.close();}
}
run().catch(error=>{console.error(error);process.exitCode=1;});
