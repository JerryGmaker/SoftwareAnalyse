// English workspace checks with local modules and disposable data. No network or account is required.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const {chromium} = require('playwright');

async function run() {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page = await browser.newPage({viewport:{width:360,height:760}});
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    const web = path.resolve(__dirname,'../frontend/web');
    await page.route('**/*', async route => {
      const url = new URL(route.request().url());
      const file = path.posix.basename(url.pathname);
      if (url.hostname !== 'workspace.test' || !/^[\w.-]+\.(css|js|html)$/.test(file)) return route.abort();
      // The login and registration forms come from the actual page. Mount signed-in panels below.
      if (file === 'account.js') return route.fulfill({body:'',contentType:'text/javascript'});
      const body = await fs.readFile(path.join(web,file));
      const type = file.endsWith('.js') ? 'text/javascript' : file.endsWith('.css') ? 'text/css' : 'text/html';
      return route.fulfill({body,contentType:type+'; charset=utf-8'});
    });
    await page.addInitScript(() => localStorage.setItem('academic-display-v1',JSON.stringify({language:'en',appearance:'dark'})));
    await page.goto('https://workspace.test/api/web/account.html');
    const result = await page.evaluate(async () => {
      const modules = ['workspace-tools','workspace-lab','workspace-profile','personal','feedback','crawl','management'];
      const [tools,lab,profile,personal,feedback,crawl,management] = await Promise.all(modules.map(name => import('./'+name+'.js')));
      const host = document.createElement('section');
      document.body.append(host);
      const view = {status:document.createElement('div'),signal:new AbortController().signal,user:{role:'USER',username:'r',websites:[]}};
      const untranslated = [], preserved = [];
      function inspect(section,root) {
        for (const el of [root,...root.querySelectorAll('*')]) {
          if (el.closest('[translate=no],script,style,.pref-tools,pre,code,noscript')) continue;
          const text = Array.from(el.childNodes).filter(n => n.nodeType===3).map(n => n.data);
          for (const key of ['aria-label','placeholder','title','alt']) text.push(el.getAttribute(key));
          for (const label of text) if (label && /\p{Script=Han}/u.test(label)) untranslated.push([section,label.trim()]);
        }
      }
      inspect('login',document.body);
      const settle = () => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      async function render(name,mount,data={}) {
        host.replaceChildren();
        view.api = async p => typeof data === 'function' ? data(p) : data;
        await mount(host,view);
        await settle();
        inspect(name,host);
        // Use an exact UI dictionary entry as a title, user name, private note, folder and query.
        if ([...host.querySelectorAll('[translate=no]')].some(el => el.textContent==='登录')) preserved.push(name);
      }
      const stamp = Date.now();
      const work = {id:'w',name:'登录',title:'登录',type:'PAPER',workId:'abc',workType:'PAPER',year:2023,
        revision:2,tags:'登录',folder:'登录',updatedAt:stamp,citationCount:2};
      await render('subscriptions',tools.mountSubscriptions,{revision:1,items:[
        {...work,attempts:0,createdAt:stamp,queryString:'q='+encodeURIComponent('登录'),mode:'LATEST',lastRevision:3}
      ]});
      await render('inbox',tools.mountInbox,{items:[
        {title:'新增或修订的研究成果 · R1',href:'./',id:'abc',deliveryState:'INBOX',category:'SUBSCRIPTION',reasons:['登录'],createdAt:stamp}
      ],muted:[],unread:1,page:0,size:20,total:1});
      await render('profile',personal.mountProfile);
      await render('privacy',profile.mountPrivacy,{mail:true,devices:[{isCurrent:true,issuedAt:stamp,expiresAt:stamp}],
        contact:{email:'test@example.org',digest:'DAILY'}});
      const close = host.querySelector('[name=confirmation]').form;
      const sent = [];
      view.api = async (_,request) => { sent.push(request.body.confirmation); };
      view.clearSession = () => {};
      const ask = window.confirm;
      window.confirm = () => true;
      for (const value of ['确认注销','DELETE']) {
        close.elements.confirmation.value=value;
        close.dispatchEvent(new Event('submit',{cancelable:true}));
        await settle();
      }
      window.confirm = ask;
      await render('resume',profile.mountResume,{fields:{},visible:[],works:[work],pinned:[]});
      await render('card',(h,v)=>profile.publicCard(h,v.api,'u'),{fields:{aboutMe:'登录'},works:[work],people:[],subjects:[],name:'登录'});
      await render('lab',lab.mountLab,{items:[work],merges:[],topics:[{entryId:'w',topic:'登录'}],
        notes:[{entryId:'w',id:'n',pageNumber:1,updatedAt:stamp,fields:{method:'登录'}}],
        plans:[{entryId:'w',todo:'登录',progress:50}]});
      await render('compare',lab.mountCompare,[work]);
      await render('feedback',feedback.mountFeedback,{items:[],total:0,size:20});
      await render('crawl',(h,v)=>crawl.mountCrawl(h,{request:v.api,onBack(){},signal:v.signal}),
        p=>p.includes('/tasks')?{items:[{id:'16',state:'SUCCESS',sourceId:'crossref',mode:'BACKFILL',queryText:'登录',
          fromDate:'2024-01-01',untilDate:'2024-01-30',createdAt:stamp,maxRecords:100}],page:0,total:1,size:20}:[]);
      const empty = {items:[],claims:[],total:0,size:20,page:0};
      for (const tab of ['overview','works','institutions','matches','authorization','statistics','imports']) {
        await render('admin-'+tab,(h,v)=>management.mountAdmin(h,v,()=>{},tab),empty);
        if (host.querySelectorAll('.admin-switch button').length!==7) throw Error('Admin tabs missing');
      }
      for (const section of ['favorites','reading','search']) {
        await render('library-'+section,(h,v)=>personal.mountLibrary(h,{request:v.api,section}),{
          items:[{...work,progress:55,savedAt:stamp,readAt:stamp,entryId:'i',
            queryString:'q='+encodeURIComponent('登录')+'&from=2020&type=PAPER',searchedAt:stamp}],
          counts:{favorites:1,reading:1,search:1},folders:[{folder:'',total:4},{folder:'登录',total:1}],page:0,total:1,size:20
        });
      }
      return {lang:document.documentElement.lang,untranslated,preserved,sent};
    });
    assert.equal(result.lang,'en');
    assert.deepEqual(result.untranslated,[]);
    for (const section of ['subscriptions','inbox','card','lab','compare','library-favorites','library-search']) {
      assert.ok(result.preserved.includes(section),'Changed user data in '+section);
    }
    assert.deepEqual(result.sent,['确认注销']);
    assert.deepEqual(errors,[]);
    console.log('PASS English login, workspace, library, admin, collection, confirmation and user-content isolation');
  } finally {await browser.close();}
}
run().catch(error=>{console.error(error);process.exitCode=1;});
