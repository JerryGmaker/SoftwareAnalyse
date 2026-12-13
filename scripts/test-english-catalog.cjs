// Exercise localization with an offline catalog, including metadata that looks like UI text.
const assert = require('node:assert/strict');
const {chromium} = require('playwright');
const path = require('node:path');
const root = path.resolve(__dirname, '../frontend/web');
const home = 'http://127.0.0.1/api/web/';
async function audit() {
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page=await browser.newPage({viewport:{width:390,height:844}});
    const errors=[];
    page.on('pageerror', e=>errors.push(e.message));
    page.setDefaultTimeout(12500);
    const paper={id:'p1',title:'论文',type:'PAPER',year:2025,abstractText:'摘要',abstractSnippet:'摘要',contributors:[{name:'Author'}],citationCount:3,simulated:true,revision:7,contentRevision:5};
    const graph={dataset:'demo',revision:7,nodes:[{id:'p',name:'A. Name'},{id:'q',name:'B. Name'}],
      edges:[{source:'p',target:'q',weight:2}],metrics:{nodes:2,edges:1,totalPapers:2,isolatedNodes:0,unidentifiedContributions:0},notes:'Fixture'};
    const fixtures={
      '/api/works':{revision:7,dataset:'demo',page:0,size:10,maxPage:1000,total:22,items:[paper]},
      '/api/works/p1':paper,
      '/api/works/intent':{filters:{q:'query',type:'PAPER',from:2023,to:2025},alternatives:[],warnings:['开源代码暂无可靠筛选依据，已保留全文获取设置。'],mode:'rules'},
      '/api/trends':{downloads:[],keywords:[],vocabulary:[],minSearchClients:3},
      '/api/reference':{institutions:[],sourceInstitutions:[],fields:[]},
      '/api/statistics':{revision:7,metrics:{total:1,papers:1,citationKnown:0,openPapers:0},types:[{type:'PAPER',count:1}],years:[{year:2025,count:1}]},
      '/api/graph':graph,
    };
    await page.route('**/*',async route=>{
      const url=new URL(route.request().url());
      if (url.href.startsWith(home)) {
        const file=url.pathname.slice('/api/web/'.length)||'index.html';
        if (!/^(?:assets\/)?[\w.-]+$/.test(file))return route.abort();
        return route.fulfill({path:path.join(root,file)});
      }
      return route.fulfill({json:fixtures[url.pathname]||{items:[],total:0}});
    });
    await page.addInitScript(()=>{
      localStorage.setItem('academic-display-v1',JSON.stringify({language:'en'}));
      const draw=CanvasRenderingContext2D.prototype.fillText;
      window.paintLabels=[];
      CanvasRenderingContext2D.prototype.fillText=function(...args){window.paintLabels.push(args[0]);return draw.apply(this,args)};
    });
    async function verify(view) {
      await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
      const leftovers=await page.evaluate(()=>{
        const issues=[];
        for(const el of document.querySelectorAll('title,body *')){
          if(el.closest('script,style,noscript,.pref-tools,[translate=no],datalist,textarea'))continue;
          const fields=[...el.childNodes].filter(c=>c.nodeType===3).map(c=>c.data);
          for(const key of ['title','aria-label','placeholder','alt'])fields.push(el.getAttribute(key));
          for(const item of fields)if(item && /[\u3400-\u9fff]/.test(item.replace('Select 论文','')))issues.push([el.tagName,el.className,item.trim()]);
        }
        return [...new Set(issues.map(v=>JSON.stringify(v)))];
      });
      assert.deepEqual(leftovers,[],view+' UI');
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),390,view+' should fit a mobile viewport');
    }
    await page.goto(home+'?dataset=demo&q=abc');
    await page.locator('.result-link').first().waitFor();
    await verify('catalog');
    assert.match(await page.locator('.choose-work').getAttribute('aria-label'),/^Select 论文$/);
    assert.equal(await page.locator('.result-link').first().innerText(),paper.title);
    assert.equal(await page.locator('.result-description').first().innerText(),paper.abstractSnippet);
    const prompt=await page.evaluate(()=>window.uiText('切换条件或目录版本会清空已选的 7 条成果。继续切换？'));
    assert.match(prompt,/7 selected records/);
    const csv=await page.evaluate(p=>window.PaperTools.build([p],'csv').text(),paper);
    assert.ok(csv.includes(paper.title));
    assert.doesNotMatch(csv.split('\r\n')[0],/[\u3400-\u9fff]/);
    await page.locator('[data-language="zh-CN"]').evaluate(button=>button.click());
    assert.match(await page.locator('#search-intent').innerText(),/智能解析/);
    assert.equal(await page.locator('input[name=q]').inputValue(),'abc');
    await page.locator('[data-language="en"]').evaluate(button=>button.click());
    await page.locator('#search-intent').click();
    await page.locator('[name=intent-type]').waitFor();
    await verify('intent');
    await page.keyboard.press('Escape');
    await page.goto(home+'?dataset=demo&work=p1');
    await page.locator('.detail-title').waitFor();
    await verify('paper');
    assert.equal(await page.locator('.detail-title').innerText(),paper.title);
    assert.equal(await page.locator('.detail-abstract').innerText(),paper.abstractText);
    await page.goto(home+'?dataset=demo&view=statistics');
    await page.locator('#statistics .stat-section').first().waitFor();
    await verify('statistics');
    for (const view of ['scholars','institutions','network','resolve']) {
      await page.goto(home+'directory.html?view='+view+'&dataset=demo');
      if(view==='network'){
        await page.locator('canvas').waitFor();
        await page.getByRole('button',{name:'By distance'}).click();
        await page.waitForFunction(()=>window.paintLabels.includes('1 hop'));
        await page.locator('[data-language="zh-CN"]').evaluate(button=>button.click());
        await page.waitForFunction(()=>window.paintLabels.includes('1 跳'));
        await page.locator('[data-language="en"]').evaluate(button=>button.click());
      }
      await verify(view);
    }
    assert.deepEqual(errors,[]);
    console.log('PASS English catalog, intent, paper, statistics, directory, institutions, graph and DOI lookup');
  } finally {await browser.close()}
}
audit().catch(e=>{console.error(e);process.exitCode=1});
