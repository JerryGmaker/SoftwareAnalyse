// Run from repo root on a disposable demo instance. --working-web overlays edited Web files.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const port=Number(process.argv[2]);
const out=process.argv[3];
assert(port>=18770 && port<=18773 && out);
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH});
  try {
    const page=await browser.newPage({viewport:{width:1366,height:900},reducedMotion:'reduce'});
    const base='http://127.0.0.1:'+port;
    await page.route('**/*',route=>{
      const url=new URL(route.request().url());
      if (url.origin!==base) return route.abort();
      if (process.argv.includes('--working-web') && url.pathname.startsWith('/api/web/')) {
        const root=path.resolve('frontend/web');
        const file=path.resolve(root,url.pathname.slice(9));
        if (file.startsWith(root+path.sep) && fs.existsSync(file) && fs.statSync(file).isFile()) return route.fulfill({path:file});
      }
      return route.continue();
    });
    await page.goto(base+'/api/web/index.html?dataset=demo');
    await page.locator('#results [data-work-id]').first().waitFor();
    const results=await page.evaluate(async()=>{
      const rows=[];
      for(let attempt=0;attempt<=100;attempt++) {
        const form=document.querySelector('#search-form');
        form.elements.namedItem('q').value='检索';
        const start=performance.now();
        const done=new Promise((resolve,reject)=>{
          const timeout=setTimeout(()=>reject(new Error('no catalog response')),10000);
          document.addEventListener('academic:catalog',()=>requestAnimationFrame(()=>requestAnimationFrame(()=>{
            clearTimeout(timeout);
            const row=document.querySelector('#results [data-work-id]');
            if (!row?.innerText.trim()) return reject(new Error('no readable row'));
            resolve([attempt,performance.now()-start,row.dataset.workId]);
          })),{once:true});
        });
        form.requestSubmit();
        rows.push(await done);
      }
      return rows;
    });
    assert.equal(new Set(results.map(row=>row[2])).size,1);
    const samples=results.slice(1).map(row=>row[1]).sort((a,b)=>a-b);
    const report={browser:browser.version(),first:results[0][1],p50:samples[49],p95:samples[94],results};
    console.log(report.browser, report.first, report.p50, report.p95);
    fs.writeFileSync(out,JSON.stringify(report,null,2)+'\n');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
