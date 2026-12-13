// Run after seed-search-demo.py on a disposable H2 demo only. Creates a throwaway reader.
const assert=require('node:assert/strict');
const {readFile}=require('node:fs/promises');
const {chromium}=require('playwright');
const port=Number(process.argv[2]||18786);
if(!Number.isInteger(port)||port<18770||port>18789)throw Error('Choose an isolated demo port (18770–18789).');
const base='http://127.0.0.1:'+port+'/api/';
const home=base+'web/?dataset=demo';
function demoDocument(){
  const commands='0.2 0.3 0.7 rg 40 78 210 14 re f\n';
  const objects=['<< /Type /Catalog /Pages 2 0 R >>','<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 150] /Resources << >> /Contents 4 0 R >>',
    '<< /Length '+commands.length+' >>\nstream\n'+commands+'endstream'];
  let pdf='%PDF-1.4\n';
  const offsets=objects.map((object,i)=>{
    const start=pdf.length;
    pdf+=(i+1)+' 0 obj\n'+object+'\nendobj\n';
    return String(start).padStart(10,'0')+' 00000 n \n';
  });
  const table=pdf.length;
  return Buffer.from(pdf+'xref\n0 5\n0000000000 65535 f \n'+offsets.join('')+
    'trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n'+table+'\n%%EOF\n');
}
async function run(){
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH||undefined});
  try {
    const p=await browser.newPage(), guest=await browser.newPage({viewport:{width:390,height:844}});
    const errors=[];
    const capture=async(page,name)=>{
      if(!process.env.FLOW_EVIDENCE_DIR)return;
      await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));
      await page.screenshot({path:require('node:path').join(process.env.FLOW_EVIDENCE_DIR,name+'.png')});
    };
    for(const page of [p,guest]){
      page.setDefaultTimeout(7500);
      page.on('pageerror',error=>errors.push(error.message));
      await page.route('**/api/web/**',async route=>{
        if(!process.env.WEB_FROM_TREE)return route.continue();
        const file=new URL(route.request().url()).pathname.slice(9)||'index.html';
        if(!/^(?:assets\/)?[\w.-]+$/.test(file))return route.abort();
        return route.fulfill({path:require('node:path').resolve(__dirname,'../frontend/web',file)});
      });
    }
    const user={username:'flow.'+Date.now(),password:'TestFlow2026!',displayName:'隔离测试读者'};
    assert.ok((await p.request.post(base+'auth/register',{data:user})).ok());
    const login=await p.request.post(base+'auth/login',{data:{username:user.username,password:user.password}});
    assert.equal(login.status(),200);
    await p.goto(home);
    await p.evaluate(t=>sessionStorage.setItem('academic-workspace-session',t),(await login.json()).token);
    await p.reload();
    const btn=name=>p.getByRole('button',{name,exact:true});
    const jump=name=>p.getByRole('link',{name,exact:true});
    const boxes=p.locator('.choose-work');
    await boxes.first().waitFor();
    await p.locator('input[name=q]').fill('2023 至 2025 年的软件缺陷预测论文');
    await p.locator('#search-intent').click();
    await btn('确认检索').waitFor();
    assert.equal(await p.locator('[name=intent-from]').inputValue(),'2023');
    assert.equal(await p.locator('[name=intent-to]').inputValue(),'2025');
    await capture(p,'intent');
    await btn('确认检索').click();
    await p.locator('#result-summary').filter({hasText:'36'}).waitFor();
    const chosen=[];
    async function select(n){
      for(let i=0;i<n;i++){
        await boxes.nth(i).check();
        chosen.push(await boxes.nth(i).inputValue());
      }
    }
    await select(3);
    await p.getByLabel('跳转页码').fill('3');
    await btn('跳转').click();
    await p.locator('.page-count').filter({hasText:'第 3 '}).waitFor();
    await select(2);
    assert.equal(new Set(chosen).size,5);
    await p.locator('.result-link').first().click();
    await jump('返回检索结果').click();
    await p.getByText('已选 5 篇',{exact:true}).waitFor();
    assert.equal(await p.locator('.choose-work:checked').count(),2);
    await capture(p,'selection');
    const download=async n=>{
      await p.locator('.batch-tools select').selectOption('csv');
      const [file]=await Promise.all([p.waitForEvent('download'),btn('批量导出').click()]);
      const csv=await readFile(await file.path(),'utf8');
      assert.equal(csv.trim().split(/\r?\n/).length,n+1);
      for(const id of chosen.slice(0,n))assert.ok(csv.includes(id));
    };
    await download(5);await boxes.nth(1).uncheck();await download(4);await boxes.nth(1).check();
    const current=p.url();
    p.once('dialog',d=>d.dismiss());
    await p.locator('input[name=q]').fill('人工智能');
    await btn('检索').click();assert.equal(p.url(),current);
    await jump('建书单').click();
    await p.getByLabel('书单名称').fill('软件缺陷预测 · 五篇');
    await p.getByLabel(/导读/).fill('按研究方法阅读');
    await btn('保存为私有书单').click();
    await btn('生成分享链接').click();
    const address=await p.getByLabel('分享链接',{exact:true}).inputValue();
    await btn('二维码').click();
    await p.waitForFunction(()=>document.querySelector('.hub-qr')?.naturalWidth>0);
    await guest.goto(address);
    await guest.getByText('按研究方法阅读',{exact:true}).waitFor();
    assert.equal(await guest.locator('.hub-paper').count(),5);
    assert.equal(await guest.evaluate(()=>document.documentElement.scrollWidth),390);
    await capture(guest,'shared');
    await btn('撤销分享').click();
    await p.getByText(/已撤销分享/).waitFor();
    await guest.reload();
    await guest.getByText('无法访问书单',{exact:true}).waitFor();
    assert.equal(await guest.locator('.hub-paper').count(),0);
    await capture(guest,'revoked');
    await p.goto(current);
    await p.getByText('已选 5 篇',{exact:true}).waitFor();
    await p.locator('.selection-menu').getByRole('link',{name:'研读',exact:true}).click();
    await btn('确认纳排并创建任务').click();
    await btn('研读下一篇').click();
    await p.getByText(/1 \/ 5 篇/).waitFor();
    await btn('暂停').click();
    await btn('继续任务').click();
    await btn('处理剩余篇目').click();
    await btn('写入论文比较').waitFor();
    await capture(p,'study');
    const revise=p.getByText('核对摘录与修订比较字段',{exact:true}).first();
    await revise.click();
    const sample=p.getByLabel('样本',{exact:true}).first();
    await sample.fill('核对原始样本');
    await btn('保存字段修订').click();
    await p.getByText('字段修订已保存，草稿保持不变。').waitFor();
    await p.reload();
    await revise.click();
    assert.equal(await sample.inputValue(),'核对原始样本');
    const file=p.waitForEvent('download');
    await btn('下载纳排记录').click();
    const selection=JSON.parse(await readFile(await (await file).path(),'utf8'));
    assert.deepEqual(selection.selected,[...chosen]);
    assert.equal(selection.dataset,'demo');
    await btn('写入论文比较').click();
    await p.getByText('比较表已存入工作台。').waitFor();
    const report=p.getByLabel('综述草稿');
    const draft=await report.inputValue();
    assert.ok(draft.includes('未读取论文全文'));
    for(const id of chosen)assert.ok(draft.includes(id));
    await report.fill(draft+'\n已人工核对。');
    await btn('保存到私人空间').click();
    await p.getByText('报告已保存。').waitFor();
    await p.setViewportSize({width:390,height:844});
    await p.reload();
    assert.ok((await report.inputValue()).includes('已人工核对。'));
    assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth),390);
    console.log('PASS 摘录、暂停和恢复、五篇比较、综述回链、保存、窄屏研读');
    await p.goto(base+'web/study.html?dataset=demo');
    await p.getByLabel(/方向或主题/).fill('软件缺陷预测');
    await p.getByLabel('起始年').fill('2024');
    let externalCount=0;
    await p.route('**/api/papers/external-search',async route=>{
      externalCount++;
      assert.equal(route.request().postDataJSON().query,'软件缺陷预测');
      await route.fulfill({json:{sources:{OpenAlex:'OK',arXiv:'LIMITED'},items:[
        {title:'目录内已匹配',doi:'10.99999/course.defects.36'},{title:'未经核对的外库题录'}
      ]}});
    });
    assert.equal(externalCount,0);
    await p.getByLabel(/另向 OpenAlex/).check();
    await btn('确认范围并检索').click();
    await p.getByText('未经核对的外库题录',{exact:true}).waitFor();
    assert.equal(externalCount,1);
    await p.getByLabel('补充候选的题名或 DOI').fill('软件缺陷预测');
    await btn('查找补充论文').click();
    await p.getByText(/已在候选中的论文不能重复添加/).waitFor();
    assert.equal(externalCount,1);
    await p.getByRole('checkbox',{name:/站内/}).first().uncheck();
    await btn('进入纳排核对').click();
    await btn('确认纳排并创建任务').waitFor();
    await p.getByLabel('排除理由').first().fill('不符合样本要求');
    assert.ok((await p.getByLabel(/问题拆分、研究时间/).inputValue()).includes('2024'));
    await p.setViewportSize({width:1280,height:800});
    await p.goto(current);
    await jump('加入课题组').click();
    await p.getByLabel('新组名称').fill('软件质量研究小组');
    await btn('创建').click();
    await p.getByLabel('课题分类').fill('缺陷预测');
    await btn('添加或移动所选 5 条题录').click();
    await p.getByText('共享文献 · 5').waitFor();
    await p.getByLabel('组内批注').first().fill('组会需核对数据集');
    await btn('发布批注').first().click();
    await p.getByText(/· 组会需核对数据集/).waitFor();
    await capture(p,'team');
    const files=p.locator('.hub-entry details').first();
    await files.locator('summary').click();
    await files.locator('input[type=file]').setInputFiles({name:'example.pdf',mimeType:'application/pdf',buffer:demoDocument()});
    await files.getByLabel(/授权依据/).fill('本组原创模拟图形');
    p.once('dialog',d=>d.accept());
    await files.getByRole('button',{name:'上传新版本'}).click();
    const open=files.getByRole('button',{name:'阅读与高亮'});
    await open.click();
    const doc=p.locator('.pdf-paper');
    await doc.locator('img').waitFor();
    await doc.press('ArrowRight');
    await doc.press('Shift+ArrowRight');
    await p.getByLabel('私人批注（可选）').fill('这是我个人的标记');
    await btn('保存高亮').click();
    await p.getByText('高亮已保存。',{exact:true}).waitFor();
    await p.locator('.pdf-reader').getByRole('button',{name:'关闭',exact:true}).click();
    await open.click();
    await p.getByText('这是我个人的标记',{exact:true}).waitFor();
    await capture(p,'pdf');
    await p.setViewportSize({width:390,height:844});
    assert.ok(await p.locator('.pdf-reader').evaluate(e=>e.scrollWidth<=e.clientWidth+1));
    p.once('dialog',d=>d.accept());
    await btn('删除高亮').click();
    await p.getByText('高亮已删除。',{exact:true}).waitFor();
    console.log('PASS PDF 上传、原页键盘框选、私人批注持久化、窄屏阅读、删除');
    await guest.goto(p.url());
    await guest.getByText('登录工作台').waitFor();
    assert.equal(await guest.getByText(/组会需核对数据集/).count(),0);
    await guest.goto(base+'web/community.html?dataset=demo');
    await guest.getByText('最新论文',{exact:true}).waitFor();
    await guest.getByText('近 7 天热词与下载',{exact:true}).waitFor();
    assert.equal(await guest.evaluate(()=>document.documentElement.scrollWidth),390);
    await p.goto(base+'web/community.html?dataset=demo&feed=1');
    await p.getByText('关注动态',{exact:true}).waitFor();
    await p.getByText('本库还没有可见的关注动态。',{exact:true}).waitFor();
    await p.getByText('为你推荐',{exact:true}).waitFor();
    console.log('PASS 跨库核对与未收录来源隔离、建组、组内批注、访客拒绝、窄屏社区');
    assert.deepEqual(errors,[]);
    console.log('PASS 36 篇智能检索、跨页 3+2、进出详情、5/4 条导出、取消换条件、匿名分享与撤销');
  }finally{await browser.close()}
}
run().catch(e=>{console.error(e);process.exitCode=1});
