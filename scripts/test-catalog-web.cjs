// Run with Playwright installed. Every request is served from the working tree or a local fixture.
const assert = require('node:assert/strict');
const path = require('node:path');
const {chromium} = require('playwright');

async function run() {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(5000);
    const errors = [], searches = [], editions = [];
    page.on('pageerror', error => errors.push(error.message));
    const root = path.join(__dirname,'../frontend/web');
    const home = 'http://127.0.0.1/api/web/';
    const paper = {id:'p1',type:'PAPER',title:'Query optimization',year:2025,simulated:false};
    let waiting = true, external = 0;
    await page.addInitScript(() => {
      document.addEventListener('academic:catalog', event => {
        const {state,results} = event.detail;
        window.rendered = [state.get('revision'),results.querySelector('article')?.dataset.workId];
      });
      document.addEventListener('academic:detail', event => {
        window.renderedDetail = event.detail.detail.querySelector('h1').textContent;
      });
      Object.defineProperty(navigator,'clipboard',{value:{writeText:async text => window.snapshot=text}});
    });
    await page.route('**/*', async route => {
      const {pathname,searchParams:p} = new URL(route.request().url());
      if (pathname.startsWith('/api/web/')) {
        const file = pathname.slice('/api/web/'.length) || 'index.html';
        if (/^(?:assets\/)?[\w.-]+$/.test(file)) return route.fulfill({path:path.join(root,file)});
        return route.abort();
      }
      const revision = Number(p.get('revision') || 2873);
      if (pathname === '/api/works') {
        searches.push(p);
        const at = Number(p.get('page') || 0);
        if (at > 1000) return route.fulfill({status:400,json:{message:'请缩小检索范围'}});
        return route.fulfill({json:{revision,page:at,size:10,maxPage:1000,total:213778,items:[paper],dataset:'real'}});
      }
      if (pathname === '/api/works/p1') return route.fulfill({json:{...paper,revision}});
      if (pathname === '/api/reference') {
        if (revision === 2872) return route.fulfill({json:{institutions:[],fields:[],sourceInstitutions:[]}});
        return route.fulfill({json:{institutions:[{id:'I1',name:'甲大学'}],fields:[{name:'Computer Science'}],
          journalRankings:[{scheme:'JCR',tier:'Q2',editionYear:2025}],
          sourceInstitutions:[{name:'Fixture University'}]}});
      }
      if (pathname === '/api/statistics') return route.fulfill({json:waiting ? {revision,statisticsStatus:'PROCESSING'} :
        {revision,metrics:{total:1,papers:1,citationKnown:0,openPapers:0}}});
      if (pathname === '/api/papers/search-expansions') return route.fulfill({json:['query optimization']});
      if (pathname === '/api/papers/external-search') external++;
      if (pathname === '/api/trends') return route.fulfill({json:{downloads:[],keywords:[],vocabulary:[],minSearchClients:3}});
      if (pathname === '/api/auth/me') return route.fulfill({json:{id:'admin-fixture',username:'fixture',role:'ADMIN'}});
      if (pathname === '/api/admin/dashboard') return route.fulfill({json:{claims:[]}});
      if (pathname === '/api/admin/catalog-retention') return route.fulfill({json:{currentRevision:2873}});
      if (pathname === '/api/admin/journal-rankings/JCR') {
        editions.push(route.request().postDataJSON());
        return route.fulfill({json:{revision:2874,entries:1}});
      }
      return route.fulfill({json:{items:[],total:0}});
    });
    await page.goto(home+'?q=ai&revision=2872&page=1000');
    const link = name => page.getByRole('link',{name,exact:true});
    const button = name => page.getByRole('button',{name,exact:true});
    await page.locator('article[data-work-id="p1"]').waitFor();
    assert.deepEqual(await page.evaluate(() => window.rendered),['2872','p1']);
    assert.match(await page.locator('#result-summary').innerText(),/213,778/);
    assert.match(await page.locator('#pagination').innerText(),/最多可浏览 1,001 页/);
    assert.equal(await link('下一页').count(),0);
    await button('复制快照链接').click();
    assert.equal(await page.evaluate(() => window.snapshot),home+'?q=ai&revision=2872&page=1000');
    await page.locator('#advanced-search > summary').click();
    await page.locator('#reference-status').filter({hasText:'暂无可用领域'}).waitFor();
    assert.equal(await page.locator('select[name=institution]').isDisabled(),true);
    assert.equal(await page.locator('select[name=jcr]').isVisible(),false);
    await link('最新目录首页').click();
    await page.locator('#reference-status').filter({hasText:'来源机构按整篇论文匹配'}).waitFor();
    assert.equal(new URL(page.url()).searchParams.get('revision'),'2873');
    assert.equal(new URL(page.url()).searchParams.get('page'),null);
    assert.equal(await page.locator('select[name=institution]').isEnabled(),true);
    assert.equal(await page.locator('#source-institutions option').count(),1);
    assert.equal(await page.locator('select[name=cas]').isVisible(),false);
    await page.locator('select[name=jcr]').selectOption('Q2');
    await page.locator('input[name=sourceInstitution]').fill('Fixture');
    await page.locator('input[name=author]').fill('Alice');
    await page.locator('select[name=type]').selectOption('PATENT');
    assert.equal(await page.locator('input[name=author]').isDisabled(),true);
    await page.locator('select[name=type]').selectOption('PAPER');
    assert.equal(await page.locator('input[name=author]').inputValue(),'Alice');
    await button('检索').click();
    await link('下一页').click();
    await link('上一页').waitFor();
    const query = searches.at(-1);
    assert.equal(query.get('author'),'Alice');
    assert.equal(query.get('sourceInstitution'),'Fixture');
    assert.equal(query.get('jcr'),'Q2');
    assert.equal(query.get('page'),'1');
    assert.equal(query.get('revision'),'2873');
    await button('用相同问题查外部论文').click();
    assert.equal(await page.locator('input[name=problem]').inputValue(),'ai');
    assert.equal(external,0);
    await page.locator('.result-link').first().click();
    await page.locator('#detail h1').waitFor();
    assert.equal(await page.evaluate(() => window.renderedDetail),paper.title);
    await page.goto(home+'?q=ai&page=1001');
    await link('保留条件，返回第一页').click();
    await page.locator('article[data-work-id="p1"]').waitFor();
    assert.equal(searches.at(-1).get('q'),'ai');
    assert.equal(searches.at(-1).get('page'),'0');
    await page.goto(home+'?view=statistics');
    await button('暂停自动更新').click();
    waiting = false;
    await button('继续读取').click();
    await page.locator('.stat-card').filter({hasText:'成果总数'}).waitFor();
    await page.evaluate(() => sessionStorage.setItem('academic-workspace-session','fixture'));
    await page.goto(home+'account.html');
    await button('管理与治理').click();
    await button('导入与审计').click();
    await page.getByText('发布已授权的期刊分区名录',{exact:true}).click();
    const file = page.locator('input[name=edition]');
    const confirm = page.locator('input[name=authorized]');
    const upload = entries => file.setInputFiles({name:'fixture.json',mimeType:'application/json',
      buffer:Buffer.from(JSON.stringify({scheme:'JCR',editionYear:2025,sourceName:'合成名录',sourceUrl:'https://example.org/',entries}))});
    await upload([]);
    await confirm.check();
    await button('核对并发布名录').click();
    await page.getByText(/请提供 1 至 50,000 条完整记录/).waitFor();
    assert.equal(editions.length,0);
    await upload([{venue:'Journal',subject:'Test',tier:'Q2'}]);
    assert.equal(await confirm.isChecked(),false);
    await confirm.check();
    await Promise.all([page.waitForEvent('dialog').then(dialog => dialog.dismiss()),button('核对并发布名录').click()]);
    assert.equal(editions.length,0);
    await Promise.all([page.waitForEvent('dialog').then(dialog => dialog.accept()),button('核对并发布名录').click()]);
    await page.getByText(/已发布到 R2874/).waitFor();
    assert.equal(editions.length,1);
    assert.equal(editions[0].baseRevision,2873);
    assert.equal(editions[0].publishAuthorized,true);
    await page.evaluate(() => sessionStorage.removeItem('academic-workspace-session'));
    // Topic navigation is keyboard accessible. It must keep the current dataset.
    await page.goto(home + '?dataset=demo');
    await button('展开主题图谱').click();
    const map = page.locator('.discovery-art .constellation');
    await map.focus();
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('Escape');
    assert.equal(await button('展开主题图谱').getAttribute('aria-expanded'),'false');
    await page.setViewportSize({width:320,height:740});
    await button('展开主题图谱').click();
    await page.locator('[data-map-topic="data-mining"]').click();
    await page.waitForURL(/topic=data-mining/);
    assert.equal(await button('展开主题图谱').getAttribute('aria-expanded'),'false');
    await page.locator('.preview-open').first().click();
    await page.locator('.quick-reader .preview-abstract').waitFor();
    assert.equal(await page.locator('.quick-reader h3').textContent(),paper.title);
    assert.equal(searches.at(-1).get('dataset'),'demo');
    await page.keyboard.press('Escape');
    await page.locator('dialog.quick-reader').waitFor({state:'detached'});
    assert.equal(await page.locator('.batch-tools select').isVisible(),false);
    await page.setViewportSize({width:1280,height:800});
    // Keyboard search, accessible match text and an uninterrupted return from a paper.
    await page.goto(home + '?dataset=demo');
    await page.locator('.result-link').first().waitFor();
    await page.keyboard.press('/');
    assert.equal(await page.evaluate(() => document.activeElement.name),'q');
    await page.keyboard.type('Query');
    await page.keyboard.press('Enter');
    await page.locator('.result-link mark').waitFor();
    await link(paper.title).waitFor();
    await button('紧凑列表').click();
    await page.locator('.choose-work').first().check();
    await page.locator('.batch-tools select').selectOption('csv');
    await link(paper.title).click();
    await link('返回检索结果').click();
    await page.locator('.choose-work').first().waitFor();
    assert.ok(await page.locator('.choose-work').first().isChecked());
    assert.equal(await page.locator('.batch-tools select').inputValue(),'csv');
    assert.equal(await button('紧凑列表').getAttribute('aria-pressed'),'true');
    await page.getByLabel('跳转页码').fill('3');
    await button('跳转').click();
    await page.locator('.page-count').filter({hasText:'第 3 '}).waitFor();
    assert.equal(searches.at(-1).get('page'),'2');
    await page.getByRole('button',{name:'清空选集'}).click();
    await page.locator('#advanced-search > summary').click();
    await page.locator('input[name=fromYear]').fill('2022');
    await page.locator('select[name=sort]').selectOption('year');
    await page.locator('#applied-filters a').filter({hasText:'2022'}).click();
    await page.locator('.result-link').first().waitFor();
    assert.equal(searches.at(-1).get('q'),'Query');
    assert.equal(searches.at(-1).get('from'),null);
    assert.equal(searches.at(-1).get('sort'),'year');
    assert.equal(searches.at(-1).get('page'),'0');
    await page.locator('#advanced-search > summary').click();
    await page.locator('input[name=author]').waitFor();
    await page.evaluate(() => window.scrollTo(0,0));
    for (const width of [320,390,620,768,841,1024,1366]) {
      await page.setViewportSize({width,height:860});
      const issues = await page.evaluate(() => {
        const problems = [];
        const controls = document.querySelectorAll('.primary-filters input,.primary-filters select,.reset-button,#advanced-search>summary,#external-search>summary');
        for (const control of controls) {
          const rect = control.getBoundingClientRect();
          const hit = document.elementFromPoint(rect.left + rect.width/2,rect.top + rect.height/2);
          if (!control.contains(hit)) problems.push(control.name || control.textContent);
        }
        if (document.documentElement.scrollWidth > innerWidth) problems.push('overflow');
        return problems;
      });
      assert.deepEqual(issues,[], 'Filter controls at ' + width + 'px: ' + issues.join(', '));
    }
    assert.deepEqual(errors,[]);
    console.log('Catalog browser fixtures passed.');
  } finally {
    await browser.close();
  }
}
run().catch(error => {console.error(error);process.exitCode=1;});
