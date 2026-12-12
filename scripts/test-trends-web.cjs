// Run with Playwright installed. All requests are intercepted before leaving the page.
const assert = require('node:assert/strict');
const path = require('node:path');
const {chromium} = require('playwright');

async function run() {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(3500);
    const posts = [], errors = [];
    let fail = false;
    page.on('pageerror', error => errors.push(error.message));
    await page.route('**/*', async route => {
      const request = route.request(), url = new URL(request.url());
      if (url.pathname === '/') return route.fulfill({contentType:'text/html',body:'<section id="trends"></section>'});
      if (url.pathname === '/api/trends') {
        if (fail) return route.fulfill({status:503});
        const days = Number(url.searchParams.get('days'));
        assert.ok([7,30].includes(days));
        const json = {
          days, dataset:url.searchParams.get('dataset'), minSearchClients:3, vocabulary:['ai','deep learning'],
          keywords: days === 30 ? [{term:'ai',requests:3}] : [],
          downloads: days === 30 ? [{id:'abc',title:'<bad> Demo',requests:12}] : []
        };
        return route.fulfill({json});
      }
      if (request.method() === 'POST') {
        posts.push([url.pathname, request.postDataJSON()]);
        return route.fulfill({status:204});
      }
      return route.abort();
    });
    await page.goto('http://127.0.0.1/');
    await page.addScriptTag({path:path.join(__dirname,'../frontend/web/trends.js')});
    await page.evaluate(() => Promise.all([
      window.academicTrends.show('demo'), window.academicTrends.search('ＡＩ', 'demo')
    ]));
    assert.equal(await page.locator('.trends-empty').count(), 2);
    await page.evaluate(() => window.academicTrends.search('alice@private.example', 'demo'));
    assert.deepEqual(posts, [['/api/trends/search', {term:'ai', dataset:'demo'}]]);
    await page.getByRole('button',{name:'近 30 天'}).click();
    await page.locator('.trends-list').first().waitFor();
    assert.equal(await page.locator('a').first().textContent(), '<bad> Demo');
    assert.equal(await page.locator('bad').count(), 0);
    assert.equal(await page.locator('a').first().getAttribute('href'), '?dataset=demo&work=abc');
    assert.equal(await page.locator('a').last().getAttribute('href'), '?dataset=demo&q=ai');
    await page.evaluate(() => window.academicTrends.download('abc'));
    assert.deepEqual(posts[1], ['/api/trends/download', {workId:'abc'}]);
    fail = true;
    await page.evaluate(() => window.academicTrends.show('real'));
    assert.equal(await page.locator('a').count(), 0);
    fail = false;
    await page.getByRole('button',{name:'重试'}).click();
    await page.locator('.trends-list').first().waitFor();
    assert.equal(await page.locator('a').last().getAttribute('href'), '?dataset=real&q=ai');
    assert.deepEqual(errors, []);
    console.log('PASS 热榜空态、7/30 天、热词隐私、下载请求、链接隔离和重试');
  } finally {
    await browser.close();
  }
}
run().catch(error => { console.error(error); process.exitCode = 1; });
