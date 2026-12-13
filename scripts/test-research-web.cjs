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
  const records=id==='edition'?[{id:'published',kind:'PUBLISHED',label:'错误备选题名',versionLabel:'v2',versionDate:'2025-06-02',
    workId:'source',targetId:id,other:work('source'),evidenceUrl:'https://example.org/proof'}]:[];
  return {revision:7, work:{...work(id),contributors:[{name:'Author'}]}, references, referenceEntries:references.length, referencesState:'PARTIAL',
    referenceTotal:63, records, citing:root?[{...citation('later',2026),contributors:[{scholarId:'person',name:'Lin'}]}]:[], citingTotal:root?1:0, matchable:true,
    unmatched:[], verifiedAuthors:[]};
};

async function run() {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page = await browser.newPage({viewport:{width:390,height:844}});
    page.setDefaultTimeout(4000);
    const errors=[];
    let retries=0;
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
        if(!['center','edition'].includes(id)) assert.equal(query.get('revision'),'7');
        return route.fulfill({json:graph(id)});
      }
      if(pathname==='/api/research/report') {
        const batch=Number(query.get('reportBatch')||0);
        if(query.get('unit')==='school') {
          assert.equal(query.get('dataset'),'real');
          if(batch) assert.equal(query.get('revision'),'9');
          const items=batch?[{...work('last',null),institutions:['external'],keywords:[]}]:
            Array.from({length:1500},(_,i)=>({...work('item'+i),institutions:['school'],keywords:[]}));
          return route.fulfill({json:{dataset:'real',revision:9,basis:'current',truncated:!batch,tree:[],
            total:1501,limit:1500,reportBatch:batch,unit:{name:'School',id:'school'},unitIds:['school'],items,
            institutions:batch?{external:{name:'External'}}:{school:{name:'School'}}}});
        }
        if(batch) {
          assert.equal(query.get('revision'),'7');
          if(!retries++) return route.fulfill({status:503,json:{message:'读取失败'}});
        }
        return route.fulfill({json:{
          dataset:'demo',revision:7,basis:'signature',truncated:!batch,tree:[],limit:1,total:2,reportBatch:batch,
          items:[batch?{...work('second',2024),dateValue:'2024-04-01',datePrecision:'MONTH'}:work('first')],
          institutions:{org:{name:'Research Lab',country:'中国',evidenceUrl:'https://example.org/lab'}}
        }});
      }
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
    await page.locator('[name=person]').selectOption('person');
    assert.equal(await edges.count(),1);
    await page.locator('[name=person]').selectOption('');
    await page.locator('[name=direction]').selectOption('in');
    assert.equal(await edges.count(),1);
    await edges.first().press('Enter');
    assert.match(await page.locator('.inspector').innerText(),/10.5555\/later/);
    await page.locator('[name=direction]').selectOption('all');
    await click('展开一层');
    await page.getByText('已读取同一目录版本。').waitFor();
    assert.equal(await page.locator('.stage a[aria-label="Paper older"]').count(),1);
    await click('时间轴与逐年回看');
    assert.match(await page.locator('.timeline').innerText(),/Paper center → Paper REF0 → Paper older/);
    await click('时间轴与逐年回看');
    await click('回退一层');
    assert.equal(await page.locator('.stage a[aria-label="Paper older"]').count(),0);
    await page.locator('[name=end]').fill('2000');
    await page.locator('[name=end]').press('Tab');
    assert.equal(await edges.count(),0);
    await page.getByText('当前条件下没有已核验关系。',{exact:false}).waitFor();
    await show('id=edition');
    await click('引用指定版本');
    const ref=await page.getByLabel('指定版本引文').inputValue();
    assert.match(ref,/Author.*Paper edition.*正式版 v2 2025-06-02/);
    assert.doesNotMatch(ref,/Paper source|错误备选题名/);
    await show('view=report');
    await click('重试本批');
    await page.getByText('关键词共现',{exact:true}).waitFor();
    assert.equal(retries,2);
    await page.getByText('月度产出',{exact:true}).waitFor();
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
    await page.goto(origin+'/api/web/relations.html?view=report&dataset=real&unit=school&basis=current');
    await page.locator('#scope').filter({hasText:'1501 项'}).waitFor();
    await click('代表成果 · 各类最新在录记录');
    await page.getByText('复核与导出这组成果',{exact:true}).waitFor();
    const collaborations=page.locator('.panel').filter({has:page.getByRole('heading',{name:'合作机构',exact:true})});
    assert.equal(await collaborations.locator('.bar').count(),0);
    assert.equal(await page.getByText('导出 Excel',{exact:true}).count(),1);
    const [full]=await Promise.all([page.waitForEvent('download'),click('导出 Excel')]);
    // The local workbook writer stores inline strings in an uncompressed ZIP.
    const sheet=fs.readFileSync(await full.path()).toString('utf8');
    assert.equal((sheet.match(/<t>Paper (?:item\d+|last)<\/t>/g)||[]).length,1501);
    assert.ok(sheet.includes('<t>Paper last</t>')&&sheet.includes('<t>External</t>'));
    await page.locator('.bar').filter({hasText:'未知'}).first().click();
    assert.match(await page.locator('#content h2').last().innerText(),/未知 · 1 项/);
    await responsive();
    await show('view=monitor');
    await page.getByText('此操作需要管理员权限',{exact:false}).waitFor();
    assert.equal(await page.locator('#content table').count(),0);
    assert.deepEqual(errors,[]);
    console.log('Research UI: graph batches, navigation, evidence, report export and permissions passed.');
  } finally {await browser.close();}
}
run().catch(error=>{console.error(error);process.exitCode=1;});
