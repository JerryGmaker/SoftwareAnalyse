// Run against a disposable local APP_DEMO database only. The test account is closed on success.
const assert=require('node:assert/strict');
const {chromium}=require('playwright');

async function exercise(browser,base) {
  const url=new URL(base);
  assert.ok(url.protocol==='http:'&&['127.0.0.1','localhost'].includes(url.hostname));
  const context=await browser.newContext({viewport:{width:1340,height:900}});
  const page=await context.newPage();
  page.setDefaultTimeout(7500);
  const errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  page.on('dialog',async d=>d.accept());
  const home=new URL('account.html?dataset=demo',base).href;
  const button=name=>page.getByRole('button',{name,exact:true});
  const label=name=>page.getByLabel(name,{exact:true});
  const heading=title=>page.getByRole('heading',{name:title,exact:true}).waitFor();
  const status=text=>page.locator('.notice').filter({hasText:text}).waitFor();
  const username='desk.'+Date.now(),password='Testcase-'+username;
  const login=async pw=>{
    await page.locator('#login-name').fill(username);
    await page.locator('#login-password').fill(pw);
    await button('登录').click();
    await page.locator('#workspace-panel').waitFor();
  };
  const sizeCheck=async name=>{
    for (const width of [1340,980,390,320]) {
      await page.setViewportSize({width,height:875});
      const extra=await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth);
      assert.ok(extra<=1,name+' overflow at '+width+' by '+extra);
      if (process.env.WORKSPACE_SHOTS&&[1340,390].includes(width))
        await page.screenshot({path:process.env.WORKSPACE_SHOTS+'/'+name+'-'+width+'.png'});
    }
    await page.setViewportSize({width:1340,height:900});
  };
  try {
    await page.goto(home+'#register');
    await page.locator('#register-name').fill(username);
    await page.locator('#register-display').fill('验收用户');
    await page.locator('#register-password').fill(password);
    await button('注册账号').click();
    await login(password);
    await heading('我的申请');
    await sizeCheck('home');
    await button('私人研读库').click();
    await page.getByText('导入 BibTeX、RIS 或 DOI 清单',{exact:true}).click();
    await label('粘贴记录，DOI 每行一个').fill('10.9999/a\n10.9999/b\n10.9999/c\n10.9999/d\n10.9999/e\n10.9999/a\n10.9999/e\nbad');
    await button('预览导入').click();
    await button('确认新增 5 条').click();
    await status('已新增 5 条');
    const first=page.locator('.lab-record').first();
    await first.locator('summary').first().click();
    await first.getByText('新建私人笔记',{exact:true}).click();
    await first.getByLabel('方法',{exact:true}).fill('实验方法');
    await first.getByLabel('原文页码').fill('8');
    await first.getByRole('button',{name:'保存私人笔记'}).click();
    await status('笔记已保存');
    await first.getByText('添加阅读计划',{exact:true}).click();
    await first.getByLabel('进度（%）').fill('45');
    await first.getByLabel('下一步待办').fill('复核数据集');
    await first.getByRole('button',{name:'保存阅读计划'}).click();
    await status('计划已更新');
    await sizeCheck('notes');
    await first.locator('input[type=checkbox]').first().check();
    await label('专题名称').fill('课题');
    await button('应用').click();await status('整理完成');
    await button('撤销上一步').click();await status('已撤销');
    const works=await (await context.request.get(url.origin+'/api/works?dataset=demo&type=PAPER')).json();
    const ids=works.items.slice(0,2).map(item=>item.id);
    await page.goto(home+'&revision='+works.revision+'&ids='+ids.join(',')+'#compare');
    await page.locator('.comparison textarea').first().fill('研究问题');
    await button('保存草稿').click();await status('已保存私人草稿');
    await sizeCheck('compare');
    const [csv]=await Promise.all([page.waitForEvent('download'),button('导出 CSV').click()]);
    assert.match(csv.suggestedFilename(),/\.csv$/);
    await page.goto(home+'&query='+encodeURIComponent('type=PAPER&dataset=demo')+'#subscriptions');
    await label('名称').fill('我的论文订阅');
    await button('保存方案').click();await status('检索方案已保存');
    await button('暂停').click();await button('继续追踪').click();
    await page.goto(home+'&query='+encodeURIComponent('citedWork='+ids[0]+'&dataset=demo')+'#subscriptions');
    await label('名称').fill('论文被引');
    await button('保存方案').click();await status('检索方案已保存');
    const citation=page.locator('.desk-block').filter({has:page.getByRole('heading',{name:'论文被引',exact:true})});
    const href=await citation.getByRole('link',{name:'再次检索'}).getAttribute('href');
    assert.equal(new URL(href,home).searchParams.get('work'),ids[0]);
    await page.locator('.pref-trigger').click();
    await page.locator('.pref-panel [data-language="en"]').click();
    await button('Save alert').waitFor();
    await citation.getByRole('button',{name:'Pause'}).waitFor();
    await sizeCheck('subscriptions-en');
    await page.locator('.pref-panel [data-language="zh-CN"]').click();
    await page.keyboard.press('Escape');
    await sizeCheck('subscriptions');
    await button('消息中心').click();
    await button('同步动态').click();await status('已同步');await sizeCheck('messages');
    await button('学术名片').click();await label('姓名别名').fill('Alias');
    await button('保存履历与可见范围').click();await status('已保存');
    await sizeCheck('resume');
    await button('账号与隐私').click();
    await heading('登录设备');
    await sizeCheck('privacy');
    const [dump]=await Promise.all([page.waitForEvent('download'),button('导出个人数据').click()]);
    assert.match(dump.suggestedFilename(),/\.json$/);
    const current=page.locator('form').filter({hasText:'修改密码并退出'});
    await current.getByLabel('当前密码').fill(password);
    await current.getByLabel('新密码').fill(password+'2');
    await button('修改密码并退出').click();
    await login(password+'2');
    await button('账号与隐私').click();
    await page.getByText('注销账号',{exact:true}).click();
    const close=page.locator('form').filter({hasText:'永久注销账号'});
    await close.getByLabel('当前密码').fill(password+'2');
    await close.getByLabel('输入「确认注销」').fill('确认注销');
    await button('永久注销账号').click();
    await page.getByText('账号已注销。').waitFor();
    assert.deepEqual(errors,[]);
  } catch (e) {
    console.error(await page.locator('.notice:visible,#auth-message:visible').allInnerTexts(),errors);
    throw e;
  } finally {await context.close();}
}

module.exports=exercise;
if (require.main===module) (async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH||undefined});
  try {await exercise(browser,process.argv[2]);console.log('PASS 私人研读、论文比较、命名检索、消息、履历、账号安全');}
  finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
