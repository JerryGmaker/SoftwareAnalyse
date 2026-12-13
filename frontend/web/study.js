(() => {
  'use strict';
  const {root,dataset,panel,muted,el,field,row,button,primary,query,api,nav,choose,val,link,msg,url,paper}=Hub;
  const {raw,t:ui}=Hub;
  // Only regenerate suggested values. A user's edits and saved reports are immutable on a language switch.
  const suggestions=new WeakMap();
  function suggest(field,render){
    const input=field.input;
    input.value=render();
    suggestions.set(input,{render,value:input.value});
    input.addEventListener('input',()=>suggestions.delete(input),{once:true});
  }
  window.addEventListener('academic-languagechange',()=>{
    for(const input of root.querySelectorAll('input,textarea')){
      const item=suggestions.get(input);
      if(item&&input.value===item.value)input.value=item.value=item.render();
    }
  });
  const fields={question:'研究问题',contribution:'贡献',method:'方法',dataset:'数据集',sample:'样本',conditions:'实验条件',baseline:'基线',openSource:'开源状态',metrics:'指标与结果',limitations:'局限'};
  const states={QUEUED:'待处理',RUNNING:'正在研读',REVIEW:'待核对',PAUSED:'暂停',FAILED:'未完成',CANCELLED:'已取消',DONE:'已完成'};
  const path='me/studies';
  const project=query.get('id');
  const write=(name,text)=>PaperTools.save(new Blob([text],{type:'text/markdown;charset=utf-8'}),ui(name)+'.md');
  const when=t=>new Date(t).toLocaleDateString('zh-CN');
  function tick(label,initial=false){
    const wrap=el('label',null,'hub-row');
    const input=el('input');input.type='checkbox';input.checked=initial;
    wrap.append(input,el('span',label));wrap.input=input;return wrap;
  }

  // Constrain reading to locally identifiable works so annotations always link to a real catalog version.
  function discovery(config,host){
    const scope=field('方向或主题，例如「软件缺陷预测」','','text',500);
    const research=field('研究问题','','text',500);
    const rules=field('问题拆分与纳排条件','按方法、数据来源和指标比较。排除与主题无关或不可核对的记录。','area',1400);
    const initialRules=rules.input.value;
    suggest(rules,()=>ui(initialRules));
    const from=field('起始年','','number'),to=field('结束年','','number');
    const outside=tick('另向 OpenAlex 和 arXiv 发送主题词，使用服务器检索额度。');
    const results=el('div',null,'hub-stack');
    let epoch=0;
    const query=panel('拟定研究范围',muted('站内检索默认开启。外部查询只发送主题词，返回结果按 DOI 匹配站内题录。'),
      scope,research,row(from,to),rules,outside);
    for(const input of query.querySelectorAll('input,textarea'))input.oninput=()=>{epoch++;results.replaceChildren()};
    query.append(primary('确认范围并检索',async()=>{
      if(!val(scope)||!val(rules))throw Error('请填写主题、问题拆分与纳排条件。');
      const current=++epoch,term=val(scope),a=val(from),b=val(to);
      if([a,b].some(y=>y&&!/^\d{4}$/.test(y))||a&&b&&a>b)throw Error('请输入有效的年份范围。');
      const params={type:'PAPER',q:term,dataset,size:20,excludeRetracted:true};
      if(a)params.from=a;
      if(b)params.to=b;
      const data=await api('works?'+new URLSearchParams(params),'GET',undefined,true);
      if(current!==epoch)return;
      const candidates=new Map(),sources=new Map();
      function add(work,source){
        if(!work?.id||work.lifecycleState==='RETRACTED'||(a&&!(work.year>=Number(a)))||(b&&!(work.year&&work.year<=Number(b))))return;
        if(!candidates.has(work.id)&&candidates.size>=100)return;
        candidates.set(work.id,work);
        const set=sources.get(work.id)||new Set();set.add(source);sources.set(work.id,set);
      }
      for(const work of data.items)add(work,'站内');
      const hint=muted('当前返回前 20 条本地候选，可在检索页使用完整筛选和跨页选集。');
      results.replaceChildren(panel('初筛候选',hint,link('查看全部站内结果',url('./',params),'page-link')));
      const details=[];
      let trace='站内目录 R'+data.revision;
      if(outside.input.checked){
        hint.textContent='正在核查外部候选…';
        try{
          const remote=await api('papers/external-search','POST',{query:term,mode:'keyword',arxiv:true,terms:[],openFulltext:false},true);
          if(current!==epoch)return;
          const norm=doi=>String(doi||'').trim().toLowerCase().replace(/^https?:\/\/(?:dx\.)?doi\.org\//,'');
          const dois=[...new Set(remote.items.map(w=>norm(w.doi)).filter(Boolean))].slice(0,100);
          const {matches}=dois.length?await api('works/local-matches','POST',{dataset,revision:data.revision,dois},true):{matches:{}};
          const found=Object.values(matches).map(w=>w.id);
          const local=found.length?await api('works/selection','POST',{dataset,revision:data.revision,workIds:found},true):[];
          if(current!==epoch)return;
          const seen=new Set();
          for(const item of remote.items){
            const key=norm(item.doi);
            if(key&&seen.has(key))continue;
            if(key)seen.add(key);
            const work=local.find(w=>w.id===matches[key]?.id);
            if(work&&work.type==='PAPER')add(work,'跨库匹配');
            else details.push(muted([item.title,item.year,item.doi].filter(Boolean).join(' · ')));
          }
          trace+=' · '+Object.entries(remote.sources).map(([k,v])=>k+' '+v).join(' · ');
          hint.textContent=trace+'。可调整主题后重新检索。';
        }catch{
          trace+=' · 外部查询未完成';
          hint.textContent='外部服务暂时不可用，保留本站结果。再次确认范围可重试。';
        }
      }
      if(current!==epoch)return;
      const box=panel('核对候选 · '+candidates.size+' 篇',muted('先挑选 1 到 20 篇进入下一轮。下一步可记录排除理由。'));
      const choices=[], options=el('div',null,'hub-stack');
      const extra=field('补充候选的题名或 DOI','','text',300);
      const status=muted('仅添加当前年份范围和目录版本中的论文，候选最多 100 篇。');
      function renderChoices(){
        const prior=new Map(choices.map(c=>[c.id,c.chosen.input.checked]));
        choices.length=0;options.replaceChildren();
        for(const [id,w] of candidates){
          const chosen=tick([...sources.get(id)].join(' / '),prior.get(id)??(choices.length<20));
          options.append(row(chosen,paper(w,dataset,data.revision)));
          choices.push({id,chosen});
        }
        box.querySelector('h2').textContent='核对候选 · '+choices.length+' 篇';
      }
      renderChoices();
      const hits=el('div',null,'hub-stack');
      let lookup=0;
      extra.input.oninput=()=>{lookup++;hits.replaceChildren()};
      box.append(options,extra,row(button('查找补充论文',async()=>{
        if(!val(extra))throw Error('请先输入题名或 DOI。');
        const stamp=++lookup;
        const res=await api('works?'+new URLSearchParams({...params,q:val(extra),revision:data.revision,size:10}),'GET',undefined,true);
        if(stamp!==lookup||current!==epoch)return;
        hits.replaceChildren();
        for(const w of res.items){
          const addOne=button('添加候选',()=>{
            if(candidates.size>=100)throw Error('候选已达 100 篇。');
            add(w,'手动补充');renderChoices();addOne.replaceWith(muted('已添加'));status.textContent='已添加，进入下一步前请核对勾选。';
          });
          addOne.disabled=candidates.has(w.id);
          hits.append(row(paper(w,dataset,data.revision),addOne));
        }
        status.textContent=res.items.length?'仅显示前 10 条，已在候选中的论文不能重复添加。':'未找到匹配论文，请检查题名、年份与 DOI。';
      }),status),hits);
      box.append(primary('进入纳排核对',()=>{
        const selection=choices.filter(s=>s.chosen.input.checked).map(s=>s.id);
        if(!selection.length||selection.length>20)throw Error('请选择 1 至 20 篇论文。');
        const userRules=val(rules),defaultRules=suggestions.has(rules.input);
        const context={revision:data.revision,ids:choices.map(s=>s.id),selection,question:val(research)||term,
          renderPlan:()=>[term,ui((a||'不限')+' 至 '+(b||'不限')),ui(trace),defaultRules?ui(initialRules):userRules].join('\n')};
        host.replaceChildren();
        return plan(config,host,context);
      }));

      results.append(box);
      if(details.length)results.append(panel('未匹配站内题录 · '+details.length,muted('以下仅供人工核查，不能作为已阅读证据。'),...details));
    }));
    host.append(query,results);
  }
  async function plan(config,host,context){
    const ids=context?.ids||Hub.ids, revision=context?.revision??Hub.revision;
    if(!ids.length)return discovery(config,host);
    const all=await api('works/selection','POST',{dataset,revision,workIds:ids},true);
    if(all.length!==ids.length)throw Error('选集已变更，请核对后重新选择。');
    const question=field('研究问题',context?.question||query.get('q')||'这些论文采用了哪些方法？结论是否一致？','text',500);
    const plan=field('问题拆分、研究时间、来源与纳排条件','对比研究方法、实验指标、局限和结论。仅检查所选目录中的公开摘要。','area',3000);
    const initialQuestion=question.input.value,initialPlan=plan.input.value;
    if(!context?.question&&!query.get('q'))suggest(question,()=>ui(initialQuestion));
    suggest(plan,context?.renderPlan||(()=>ui(initialPlan)));
    const mode=choose('处理方式',config.modelAvailable?{extract:'本地摘要摘录', 'translate-zh':'模型辅助 · 译为中文','translate-en':'模型辅助 · 译为英文'}:{extract:'本地摘要摘录'});
    const consent=tick('同意将研究问题和所选公开摘要发送至配置的模型服务，可能产生费用。');
    consent.hidden=true;
    mode.input.onchange=()=>{consent.hidden=val(mode)==='extract';consent.input.checked=false};
    const form=panel('确认研读计划',muted((dataset==='demo'?'演示数据':'真实数据')+' · R'+revision+' · 仅使用题录和摘要，私人笔记与附件不会发送给模型。'),
      question,plan,mode,consent,muted(config.modelAvailable?'每次只处理一篇，上限 '+config.maxCalls+ ' 次模型请求。'+(config.callPriceFen?'每次按 '+config.callPriceFen+' 分预留，任务预算 '+config.budgetFen+' 分，实际费用以服务商为准。':'未设置单价，仅限制请求次数。'):'未配置研读模型。可用原文摘录、关键词匹配与人工比较。'));
    const choices=[];
    for(const work of all){
      const use=tick('纳入',work.type==='PAPER'&&(context?context.selection.includes(work.id):choices.length<20));
      use.input.disabled=work.type!=='PAPER';
      const why=field('排除理由',work.type==='PAPER'?'':'非论文记录','text',300);
      if(work.type!=='PAPER')suggest(why,()=>ui('非论文记录'));
      why.hidden=use.input.checked;
      use.input.onchange=()=>{why.hidden=use.input.checked};
      choices.push({work,use,why});
      const container=el('section',null,'hub-entry');
      container.append(row(use,paper(work,dataset,revision)),why);
      if(work.type==='PAPER')container.append(window.researchFiles(work.id));
      form.append(container);
    }
    const create=primary('确认纳排并创建任务',async()=>{
      const workIds=choices.filter(r=>r.use.input.checked).map(r=>r.work.id);
      const excluded=Object.fromEntries(choices.filter(r=>!r.use.input.checked).map(r=>[r.work.id,val(r.why)]));
      if(!workIds.length || workIds.length>20 || Object.values(excluded).some(x=>!x))throw Error('请纳入 1 至 20 篇论文，并填写每篇排除理由。');
      const response=await api(path,'POST',{question:val(question),plan:val(plan),dataset,revision,workIds,excluded,
        mode:val(mode),consent:consent.input.checked});
      location.replace(url('study.html',{id:response.id}));
    });
    form.append(row(create,link('返回检索',url('./'),'page-link')));
    host.append(form);
  }

  function evidence(d,work,n,edits){
    const box=panel('['+(n+1)+'] '+work.title);
    const cite=url('./',{dataset:d.dataset,revision:work.revision,work:work.id});
    box.append(row(link('回到题录 · R'+work.revision,cite,'page-link'),
      link('讨论这篇论文',url('community.html',{dataset:d.dataset,work:work.id,forum:1}),'page-link'),
      button('复制摘要',()=>navigator.clipboard.writeText(work.abstractText).then(()=>msg('已复制原文。')))));
    const meta=d.papers.find(p=>p.id===work.id);
    if(meta){
      const missing=['year','doi','venue'].filter(k=>!meta[k]);
      const label={year:'年份',doi:'DOI',venue:'发表载体'};
      box.append(row(PaperTools.cite(meta),muted(missing.length?'请核对缺失字段 · '+missing.map(k=>label[k]).join('、'):'引用仍需核对卷期、页码和作者顺序。')));
    }
    const original=el('details');
    original.append(el('summary',work.truncated?'查看摘要前 8,000 字':'查看作者摘要'),work.abstractText?raw(el('blockquote',work.abstractText)):el('blockquote','未收录摘要'));
    box.append(original);
    if(work.directions?.length)box.append(muted('研究方向 · '+work.directions.join('、')));
    if(work.keywords?.length)box.append(muted('来源关键词 · '+work.keywords.join('、')));
    const matched=el('blockquote',work.quote || '摘要没有提供足够依据，无法判断。');
    if(work.quote)raw(matched);
    box.append(el('h3',work.mode==='extract'?'与问题相关的摘要原句':'回答与证据'),matched);
    if(work.quote)box.append(muted('摘要第 '+(work.abstractText.indexOf(work.quote)+1)+' 字起 · 仅供核对，不代表全文结论。'));
    for(const [k,title] of Object.entries({answer:'问题回答',glossary:'术语解释',translation:'译文',summary:'摘要概述'})){
      if(work[k])box.append(el('h3',title+(work.mode==='extract'?' · 原文首句':' · 机器生成，需核实')),raw(el('p',work[k],'hub-copy')));
    }
    const correction=el('details');
    correction.append(el('summary','核对摘录与修订比较字段'));
    const group=el('div',null,'hub-stack');
    const map={};
    for(const [key,label] of Object.entries(fields)){
      const edit=field(label,work.corrections?.[key]??work.fields[key],'area',1000);
      edit.input.placeholder='未知';
      map[key]=edit;group.append(edit);
      if(work.fields[key])group.append(muted('作者原句 · 摘要第 '+(work.positions?.[key]||work.abstractText.indexOf(work.fields[key])+1)+' 字起'),raw(el('blockquote',work.fields[key])));
    }
    edits[work.id]=map;
    correction.append(group);
    box.append(correction,window.researchFiles(work.id));
    return box;
  }
  function review(d,edit){
    const source=d.evidence.map((item,i)=>'['+(i+1)+'] '+item.title+' · R'+item.revision+' · '+new URL(url('./',{dataset:d.dataset,work:item.id,revision:item.revision}),location.href).href);
    const text=['# '+d.question,ui('## 研读范围'),d.plan,ui('仅依据公开摘要，未读取论文全文。')];
    const count=n=>ui('（'+n+' 篇）');
    const timeline=new Map(),topics=new Map();
    const excerpt=s=>s.length>185?s.slice(0,185)+'…':s;
    for(const [i,item] of d.evidence.entries()){
      const year=d.papers.find(p=>p.id===item.id)?.year||ui('缺年');
      const line='['+(i+1)+'] '+excerpt(val(edit[item.id].method)||ui('方法不详'))+' · '+excerpt(val(edit[item.id].metrics)||ui('未提供可核查结果'));
      const subjects=item.directions?.length?item.directions:item.keywords;
      for(const t of (subjects?.length?subjects:[ui('方向未知')]).slice(0,3)){
        const topic=String(t).slice(0,50);
        topics.set(topic,[...(topics.get(topic)||[]),'['+(i+1)+'] '+year]);
      }
      timeline.set(year,[...(timeline.get(year)||[]),line]);
    }
    text.push(ui('## 主题与年份'),ui('仅统计已核对的选集，不能据此推断领域整体趋势。较长的字段仅展示节选。'));
    for(const [topic,refs] of topics)text.push('### '+topic+count(refs.length),refs.sort().join(' · '));
    text.push(ui('## 研究路线与年份分布'));
    for(const year of [...timeline.keys()].sort())text.push('### '+year+count(timeline.get(year).length),...timeline.get(year));
    for(const [key,label] of Object.entries(fields)){
      text.push('## '+ui(label));
      const groups=new Map();
      for(const [i,item] of d.evidence.entries()){
        const value=excerpt(val(edit[item.id][key]));
        if(value)groups.set(value,[...(groups.get(value)||[]),i+1]);
        else text.push('['+(i+1)+'] '+ui('未提取到证据。'));
      }
      for(const [line,refs] of groups)text.push(refs.map(i=>'['+i+']').join(' ')+' '+line);
    }
    text.push(ui('## 分歧与证据缺口'),ui('请对照数据集、指标定义与实验设置后再判断结论是否冲突。'));
    const directions=[['提高、增加或改善',/提高|增加|提升|改善|increas|improv/i],['降低或下降',/降低|下降|减少|decreas|declin/i]];
    for(const [label,pattern] of directions){
      const refs=d.evidence.map((w,i)=>pattern.test(val(edit[w.id].metrics))?'['+(i+1)+']':'').filter(Boolean);
      if(refs.length)text.push(refs.join(' ')+' '+ui('结果原句含「'+label+'」类表述，需人工核对方向。'));
    }
    text.push(ui('## 来源'),...source);
    return text.join('\n\n');
  }

  function output(d,edits){
    const report=field('综述草稿',d.reportText,'area',64000);
    if(!d.reportText)suggest(report,()=>review(d,edits));
    report.input.rows=16;
    const regen=button('按修订字段重新生成',()=>{
      if(confirm(ui('将替换当前草稿，是否继续？')))suggest(report,()=>review(d,edits));
    });
    const corrections=()=>Object.fromEntries(d.evidence.map(w=>[w.id,Object.fromEntries(
      Object.entries(edits[w.id]).map(([k,v])=>[k,val(v)]).filter(([k,v])=>v!==(w.fields[k]||'')))]));
    const persist=button('保存字段修订',async()=>{
      const saved=await api(path+'/'+d.id,'POST',{action:'CORRECT',version:d.version,corrections:corrections()});
      d.version=saved.version;
      msg('字段修订已保存，草稿保持不变。');
    });
    const save=primary('保存到私人空间',async()=>{
      if(!val(report))throw Error('请填写报告');
      if(val(report).length>64000)throw Error('草稿超过 64000 字，请缩短后保存。');
      await api(path+'/'+d.id,'POST',{action:'SAVE',version:d.version,report:val(report),corrections:corrections()});
      await openProject();
      msg('报告已保存。');
    });
    const compare=button('写入论文比较',async()=>{
      const ids=d.evidence.map(w=>w.id);
      const editsFor=work=>{
        const values=Object.fromEntries(Object.entries(edits[work.id]).map(([k,v])=>[k==='contribution'?'annotation':k,val(v)]));
        return {...values,quote:work.quote||''};
      };
      await api('me/lab/compare','POST',{name:d.question.slice(0,100),dataset:d.dataset,revision:d.catalogRevision,
        ids,edits:Object.fromEntries(d.evidence.map(w=>[w.id,editsFor(w)]))});
      msg('比较表已存入工作台。');
    });
    const actions=row(persist,regen,save,button('下载 Markdown',()=>write('文献综述',val(report))));
    if(d.evidence.length>=2&&d.evidence.length<=10)actions.append(compare,link('打开比较表',url('account.html',{dataset:d.dataset})+'#compare','page-link'));
    return panel('综述与对照',muted('核对每篇提取字段后可重新生成草稿。修订与原始摘录分开保存。保存草稿时也会保存修订。'),report,actions);
  }
  let host;
  async function openProject(){
    const endpoint=path+'/'+encodeURIComponent(project);
    const d=await api(endpoint);
    nav(d.dataset);
    const progress=muted('');
    function show(s){progress.textContent=states[s.state]+' · '+s.nextItem+' / '+s.total+' 篇 · '+s.engine+' · 模型调用 '+s.modelCalls+' 次'+(s.callLimit?' / '+s.callLimit+' 次':'')+(s.callPriceFen?' · 已预留 '+s.modelCalls*s.callPriceFen+' / '+s.budgetFen+' 分':'')}
    show(d);
    let stopped=false;
    const controls=row();
    const actions=['QUEUED','RUNNING'];
    async function change(action){
      stopped=true;
      const current=await api(endpoint);
      await api(endpoint,'POST',{action,version:current.version});
      await openProject();
    }
    async function advance(all){
      for(const item of controls.querySelectorAll('[data-advance]'))item.disabled=true;
      let data=d;
      try {
        do {
          await api(endpoint,'POST',{action:'NEXT',version:data.version});
          if(stopped)return;
          data=await api(endpoint);
          show(data);
        }while(!stopped && all && data.state==='QUEUED');
      }finally{if(!stopped)await openProject()}
    }
    if(d.state==='QUEUED'){
      const one=button('研读下一篇',()=>advance(false));
      const run=primary('处理剩余篇目',()=>advance(true));
      one.dataset.advance=run.dataset.advance='1';
      controls.append(one,run);
    }
    if(actions.includes(d.state))controls.append(button('暂停',()=>change('PAUSE')));
    if(['PAUSED','FAILED'].includes(d.state)){
      controls.append(primary('继续任务',()=>change('CONTINUE')));
      if(d.mode!=='extract')controls.append(button('改用本地摘录',()=>change('LOCAL')));
    }
    if(!['DONE','CANCELLED'].includes(d.state))controls.append(button('取消任务',()=>{if(confirm(ui('取消后保留已处理的证据，任务不能继续。')))return change('CANCEL')}));
    controls.append(button('刷新进度',openProject),button('删除任务',async()=>{
      if(!confirm(ui('永久删除此任务的研读记录和报告？')))return;
      stopped=true;
      await api(endpoint,'DELETE');
      location.replace(url('study.html'));
    }));
    const info=panel(d.question,progress,raw(el('p',d.plan,'hub-copy')),controls);
    raw(info.firstElementChild);
    if(d.snapshotWarning)info.append(el('p',d.snapshotWarning,'hub-alert'));
    if(d.lastError)info.append(el('p',d.lastError,'hub-alert'));
    if(actions.includes(d.state))info.append(muted('处理时请保持页面打开。若离开后进度停在「正在研读」，可暂停并继续。'));
    const list=el('details');
    list.append(el('summary','核对纳排记录 · 目录 R'+d.catalogRevision));
    for(const w of d.papers)list.append(paper(w,d.dataset,d.snapshotWarning?w.revision:d.catalogRevision));
    for(const [id,reason] of Object.entries(d.excluded))list.append(row(muted('已排除 '+id),raw(muted(reason))));
    info.append(list,button('下载纳排记录',()=>{
      const manifest={question:d.question,plan:d.plan,dataset:d.dataset,revision:d.catalogRevision,
        selected:d.selected,excluded:d.excluded,engine:d.engine,modelCalls:d.modelCalls};
      PaperTools.save(new Blob([JSON.stringify(manifest,null,2)],{type:'application/json'}),ui('研读选集.json'));
    }));
    const items=d.papers.filter(w=>!w.unavailable);
    if(items.length)info.append(row(muted('导出可用题录与参考文献'),PaperTools.exportBar(items)));
    const edits={};
    host.replaceChildren(info,...d.evidence.map((work,n)=>evidence(d,work,n,edits)));
    if(['REVIEW','DONE'].includes(d.state))host.append(output(d,edits));
    const active=root.querySelector('[data-current]');
    if(active)active.replaceChildren(el('span',states[d.state]),' · ',raw(el('span',d.question)));
  }
  Hub.start(async()=>{
    const config=await api(path);
    const grid=el('div',null,'hub-grid'), side=el('aside',null,'hub-side');
    host=el('div',null,'hub-stack');
    side.append(link('新建研读',url('study.html'),'page-link'));
    for(const item of config.projects){
      const a=link('',url('study.html',{dataset:item.dataset,id:item.id}));
      a.append(el('span',states[item.state]),' · ',raw(el('span',item.question)));
      if(item.id===project){a.dataset.current='1';a.setAttribute('aria-current','page')}
      side.append(a,muted(when(item.updatedAt)));
    }
    root.replaceChildren(grid);
    grid.append(panel('我的研读',side),host);
    if(project)await openProject();
    else await plan(config,host);
  });
})();
