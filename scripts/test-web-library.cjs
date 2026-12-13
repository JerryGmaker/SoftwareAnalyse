// Run only against a disposable local APP_DEMO=true database.
// node scripts/test-web-library.cjs http://127.0.0.1:18785/api/web/
const assert = require('node:assert/strict');

async function testLibrary(browser, origin) {
  const base = new URL(origin);
  if (base.protocol !== 'http:' || !['127.0.0.1','localhost'].includes(base.hostname)) {
    throw new Error('Use a loopback demo database only.');
  }
  const home = new URL('index.html?dataset=demo&type=PAPER', base).href;
  const desk = new URL('account.html#library', base).href;
  const username = 'lib.' + Date.now() + '.' + Math.random().toString(36).slice(2,7);
  const password = 'Test-' + username;
  const context = await browser.newContext();
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('dialog', dialog => dialog.accept());
  page.setDefaultTimeout(12000);
  const button = name => page.getByRole('button', {name, exact:true});
  const heading = name => page.getByRole('heading', {name, exact:true}).waitFor();
  const login = async (name = username) => {
    await page.locator('#login-name').fill(name);
    await page.locator('#login-password').fill(password);
    await button('登录').click();
  };
  const register = async name => {
    await page.locator('#register-tab').click();
    await page.locator('#register-name').fill(name);
    await page.locator('#register-display').fill('文献库验收');
    await page.locator('#register-password').fill(password);
    await button('注册账号').click();
    await page.locator('#auth-message').filter({hasText:'注册成功'}).waitFor();
  };
  const item = page.locator('.library-item').first();
  const card = page.locator('#results article.result-card').first();
  const clickAndWait = async (action, run) => {
    const [response] = await Promise.all([
      page.waitForResponse(r => new URL(r.url()).pathname === '/api/me/library/' + action), run()
    ]);
    assert.equal(response.status(), 200, await response.text());
  };
  try {
    const guest = [];
    const watch = request => { if (request.url().includes('/api/me/library')) guest.push(request.url()); };
    page.on('request',watch);
    await page.goto(home);
    await card.getByRole('link',{name:'登录收藏'}).waitFor();
    assert.deepEqual(guest, []);
    page.off('request',watch);
    const title = await card.locator('.result-link').innerText();
    await card.getByRole('link',{name:'登录收藏'}).click();
    await register(username);
    await clickAndWait('reading',login);
    await heading(title);
    await clickAndWait('favorite', () => button('收藏').click());
    await button('已收藏').waitFor();
    await page.goto(desk);
    await heading('我的收藏（1）');
    // F6. Every format exports this selection, without leaking private tags or notes.
    for (const [format,ext,signature] of [
      ['csv','csv',/目录版本.*原始标识/],['xlsx','xlsx',/^PK/],
      ['bib','bib',/^@(article|misc)\{work/],['ris','ris',/^TY  - JOUR/],
      ['apa','txt',/\((?:\d{4}|n\.d\.)\)/],['gb','txt',/^\[1\].*\[J\]/]
    ]) {
      await page.getByLabel('导出格式').selectOption(format);
      const [file] = await Promise.all([page.waitForEvent('download'), button('导出 1 条').click()]);
      assert.ok(file.suggestedFilename().endsWith('.'+ext));
      const chunks = [];
      for await (const chunk of await file.createReadStream()) chunks.push(chunk);
      const data=Buffer.concat(chunks).toString('utf8');
      assert.match(data,signature);
      if (format==='csv') {
        assert.ok(data.includes(title.replaceAll('"','""')));
        assert.match(data,/演示数据/);
        assert.match(data,/"目录版本","原始标识","来源","题录版本"/);
        assert.match(data,/"演示数据","[^"]+","\d+","[^"]*","[^"]*","\d+","ACTIVE"/);
      }
      if (['ris','bib','apa','gb'].includes(format)) assert.match(data,/目录 R\d+ · 题录 R\d+/);
      if (format==='ris') assert.ok(data.includes('TI  - '+title));
    }
    await item.getByText('整理收藏').click();
    await item.getByLabel('文件夹（可输入新名称）').fill('课题 A');
    await item.getByLabel('标签（用逗号分隔）').fill('方法，重点,方法');
    // N5. Theme and language changes must preserve an unsaved folder and tags.
    await page.locator('.pref-trigger').click();
    await page.locator('.pref-panel [data-theme="light"]').click();
    await page.locator('.pref-panel [data-language="en"]').click();
    assert.equal(await item.getByLabel('Folder (or new name)').inputValue(),'课题 A');
    await page.locator('.pref-panel [data-language="zh-CN"]').click();
    await page.locator('.pref-panel [data-theme="dark"]').click();
    await page.keyboard.press('Escape');
    assert.equal(await item.getByLabel('标签（用逗号分隔）').inputValue(),'方法，重点,方法');
    await button('保存分类').click();
    await item.getByText('课题 A · #方法 · #重点').waitFor();
    await page.getByLabel('按文件夹筛选').selectOption('f:课题 A');
    await page.getByLabel('按标签筛选').fill('重点');
    await button('筛选').click();
    await page.getByText('管理文件夹“课题 A”').click();
    await page.getByLabel(/^新名称/).fill('毕业设计');
    await button('移动全部收藏').click();
    await item.getByText('毕业设计 · #方法 · #重点').waitFor();
    await button('阅读记录').click();
    await heading('阅读记录（1）');
    await item.getByText(/更新进度/).click();
    await item.getByLabel('进度（%）').fill('65');
    await button('保存进度').click();
    await item.getByText('已读 65% · 更新进度').waitFor();
    // F5. A progress change in the legacy reading history appears in the new plan editor.
    await button('我的收藏').click();
    await item.getByRole('link',{name:'笔记与计划'}).click();
    const record = page.locator('.lab-record').first();
    await record.getByText('添加阅读计划',{exact:true}).click();
    assert.equal(await record.getByLabel('进度（%）').inputValue(),'65');
    await button('检索历史').click();
    await heading('检索历史（0）');
    await clickAndWait('search', () => page.goto(home));
    await card.getByRole('button',{name:'已收藏', exact:true}).waitFor();
    await page.goto(desk);
    await button('检索历史').click();
    await heading('检索历史（1）');
    const replay = item.getByRole('link',{name:'再次检索'});
    const replayURL = new URL(await replay.getAttribute('href'), base);
    assert.equal(replayURL.searchParams.get('dataset'), 'demo');
    assert.equal(replayURL.searchParams.get('type'), 'PAPER');
    assert.ok(!replayURL.searchParams.has('revision') && !replayURL.searchParams.has('page'));
    await clickAndWait('search', () => replay.click());
    await clickAndWait('reading', () => card.locator('.result-link').click());
    await page.getByRole('link',{name:'阅读进度 65%'}).click();
    await heading('阅读记录（1）');
    await button('退出登录').click();
    await page.getByText('已退出登录。').waitFor();
    await register(username + '.b');
    await login(username + '.b');
    for (const name of ['我的收藏','阅读记录','检索历史']) {
      await button(name).click();
      await heading(name + '（0）');
    }
    await button('退出登录').click();
    await page.getByText('已退出登录。').waitFor();
    await login();
    await button('我的收藏').click();
    await item.getByText('毕业设计 · #方法 · #重点').waitFor();
    await button('取消收藏').click();
    await heading('我的收藏（0）');
    await button('阅读记录').click();
    await item.getByText('已读 65% · 更新进度').waitFor();
    await button('删除记录').click();
    await heading('阅读记录（0）');
    await button('检索历史').click();
    await button('清空检索历史').click();
    await heading('检索历史（0）');
    assert.deepEqual(errors, []);
    return 'PASS 游客与跨账号隔离、六种导出、切换偏好保留输入、收藏分类、进度与计划同步、重复检索与历史清理、重新登录后的服务端持久化';
  } catch (error) {
    const notices = await page.locator('[role=status]:visible').allInnerTexts();
    throw new Error([error.message,...notices,...errors].filter(Boolean).join('\n'), {cause:error});
  } finally { await context.close(); }
}

module.exports = testLibrary;

if (require.main === module) {
  const {chromium} = require('playwright');
  (async () => {
    const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH});
    try { console.log(await testLibrary(browser, process.argv[2])); }
    finally { await browser.close(); }
  })().catch(error => { console.error(error); process.exitCode = 1; });
}
