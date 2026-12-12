// Run against a disposable demo database, using scripts/serve-web.py or the JAR's /api/web/ path.
// With Playwright and its Chromium installed: node scripts/test-web-workflows.cjs http://127.0.0.1:18785
const assert = require('node:assert/strict');

async function testWorkflows(browser, origin) {
  const url = new URL(origin);
  if (url.protocol !== 'http:' || !['127.0.0.1', 'localhost'].includes(url.hostname)) {
    throw Error('Choose a loopback preview connected to a disposable APP_DEMO=true API.');
  }
  const home = new URL('account.html', url).href;
  const username = 'webtest.' + Date.now() + '.' + Math.random().toString(36).slice(2, 7);
  const displayName = '网页验收 ' + username;
  const password = 'Test-' + username;
  const applicantSession = await browser.newContext();
  const reviewerSession = await browser.newContext();
  const applicant = await applicantSession.newPage();
  const reviewer = await reviewerSession.newPage();
  const errors = [];
  for (const page of [applicant, reviewer]) {
    page.on('pageerror', error => errors.push(error.message));
    page.setDefaultTimeout(10000);
  }
  const button = (page, title) => page.getByRole('button', { name: title, exact: true });
  const state = (page, name) => page.locator('.desk-panel > div > .state-tag[data-state="' + name + '"]').waitFor();
  async function login(page, name, secret) {
    await page.locator('#login-name').fill(name);
    await page.locator('#login-password').fill(secret);
    await button(page, '登录').click();
    await page.locator('#workspace-panel').waitFor();
  }
  async function outcome(action, reason, finalState) {
    await button(reviewer, '领取审核').click();
    await state(reviewer, 'UNDER_REVIEW');
    await reviewer.getByRole('combobox', { name: /^审核结论/ }).selectOption(action);
    await reviewer.getByLabel('审核依据或需补充的内容').fill(reason);
    await button(reviewer, '提交审核结论').click();
    await state(reviewer, finalState);
  }
  try {
    const demoCatalog = new URL('?dataset=demo', url).href;
    const get = async path => {
      const response = await applicant.request.get(new URL(path,url).href);
      assert.equal(response.status(),200,path);
      return response.json();
    };
    const network = await get('/api/graph?dataset=demo');
    assert.ok(network.edges.length);
    const edge = network.edges[0];
    const person = network.nodes.find(item => item.id === edge.source);
    const directory = new URL('directory.html?dataset=demo',url);
    await applicant.goto(directory.href);
    await applicant.getByLabel('名称或编号').fill(person.id);
    await button(applicant,'查找').click();
    await applicant.getByRole('link',{name:'查看学者门户'}).first().click();
    await applicant.getByRole('heading',{name:person.name,exact:true}).waitFor();
    await applicant.getByRole('button',{name:/来源候选/}).click();
    await applicant.getByRole('heading',{name:'来源署名候选',exact:true}).waitFor();
    await applicant.goto(new URL('directory.html?view=network&dataset=demo',url).href);
    const graph = applicant.locator('canvas[aria-label]');
    await graph.waitFor();
    await button(applicant,'关系层级').click();
    assert.equal(await button(applicant,'关系层级').getAttribute('aria-pressed'),'true');
    await button(applicant,'放大').click();
    const zoom = applicant.locator('.network-toolbar output');
    assert.equal(await zoom.textContent(),'125%');
    await graph.press('Home');
    assert.equal(await zoom.textContent(),'100%');
    await button(applicant,'机构分组').click();
    assert.equal(await button(applicant,'机构分组').getAttribute('aria-pressed'),'true');
    await applicant.getByLabel('起点学者编号').fill(edge.source);
    await applicant.getByLabel('终点学者编号').fill(edge.target);
    await Promise.all([
      applicant.waitForResponse('**/api/graph?*'),
      button(applicant,'加载共著网络').click()
    ]);
    assert.equal(await applicant.getByLabel('起点学者编号').inputValue(),edge.source);
    assert.equal(await applicant.getByLabel('终点学者编号').inputValue(),edge.target);
    const [shortest] = await Promise.all([
      applicant.waitForResponse('**/api/graph/path?*'),
      button(applicant,'计算最短共著路径').click()
    ]);
    const graphPath = await shortest.json();
    assert.equal(graphPath.revision,network.revision);
    assert.equal(graphPath.hops,1);
    await applicant.getByRole('button',{name:new RegExp(edge.weight + ' 篇')}).filter({visible:true}).last().click();
    await applicant.getByRole('heading',{name:'共同论文 · ' + edge.weight + ' 篇'}).waitFor();
    const proof = await get('/api/graph/evidence?' + new URLSearchParams({dataset:'demo',source:edge.source,target:edge.target,revision:network.revision}));
    const work = proof.items[0];
    await applicant.getByRole('link',{name:work.title,exact:true}).click();
    await applicant.getByRole('heading',{name:work.title,exact:true}).waitFor();
    await applicant.getByRole('link',{name:'反馈成果资料'}).click();
    await applicant.getByRole('heading',{name:'提交数据反馈'}).waitFor();
    const question = await applicant.locator('label').filter({has:applicant.locator('input[name=answer]')}).textContent();
    const operands = question.match(/\d+/g).map(Number);
    await applicant.locator('input[name=answer]').fill(String(operands[0] + operands[1]));
    await applicant.getByLabel('问题描述').fill('隔离数据库验收反馈');
    await applicant.getByLabel('核验证据网址').fill('https://example.org/demo-feedback');
    await button(applicant,'提交反馈').click();
    await applicant.getByRole('heading',{name:'反馈已受理'}).waitFor();
    await applicant.goto(demoCatalog);
    const subject = applicant.getByRole('link', { name: '软件架构', exact: true });
    const [topicResults] = await Promise.all([
      applicant.waitForResponse(r => r.url().includes('/api/works?') && r.url().includes('topic=software-architecture')),
      subject.click()
    ]);
    assert.equal(topicResults.status(), 200);
    assert.ok((await topicResults.json()).items.length > 0);
    await applicant.locator('#result-summary').filter({ hasText: /软件架构.*篇论文/ }).waitFor();
    assert.equal(await applicant.getByRole('combobox', { name: '检索关键词' }).inputValue(), '');
    await applicant.locator('.result-link').first().click();
    await applicant.getByRole('link', { name: '返回检索结果' }).click();
    assert.equal(await subject.getAttribute('aria-current'), 'true');
    await applicant.getByRole('link', { name: '清除主题' }).click();
    assert.equal(new URL(applicant.url()).searchParams.has('topic'), false);
    await applicant.locator('#advanced-search > summary').click();
    await applicant.getByLabel('布尔表达式', {exact:true}).fill('软件架构 OR "软件工程"');
    const [booleanResults] = await Promise.all([
      applicant.waitForResponse(r => r.url().includes('/api/works?') && new URL(r.url()).searchParams.has('booleanQuery')),
      button(applicant, '检索').click()
    ]);
    assert.equal(booleanResults.status(), 200);
    await applicant.getByRole('combobox', {name:'检索关键词'}).fill('软件架构');
    await button(applicant, '检索').click();
    const glossaryLink = applicant.getByRole('link', {name:'扩展检索', exact:true});
    const [glossaryResults] = await Promise.all([
      applicant.waitForResponse(response => {
        const request = new URL(response.url());
        return request.pathname === '/api/works' && request.searchParams.getAll('variant').includes('software architecture');
      }),
      glossaryLink.click()
    ]);
    assert.equal(glossaryResults.status(), 200);
    assert.equal((await glossaryResults.json()).effectiveFilters.booleanQuery, '软件架构 OR "软件工程"');
    const sourceQuery = 'эволюция архитектуры';
    const translatedQuery = '软件架构演化';
    const catalogApi = request => request.pathname === '/api/works';
    const expansionApi = '**/api/works/expansions';
    await applicant.route(catalogApi, async route => {
      const response = await route.fetch();
      if (!response.ok()) return route.fulfill({response});
      return route.fulfill({response,json:{...(await response.json()),searchAgentEnabled:true}});
    });
    await applicant.route(expansionApi, route => {
      assert.deepEqual(route.request().postDataJSON(), {q:sourceQuery});
      return route.fulfill({json:{queries:[translatedQuery]}});
    });
    await applicant.getByRole('combobox', {name:'检索关键词'}).fill(sourceQuery);
    await button(applicant,'检索').click();
    const [expandedResults] = await Promise.all([
      applicant.waitForResponse(response => {
        const request = new URL(response.url());
        return request.pathname === '/api/works' && request.searchParams.get('variant') === translatedQuery;
      }),
      button(applicant,'扩展检索').click()
    ]);
    const expanded = await expandedResults.json();
    assert.equal(expandedResults.status(),200);
    assert.equal(expanded.effectiveFilters.booleanQuery,'软件架构 OR "软件工程"');
    assert.ok(expanded.items.some(item => item.expandedMatchQuery === translatedQuery));
    await applicant.locator('.result-match').filter({hasText:translatedQuery}).first().waitFor();
    await applicant.unroute(catalogApi);
    await applicant.unroute(expansionApi);
    await applicant.locator('#external-search summary').click();
    await applicant.getByRole('searchbox', {name:'研究问题'}).fill('如何用变异测试评估软件？');
    await applicant.getByRole('checkbox', {name:'mutation testing',exact:true}).waitFor();
    await applicant.route('**/api/papers/external-search',route=>{
      const body=route.request().postDataJSON();
      assert.equal(body.mode,'semantic');assert.equal(body.arxiv,true);assert.ok(body.terms.includes('mutation testing'));
      return route.fulfill({json:{sources:{OpenAlex:'OK',arXiv:'LIMITED'},items:[{
        title:'Mutation Testing Example',year:2025,versions:[{source:'OpenAlex',published:true,url:'https://openalex.org/W123'}]
      }]}});
    });
    await button(applicant,'查找外部论文').click();
    await applicant.getByRole('heading',{name:'Mutation Testing Example'}).waitFor();
    await applicant.locator('#external-search-status').filter({hasText:'arXiv 达到额度或频率限制'}).waitFor();
    await reviewer.goto(home);
    await login(reviewer, 'admin', 'DemoPass2026!');
    await reviewer.getByRole('heading', { name: '申请审核' }).waitFor();
    assert.equal(await button(reviewer, '本人统计').count(), 0);
    for (const label of ['成果检索', '学术成果平台']) {
      await reviewer.getByRole('link', { name: label, exact: true }).click();
      await reviewer.getByRole('heading', { name: '学术成果检索' }).waitFor();
      assert.equal(reviewerSession.pages().length, 1);
      await reviewer.getByRole('link', { name: '个人工作台' }).click();
      await reviewer.getByRole('heading', { name: '申请审核' }).waitFor();
    }
    await reviewer.reload();
    await reviewer.locator('#workspace-user').filter({ hasText: '管理员' }).waitFor();
    const [sourcesResponse] = await Promise.all([
      reviewer.waitForResponse('**/api/admin/crawl/sources'),
      button(reviewer, '来源采集').click()
    ]);
    const sources = await sourcesResponse.json();
    const openalex = sources.find(source => source.id === 'openalex');
    const schedule = reviewer.locator('#crawl-schedule-form');
    const sourceSelector = reviewer.getByLabel('数据来源');
    await sourceSelector.selectOption('cnipa-patents');
    await schedule.locator('[name=scheduleEnabled]').waitFor({state:'hidden'});
    await schedule.locator('[name=minIntervalMs]').waitFor();
    await sourceSelector.selectOption('crossref');
    const enabled = schedule.locator('[name=scheduleEnabled]');
    const issn = schedule.locator('[name=scheduleIssn]');
    const query = schedule.locator('[name=scheduleQuery]');
    const interval = schedule.locator('[name=scheduleEveryMinutes]');
    async function saveSchedule(sourceId = 'crossref') {
      const original = sources.find(source => source.id === sourceId);
      const [response] = await Promise.all([
        reviewer.waitForResponse('**/api/admin/crawl/sources/' + sourceId + '/settings'),
        button(reviewer, '保存定时计划').click()
      ]);
      const saved = await response.json();
      assert.ok(response.ok(), saved.message);
      assert.equal(saved.enabled, original.enabled);
      assert.equal(saved.minIntervalMs, original.minIntervalMs);
      return saved;
    }
    await enabled.check();
    await issn.fill('0098-5589');
    await interval.fill('1440');
    const daily = await saveSchedule();
    assert.equal(daily.scheduleEnabled, true);
    assert.equal(daily.scheduleIssn, '0098-5589');
    assert.equal(daily.scheduleEveryMinutes, 1440);
    await sourceSelector.selectOption('openalex');
    await query.waitFor();
    assert.equal(await issn.isVisible(), false);
    assert.equal(await enabled.isEnabled(), openalex.apiKeyConfigured);
    await query.fill('software testing');
    await interval.fill('360');
    if (openalex.apiKeyConfigured) await enabled.check();
    const topical = await saveSchedule('openalex');
    assert.equal(topical.scheduleQuery, 'software testing');
    assert.equal(topical.scheduleEveryMinutes, 360);
    assert.equal(topical.scheduleEnabled, openalex.apiKeyConfigured);
    await button(reviewer, '返回工作台').click();
    await button(reviewer, '来源采集').click();
    await schedule.waitFor();
    assert.equal(await enabled.isChecked(), true);
    assert.equal(await issn.inputValue(), '0098-5589');
    assert.equal(await interval.inputValue(), '1440');
    await sourceSelector.selectOption('openalex');
    assert.equal(await query.inputValue(), 'software testing');
    assert.equal(await interval.inputValue(), '360');
    assert.equal(await enabled.isChecked(), openalex.apiKeyConfigured);
    if (openalex.apiKeyConfigured) {
      await enabled.uncheck();
      assert.equal((await saveSchedule('openalex')).scheduleEnabled, false);
    }
    await sourceSelector.selectOption('crossref');
    assert.equal(await enabled.isChecked(), true);
    await interval.fill('720');
    assert.equal((await saveSchedule()).scheduleEveryMinutes, 720);
    await enabled.uncheck();
    assert.equal((await saveSchedule()).scheduleEnabled, false);
    await reviewer.getByLabel('库内论文 ID 或 DOI', {exact: true}).waitFor();
    await reviewer.getByLabel('论文 DOI', {exact: true}).fill('10.1038/nphys1170');
    await button(reviewer, '创建任务').click();
    const draft = reviewer.locator('[data-tasks] article').first();
    await draft.filter({hasText:'10.1038/nphys1170'}).getByText('待启动', {exact:true}).waitFor();
    const [startResponse] = await Promise.all([
      reviewer.waitForResponse('**/api/admin/crawl/tasks/*/actions'),
      draft.getByRole('button', {name:'启动采集'}).click()
    ]);
    const started = await startResponse.json();
    assert.ok(startResponse.ok(), started.message);
    assert.equal(started.doi, '10.1038/nphys1170');
    assert.equal(started.runnable, true);
    await draft.getByRole('button',{name:'查看任务详情'}).click();
    const [stoppedResponse] = await Promise.all([
      reviewer.waitForResponse('**/api/admin/crawl/tasks/*/actions'),
      button(reviewer,'请求停止').click()
    ]);
    assert.equal((await stoppedResponse.json()).state,'STOPPED');
    await button(reviewer, '返回工作台').click();
    await reviewer.getByRole('heading', {name:'申请审核'}).waitFor();
    await applicant.goto(home);
    await applicant.getByRole('link', { name: '注册', exact: true }).click();
    await applicant.locator('#register-name').fill(username);
    await applicant.locator('#register-display').fill(displayName);
    await applicant.locator('#register-password').fill(password);
    await button(applicant, '注册账号').click();
    await applicant.locator('#auth-message').filter({ hasText: '注册成功' }).waitFor();
    await login(applicant, username, password);
    await applicant.locator('#workspace-user').filter({ hasText: '普通用户' }).waitFor();
    await applicant.getByRole('heading', {name:'我的申请'}).waitFor();
    if (await button(applicant, '来源采集').count()) throw Error('普通用户看到了管理员采集入口。');
    assert.equal(await button(applicant,'管理与治理').count(),0);
    await button(applicant,'个人资料').click();
    await applicant.getByLabel('个人简介').fill('桌面功能迁移验收');
    await button(applicant,'保存个人资料').click();
    await applicant.getByText('个人资料已保存。',{exact:true}).waitFor();
    await button(applicant,'返回列表').click();
    await button(applicant, '新建申请').click();
    await applicant.getByLabel('申请类型').selectOption('IDENTITY');
    await applicant.getByLabel('申请说明及核验依据').fill('隔离测试库身份材料 ' + username);
    await button(applicant, '保存草稿').click();
    await state(applicant, 'DRAFT');
    await button(applicant, '提交审核').click();
    await state(applicant, 'PENDING_REVIEW');

    await button(reviewer, '刷新').click();
    await reviewer.locator('.claim-row').filter({ hasText: displayName }).click();
    await state(reviewer, 'PENDING_REVIEW');
    await outcome('NEED_MORE_INFO', '请补充所属研究小组。', 'NEED_MORE_INFO');
    await button(applicant, '刷新详情').click();
    await state(applicant, 'NEED_MORE_INFO');
    await applicant.getByLabel('补充材料说明').fill('补充材料：隔离演示组 ' + username);
    await button(applicant, '补充并重新提交').click();
    await state(applicant, 'PENDING_REVIEW');
    await button(reviewer, '刷新详情').click();
    await state(reviewer, 'PENDING_REVIEW');
    await outcome('APPROVE', '隔离测试库材料已核对。', 'APPROVED');
    await button(applicant, '刷新详情').click();
    await state(applicant, 'APPROVED');
    await button(applicant, '返回列表').click();
    await button(applicant, '刷新').click();
    await applicant.locator('#workspace-user').filter({ hasText: '科研人员' }).waitFor();
    await button(applicant, '本人统计').click();
    await applicant.getByRole('heading', { name: '本人统计', exact: true }).waitFor();
    const [statistics] = await Promise.all([
      applicant.waitForResponse('**/api/me/statistics?dataset=demo'),
      applicant.getByLabel('成果数据目录').selectOption('demo')
    ]);
    assert.equal(statistics.status(), 200);
    assert.equal((await statistics.json()).outcomes.dataset, 'demo');
    await applicant.getByText('共 1 项 · 全部目录', { exact: true }).waitFor();
    await applicant.getByText('科研人员身份认证 · 已通过 · 1 项', { exact: true }).waitFor();
    await button(applicant, '返回列表').click();
    await button(applicant, '新建申请').click();
    await applicant.getByLabel('申请类型').selectOption('CORRECTION');
    await applicant.getByRole('button', { name: '查找成果' }).waitFor();
    await button(reviewer,'返回列表').click();
    await button(reviewer,'管理与治理').click();
    await reviewer.getByRole('heading',{name:'各类申请待办'}).waitFor();
    await button(reviewer,'成果治理').click();
    await reviewer.getByText('成果状态与修订',{exact:true}).click();
    await reviewer.getByLabel('题名或成果编号').fill(work.id);
    await button(reviewer,'查找').click();
    await button(reviewer,work.title).click();
    await reviewer.getByLabel('状态操作').selectOption('RETRACT');
    await reviewer.getByLabel('核验依据').fill('隔离测试库撤稿操作');
    await reviewer.getByLabel('证据网址').fill('https://example.org/withdrawn');
    await reviewer.getByLabel('确认变更上述成果状态').check();
    const [lifecycle] = await Promise.all([
      reviewer.waitForResponse(response => response.request().method() === 'POST' && response.url().endsWith('/lifecycle')),
      button(reviewer,'发布状态变更').click()
    ]);
    assert.equal(lifecycle.status(),200);
    assert.equal((await lifecycle.json()).afterState,'RETRACTED');
    await button(reviewer,'统计任务与版本').click();
    await reviewer.getByLabel('数据目录').selectOption('demo');
    await reviewer.getByLabel('关键词',{exact:true}).fill('软件工程');
    const [task] = await Promise.all([
      reviewer.waitForResponse(response => response.request().method() === 'POST' && response.url().includes('/api/admin/statistics/tasks?')),
      button(reviewer,'提交统计更新').click()
    ]);
    assert.equal(task.status(),202);
    await button(applicant, '退出登录').click();
    await applicant.locator('#auth-message').filter({ hasText: '已退出登录' }).waitFor();
    await applicant.reload();
    await applicant.locator('#login-form button').waitFor();
    assert.equal(await applicant.locator('#workspace-panel').isVisible(), false);
    assert.ok(!(await applicantSession.cookies()).some(cookie => cookie.name === '__Secure-academic-remember'));
    await applicant.getByRole('checkbox',{name:'在此浏览器保持登录 30 天'}).check();
    await login(applicant, username, password);
    const stored = await applicantSession.storageState();
    const remembered = stored.cookies.find(cookie => cookie.name === '__Secure-academic-remember');
    assert.ok(remembered?.httpOnly && remembered.secure && remembered.expires > Date.now()/1000);
    const reopened = await browser.newContext({storageState:stored});
    try {
      const fresh = await reopened.newPage();
      fresh.setDefaultTimeout(10000);
      await fresh.goto(home);
      await fresh.locator('#workspace-user').filter({hasText:displayName}).waitFor();
      await button(fresh,'退出登录').click();
      await fresh.locator('#auth-message').filter({hasText:'已退出登录'}).waitFor();
      assert.ok(!(await reopened.cookies()).some(cookie => cookie.name === '__Secure-academic-remember'));
      await applicant.reload();
      await applicant.locator('#login-form button').waitFor();
      assert.equal(await applicant.locator('#workspace-panel').isVisible(),false);
    } finally { await reopened.close(); }
    if (errors.length) throw Error(errors.join('\n'));
    return 'PASS 学者门户、共著路径与同版证据、反馈、会话、记住登录与退出撤销、个人资料、采集启停、申请审核、生命周期与统计任务';
  } catch (error) {
    const messages = [];
    for (const page of [applicant, reviewer]) {
      const visible = await page.locator('[role=status]:visible').allInnerTexts();
      messages.push(...visible.filter(Boolean));
    }
    throw new Error([error.message, ...messages, ...errors].join('\n'), { cause: error });
  } finally {
    await applicantSession.close();
    await reviewerSession.close();
  }
}

module.exports = testWorkflows;

if (require.main === module) {
  const { chromium } = require('playwright');
  (async () => {
    const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH||undefined});
    try { console.log(await testWorkflows(browser, process.argv[2])); }
    finally { await browser.close(); }
  })().catch(error => { console.error(error); process.exitCode = 1; });
}
