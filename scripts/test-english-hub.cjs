// Offline English UI audit. All network requests are handled by page.route.
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');
const {chromium} = require('playwright');
const origin = 'http://127.0.0.1';
const root = path.join(__dirname,'../frontend/web');
const work = {id:'paper',title:'Paper',type:'PAPER',year:2025,revision:8,contentRevision:2,
  institutions:['org'],authors:[],contributors:[],keywords:['Example'],fields:['Software']};
const team = {id:'abc',title:'Group',members:[{state:'ACTIVE',username:'test',accessRole:'OWNER',displayName:'Reader'}],
  entries:[{entryKind:'CHANGE',content:'整理了 1 条成果 · Group',createdAt:12345}],research:[],items:[work],
  version:3,dataset:'demo',role:'OWNER',state:'ACTIVE',accessRole:'OWNER',confirmedTotal:1};
const list = {id:'lt',title:'Reading',dataset:'demo',revision:8,catalogRevision:8,items:[work],
  visibility:'PUBLIC',introduction:'Intro',followers:10,updatedAt:54000};
const pages = {
  '/api/research/desk':{admin:true,revision:8,items:[
    {id:'submission',workId:'paper',title:'Paper',state:'PENDING',kind:'CODE',label:'Resource',history:[],submittedRevision:8,version:1}
  ]},
  '/api/research/requests':{items:[{id:'request',workId:'paper',title:'Paper',state:'OPEN',incoming:true,createdAt:100,version:1}]},
  '/api/research-files':[{id:'file',fileName:'file.pdf',permissionNote:'Owner',mine:true,revision:2}],
  '/api/research-files/file/pages/1':{page:1,pages:1,newer:true,revision:2,
    png:'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl2+2IAAAAASUVORK5CYII=',
    marks:[{id:'mark',x:20,y:20,width:20,height:20,note:'删除'}]},
  '/api/research/works/paper':{revision:8,work,references:[],referenceEntries:0,referencesState:'KNOWN_EMPTY',
    records:[{id:'edition',kind:'PUBLISHED',label:'Version 2',workId:'paper',publishedRevision:8}],
    citing:[],citingTotal:0,matchable:true,unmatched:[],verifiedAuthors:[]},
  '/api/research/report':{revision:8,dataset:'demo',basis:'signature',tree:[],limit:100,total:1,reportBatch:0,
    items:[work],institutions:{org:{name:'Research Lab',country:'中国',evidenceUrl:'https://example.org/lab'}}},
  '/api/research/monitor':{measurements:[],queues:[],reviews:[],quota:{},deadLinks:{},checkedAt:200,startedAt:12345,http:{count:1,client:0}},
  '/api/me/lists':[list],'/api/topics':[list],'/api/me/lists/lt':list,'/api/topics/lt':list,
  '/api/works':{items:[work],revision:8},'/api/works/selection':[work],
  '/api/teams/abc':team,'/api/teams':[team],'/api/auth/me':{username:'test'},
  '/api/forum':[{id:'A',topic:'研究方向',body:'删除',state:'LIVE',author:'Me',mine:true,editedAt:12,createdAt:6,votes:6}],
  '/api/forum/cases':{blocked:[],cases:[]},'/api/me/inbox':{items:[]},
  '/api/me/search-feed':{items:[{...work,reason:'兴趣词 · School'}]},'/api/trends':{keywords:[],downloads:[]},
  '/api/me/studies':{modelAvailable:true,maxCalls:3,callPriceFen:5,budgetFen:10,
    projects:[{id:'test',state:'PAUSED',dataset:'demo',question:'Methods?',updatedAt:12}]},
  '/api/me/studies/test':{id:'test',state:'REVIEW',dataset:'demo',nextItem:1,total:1,modelCalls:1,
    callLimit:3,callPriceFen:5,budgetFen:10,question:'Study?',plan:'Notes',papers:[work],catalogRevision:8,excluded:{X1:'Reason'},
    evidence:[{...work,fields:{method:'Evidence',metrics:'improvement'},mode:'extract',positions:{method:1,metrics:2},
      abstractText:'Evidence improvement',quote:'Evidence',keywords:['Example']}]}
};

async function run() {
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({viewport:{width:390,height:844}});
    const errors=[];
    page.on('pageerror',error=>errors.push(error.message));
    await page.route('**/*',async route=>{
      const url=new URL(route.request().url());
      if(url.origin!==origin)return route.abort();
      const file=url.pathname.slice('/api/web/'.length);
      if(url.pathname.startsWith('/api/web/') && /^(?:assets\/)?[\w.-]+$/.test(file) && fs.existsSync(path.join(root,file)))
        return route.fulfill({path:path.join(root,file),...(file.endsWith('.js')?{contentType:'text/javascript;charset=utf-8'}:{})});
      return pages[url.pathname]?route.fulfill({json:pages[url.pathname]}):route.abort();
    });
    await page.addInitScript(()=>{
      localStorage.setItem('academic-display-v1','{"language":"en"}');
      sessionStorage.setItem('academic-workspace-session','test');
    });
    const cases={
      'relations.html?view=desk':'.row-select','relations.html?view=requests':'.item',
      'relations.html?id=paper':'.stage svg','relations.html?view=report':'.bar','relations.html?view=monitor':'.numbers',
      'community.html?teams=1':'.hub-tiles','community.html?team=abc':'.hub-stack .hub-panel:last-child textarea',
      'community.html?forum=1':'article','community.html?cases=1':'.hub-panel','community.html?feed=1':'.hub-tiles .hub-paper',
      'lists.html?':'.list-preview','lists.html?list=lt':'.list-cover','lists.html?topic=lt':'.list-cover',
      'study.html?ids=paper&revision=8':'.hub-entry','study.html?':'.hub-stack textarea','study.html?id=test':'textarea[rows="16"]'
    };
    for(const [address,selector] of Object.entries(cases)){
      await page.goto(origin+'/api/web/'+address+'&dataset=demo');
      await page.locator(selector).first().waitFor({state:'attached',timeout:6000});
      if(address.includes('view=report')){
        const [download]=await Promise.all([page.waitForEvent('download'),
          page.getByRole('button',{name:/Excel/}).first().click()]);
        const data=fs.readFileSync(await download.path(),'utf8');
        const cells=[...data.matchAll(/<t[^>]*>(.*?)<\/t>/g)].map(match=>match[1]);
        assert.ok(cells.includes('Year')&&cells.includes('Paper'));
        assert.doesNotMatch(cells.join(' '),/[\u3400-\u9fff]/);
      }
      if(address.includes('ids=paper')){
        await page.locator('.hub-entry summary').first().click();
        await page.getByRole('button',{name:'Read and highlight'}).click();
        const doc=page.locator('.pdf-paper');
        await doc.locator('img').waitFor();
        await doc.press('ArrowRight');
        assert.equal(await page.locator('.pdf-reader li p').textContent(),'删除');
      }
      const untranslated=await page.evaluate(()=>{
        const found=new Set();
        const check=value=>{if(typeof value==='string'&&/[\u3400-\u9fff]/.test(value))found.add(value.slice(0,100))};
        check(document.title);
        for(const e of document.body.querySelectorAll('*')){
          if(e.closest('script,noscript,.pref-tools,[translate=no],code,pre,style'))continue;
          for(const node of e.childNodes)if(node.nodeType===3)check(node.data);
          for(const attribute of ['aria-label','data-label','title','placeholder','alt'])check(e.getAttribute(attribute));
          if(e.matches('input,textarea'))check(e.value);
        }
        if(document.documentElement.scrollWidth>innerWidth+1)found.add('horizontal overflow');
        return [...found];
      });
      assert.deepEqual(untranslated,[],address+' '+JSON.stringify(untranslated));
      if(address.includes('forum=1'))assert.equal(await page.locator('article .hub-copy').textContent(),'删除');
    }
    const draft=page.locator('textarea[rows="16"]');
    assert.match(await draft.inputValue(),/## Study scope/);
    await draft.fill('我的草稿');
    await page.locator('.pref-trigger').click();
    await page.getByRole('button',{name:'中文',exact:true}).click();
    assert.equal(await draft.inputValue(),'我的草稿');
    assert.equal(await page.locator('html').getAttribute('lang'),'zh-CN');
    assert.deepEqual(errors,[]);
    console.log('PASS English hub pages, report templates, protected content, language switching and 390px layout');
  }finally{await browser.close()}
}
run().catch(error=>{console.error(error);process.exitCode=1});
