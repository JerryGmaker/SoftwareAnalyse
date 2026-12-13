// For a disposable local APP_DEMO instance. Logins below are limited to the local demo roles.
const {chromium} = require('playwright');
const assert = require('node:assert/strict');
async function exercisePreferences(browser, base) {
  const url = new URL(base);
  assert.ok(url.protocol === 'http:' && ['localhost','127.0.0.1'].includes(url.hostname));
  const context = await browser.newContext({viewport:{width:1250,height:830}});
  const page = await context.newPage();
  const errors = [];
  page.setDefaultTimeout(7000);
  page.on('pageerror', error => errors.push(error.message));
  const change = async (key, option) => {
    const button = page.locator('.pref-trigger');
    if (!await page.locator('.pref-panel').isVisible()) await button.click();
    await page.locator('.pref-panel [data-'+key+'="'+option+'"]').click();
  };
  const dismiss = async () => {
    await page.keyboard.press('Escape');
    assert.ok(await page.locator('.pref-panel').isHidden());
    assert.ok(await page.locator('.pref-trigger:focus').count());
  };
  const size = async name => {
    const widths = [1250,1024,966,901,801,800,390,320];
    for (const width of widths) {
      await page.setViewportSize({width,height:830});
      const bounds = await page.evaluate(() => {
        const header = document.querySelector('.header-inner').getBoundingClientRect();
        const prefs = document.querySelector('.pref-trigger').getBoundingClientRect();
        const brand = document.querySelector('.brand').getBoundingClientRect();
        return {overflow:document.documentElement.scrollWidth-innerWidth, header:header.height, out:prefs.right-header.right, row:Math.abs(brand.y+brand.height/2-prefs.y-prefs.height/2)};
      });
      assert.ok(bounds.header < 82 && bounds.out<1 && bounds.overflow<=1 && bounds.row<5,
        [name,width,JSON.stringify(bounds)].join(' '));
      if (process.env.WORKSPACE_SHOTS && [1250,320].includes(width)) {
        await page.screenshot({animations:'disabled',path:process.env.WORKSPACE_SHOTS+'/pref-'+name+'-'+width+'.png'});
      }
    }
    await page.setViewportSize({width:1250,height:830});
  };
  try {
    await page.goto(new URL('?dataset=demo', base).href);
    const q = page.locator('.query-label input');
    const select = page.locator('.type-select select');
    await page.locator('.result-card').first().waitFor();
    assert.equal(await page.locator('html').getAttribute('data-appearance'), 'dark');
    await q.fill('藏品 & My research');
    await select.selectOption('PAPER');
    const paper = await page.locator('.result-title').first().textContent();
    await page.locator('.pref-trigger').focus();
    await page.keyboard.press('Enter');
    await change('language','en');
    await change('theme','light');
    await dismiss();
    assert.equal(await q.inputValue(),'藏品 & My research');
    assert.equal(await select.inputValue(),'PAPER');
    assert.equal(await page.locator('.result-title').first().textContent(),paper);
    assert.equal(await page.locator('.search-line .primary-button').innerText(),'Search');
    await size('search');
    await page.locator('#advanced-search > summary').click();
    const author = page.locator('#search-form input[name=author]');
    await author.fill('张三');
    await change('theme','auto');
    await page.emulateMedia({colorScheme:'dark'});
    await page.locator('html[data-appearance=dark]').waitFor();
    await page.emulateMedia({colorScheme:'light'});
    await page.locator('html[data-appearance=light]').waitFor();
    await change('language','zh-CN');
    await dismiss();
    assert.equal(await author.inputValue(),'张三');
    assert.equal(await q.inputValue(),'藏品 & My research');
    assert.equal(await page.locator('.search-line .primary-button').innerText(),'检索');
    await change('language','en');
    await dismiss();
    await page.locator('#advanced-search > summary').click();
    await page.locator('.result-title a').first().click();
    await page.locator('#detail .library-favorite').waitFor();
    assert.equal(await page.locator('#detail .library-favorite').innerText(),'Sign in to save');
    await size('detail');
    await page.goto(new URL('account.html?dataset=demo',base).href);
    await page.locator('html[lang=en][data-appearance=light]').waitFor();
    const name = page.locator('#login-name'), password = page.locator('#login-password');
    await name.fill('reader');
    await password.fill('DemoPass2026!');
    await change('theme','dark');
    await change('language','zh-CN');
    await change('theme','light');
    await change('language','en');
    await dismiss();
    assert.equal(await name.inputValue(), 'reader');
    assert.equal(await password.inputValue(),'DemoPass2026!');
    await size('login');
    await page.getByRole('button',{name:'Sign in',exact:true}).click();
    await page.locator('#workspace-panel').waitFor();
    await page.locator('[data-desk=library]').click();
    await page.locator('#workspace-content .desk-panel').first().waitFor();
    await size('library');
    await page.goto(new URL('lists.html?dataset=demo',base).href);
    await page.locator('.hub-intro h1').waitFor();
    await size('lists');
    await page.goto(new URL('account.html?dataset=demo',base).href);
    await page.locator('#logout').click();
    await name.fill('admin');
    await password.fill('DemoPass2026!');
    await page.getByRole('button',{name:'Sign in',exact:true}).click();
    await page.getByRole('heading',{name:'Admin workspace'}).waitFor();
    await size('admin');
    await page.locator('#logout').click();
    await name.waitFor();
    assert.deepEqual(errors,[]);
    console.log('Display preferences passed: form state, cross-page language, theme, keyboard, mobile and role layouts.');
  } finally { await context.close(); }
}
module.exports = {exercisePreferences};
if (require.main === module) (async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH});
  try { await exercisePreferences(browser,process.argv[2]); }
  finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
