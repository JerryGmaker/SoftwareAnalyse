// Local fixtures only. Run from the checkout with Playwright and Chromium installed.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const {chromium} = require('playwright');
const {build, citation, workbook} = require('../frontend/web/paper-tools.js');

async function run() {
  const work = {id:'w1',type:'PAPER',year:2026,doi:'10.5555/abc',title:'Graph & 分析',
    contributors:[{name:'Alex Wilson'},{name:'杨一'}],venue:'Lab',details:{volume:3,issue:2,pages:'1-9'},
    simulated:false,lifecycleState:'ACTIVE',oaStatus:'OPEN',paperAccess:{oaPdfUrl:'https://example.org/fixture.pdf'}};
  assert.match(citation(work,'apa'),/Wilson, A\.|Wilson, A,/);
  assert.match(citation(work,'gb'),/\[1\].*分析\[J\]\. Lab, 2026, 3\(2\): 1-9/);
  assert.ok(citation(work,'bib').includes('Graph \\& 分析'));
  assert.match(citation(work,'ris'),/AU  - Alex Wilson\r\nAU  - 杨一/);
  const versioned={...work,revision:12,contentRevision:7,primarySourceName:'Catalog A',sourceKey:'origin-47'};
  for(const fmt of ['csv','xlsx','bib','ris','apa','gb']){
    const exported=await build([versioned],fmt).text();
    for(const value of ['Catalog A','origin-47','12','7'])assert.ok(exported.includes(value),fmt+' '+value);
  }
  const mixed=await workbook([['meta',1],Array(28).fill('a')]).text();
  assert.ok(mixed.includes('ref="A1:AB2"') && mixed.includes('<c r="AB2"'));
  assert.match(await build([{...work,title:'   =1+1,"hi"'}],'csv').text(),/"'=1\+1,""hi"""/);
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page = await browser.newPage({viewport:{width:390,height:844}});
    const errors = [], events = [];
    page.setDefaultTimeout(6000);
    page.on('pageerror', e => errors.push(e.message));
    const home = 'http://127.0.0.1/api/web/';
    let blocked = false;
    await page.route('**/*', async route => {
      const req = route.request();
      const url = new URL(req.url());
      if (url.origin === 'https://example.org') {
        if (blocked) return route.abort();
        return route.fulfill({headers:{'access-control-allow-origin':'*'},contentType:'application/pdf',body:'%PDF-1.5\n%%EOF'});
      }
      const p = url.pathname;
      if (p.startsWith('/api/web/')) return route.fulfill({path:path.join(__dirname,'../frontend/web',p.slice(9)||'index.html')});
      if (p === '/api/trends') return route.fulfill({json:{downloads:[],keywords:[],minSearchClients:3,vocabulary:[]}});
      if (p === '/api/trends/download') {
        events.push(req.postDataJSON());
        return route.fulfill({status:204});
      }
      if (p === '/api/works') return route.fulfill({json:{revision:3,dataset:'real',size:10,page:0,total:2,
        items:[work,{...work,id:'w2',title:'Excluded second title'}]}});
      if (p === '/api/works/w1') return route.fulfill({json:{...work,revision:3}});
      if (p === '/api/works/selection') return route.fulfill({json:[work]});
      if (p.endsWith('/connections')) return route.fulfill({json:{citing:[{id:'w2',title:'Citing article'}],related:[]}});
      return route.abort();
    });
    await page.goto(home);
    await page.locator('.choose-work').first().check();
    await page.locator('.batch-tools select').selectOption('csv');
    const [csv] = await Promise.all([page.waitForEvent('download'),page.locator('.batch-tools .export-bar button').click()]);
    const data = await fs.readFile(await csv.path(),'utf8');
    assert.ok(data.includes(work.title) && !data.includes('Excluded second title'));
    await page.locator('.result-link').first().click();
    await page.getByText('Citing article').waitFor();
    assert.deepEqual(events,[]);
    const save = page.getByRole('button',{name:'下载 PDF'});
    const [pdf] = await Promise.all([page.waitForEvent('download'),save.click()]);
    assert.equal(pdf.suggestedFilename(),work.title + '.pdf');
    assert.deepEqual(events,[{workId:'w1'}]);
    blocked = true;
    await save.click();
    await page.getByRole('link',{name:'来源阅读页'}).waitFor();
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),true);
    // Exercise the real supplement editor with both an empty and a previously saved claim.
    const captures = await page.evaluate(async () => {
      const {renderSpecialForm} = await import('./special-claims.js');
      const results = [];
      for (const edit of [false,true]) {
        const host = document.createElement('section');
        document.body.replaceChildren(host);
        const claim = edit ? {id:'c',version:3,supplement:{work:{
          type:'PATENT',identifierType:'application_number',details:{grantEvidence:'旧依据',applicants:['原申请人']}
        }}} : undefined;
        await renderSpecialForm('SUPPLEMENT',host,{claim,onCreated(){},request: async (url,config) => {
          if (!config) return {institutions:[]};
          results.push(config.body);
          return {};
        }});
        const form = host.querySelector('form'), c = form.elements;
        if (edit && c.grantEvidence.value !== '旧依据') throw Error('草稿载入失败');
        const change = type => {c.type.value = type; c.type.dispatchEvent(new Event('change'));};
        c.grantEvidence.value = '新依据';
        c.applicants.value = '甲\n乙';
        c.date.value = '2025-06';
        change('AWARD');
        c.awardName.value = '奖项 A';
        change('PROJECT');
        c.projectCategory.value = '项目 B';
        change('AWARD');
        if (c.awardName.value !== '奖项 A') throw Error('类型字段丢失');
        change('PATENT');
        c.people.value = '甲';
        await form.onsubmit({preventDefault(){}});
      }
      return results;
    });
    assert.equal(captures.length,2);
    for (const {work:w} of [captures[0],captures[1].details]) {
      assert.equal(w.type,'PATENT');
      assert.equal(w.date,'2025-06');
      assert.deepEqual(w.details,{grantEvidence:'新依据',applicants:['甲','乙']});
    }
    assert.deepEqual(errors,[]);
    console.log('PASS citations, selected export, OA PDF and fallback, related papers, new and edited claim drafts');
  } finally { await browser.close(); }
}
run().catch(error => { console.error(error); process.exitCode = 1; });
