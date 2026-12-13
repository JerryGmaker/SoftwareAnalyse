import {node,button,field,form,controls,link,disclosure,params} from './ui.js';

const query=new URLSearchParams(location.search);
const options=Object.fromEntries(query);
const dataset=options.dataset==='demo'?'demo':'real';
const view=options.view || (options.id?'graph':'report');
const content=document.querySelector('#content');
const message=document.querySelector('#message');
const scope=document.querySelector('#scope');
const workTypes={PAPER:'论文',PATENT:'专利',PROJECT:'项目',AWARD:'获奖'};
const resources={CODE:'代码仓库',DATASET:'数据集',MODEL:'模型权重',SOFTWARE:'软件',PROTOCOL:'实验说明',SUPPLEMENT:'补充材料'};
const versions={PREPRINT:'预印本',MANUSCRIPT:'作者稿',PUBLISHED:'正式版',CORRECTION:'更正通知',RETRACTION:'撤稿通知'};
const relations={FUNDS:'资助论文',PRODUCES:'产生成果',SUPPORTS:'支撑获奖',RELATED:'关联成果'};
const kinds={...resources,...versions,...relations,INSTITUTION:'机构认领'};
const states={PENDING:'待审核',APPROVED:'已核验',REJECTED:'未通过',NEEDS_INFO:'待补件',REVOKED:'已撤销'};
const actions={SUBMIT:'提交',APPROVE:'核验通过',REQUEST_INFO:'要求补件',REJECT:'驳回',REVOKE:'撤销核验',APPEAL:'申诉',RESUBMIT:'补件'};
const access={UNKNOWN:'尚未核实',OPEN:'可访问',RESTRICTED:'需授权',OFFLINE:'已下线'};
const labels={graph:'成果图谱',report:'研究报表',desk:'申请与审核',requests:'全文请求',monitor:'运行监控'};
const date=value=>value?new Date(value).toLocaleDateString('zh-CN'):'未知';
const ui=text=>window.uiText?.(text)??text;
const raw=element=>{element.setAttribute('translate','no');return element};
const original=value=>raw(node('span',value));
// Mark bibliographic values so an exact match with a UI term cannot change a citation.
const verbatim=value=>({verbatim:value});
const exportCell=value=>value&&typeof value==='object'&&'verbatim' in value?clean(value.verbatim):ui(clean(value));
const generatedCitations=new WeakMap();
window.addEventListener('academic-languagechange',()=>{
  for(const cite of content.querySelectorAll('textarea[readonly]')){
    const render=generatedCitations.get(cite);
    if(render)cite.value=render();
  }
});
const clean=value=>String(value??'').trim();
const note=text=>node('p',text,'note');
const values=formData=>Object.fromEntries([...formData].map(([k,v])=>[k,clean(v)]));
const required=(label,key,opts={})=>field(label,key,{required:true,...opts});
const urlField=(label='证据链接',name='evidenceUrl')=>required(label,name,{type:'url',maxLength:2048});
const local=state=>'relations.html?'+params(state);
const detail=(id,v=options.revision,ds=dataset)=>'./?'+params({dataset:ds,revision:v,work:id});
const external=(text,url)=>{
  try {
    const value=new URL(url);
    if(!['http:','https:'].includes(value.protocol)||value.username||value.password) throw Error();
    const a=link(text,value.href);
    a.target='_blank';a.rel='noreferrer noopener';
    return a;
  } catch { return node('span',text); }
};
function panel(title,...children) {
  const box=node('section',null,'panel');
  if(title) box.append(node('h2',title));
  box.append(...children);
  return box;
}
function status() {
  const p=node('p',null,'response');p.setAttribute('role','status');return p;
}
function table(headers,rows) {
  const grid=node('table');
  const head=grid.createTHead().insertRow();
  headers.forEach(name=>head.append(node('th',name)));
  const body=grid.createTBody();
  for(const cells of rows) {
    const row=body.insertRow();
    cells.forEach((cell,i)=>{
      const td=row.insertCell();td.dataset.label=headers[i];
      td.append(cell instanceof Node?cell:clean(cell)||'—');
    });
  }
  return grid;
}
function exportButton(name,rows) {
  return button('导出 Excel',()=>{
    const content=typeof rows==='function'?rows():rows;
    window.PaperTools.save(window.PaperTools.workbook(content.map(row=>row.map(exportCell))),ui(name)+'.xlsx');
  });
}
function session() {
  try {return sessionStorage.getItem('academic-workspace-session');} catch {return null;}
}
async function api(path,body,signal) {
  const headers={Accept:'application/json'};
  const token=session();
  if(token) headers.Authorization='Bearer '+token;
  if(body) headers['Content-Type']='application/json';
  const res=await fetch('/api/research/'+path,{method:body?'POST':'GET',body:body?JSON.stringify(body):undefined,
    headers,signal,cache:'no-store',redirect:'error'});
  if(session()!==token) throw Error('登录状态已变更，请重新加载');
  const result=await res.json().catch(()=>null);
  if(!res.ok) throw Object.assign(Error(result?.message||'无法完成请求，请稍后重试'),{status:res.status});
  return result;
}
function loginHint() {
  return controls(note('请先登录，再返回此页。'),link('登录','account.html'));
}
function evidence(row) {
  return controls(external(row.source||'核验来源',row.evidenceUrl),
    note([row.identifier,row.position?'原清单第 '+row.position+' 条':'',row.evidence].filter(Boolean).join(' · ')));
}
function pager(page,more) {
  const bar=controls();
  if(page) bar.append(link('上一页',local({...options,page:page-1})));
  if(page||more) bar.append(note('第 '+(page+1)+' 页'));
  if(more) bar.append(link('下一页',local({...options,page:page+1})));
  return bar;
}

function proposal(data) {
  const box=panel('提交关联');
  box.id='submit';
  box.append(note('核验后公开名称、材料说明及来源，请勿填写个人联系方式、密钥或未获准公开的资料。'));
  if(!session()) {box.append(loginHint());return box;}
  const editions={...versions};
  if(data.work.lifecycleState!=='RETRACTED') delete editions.RETRACTION;
  const kind=required('类型','kind',{options:{
    ...resources,...(data.work.type==='PAPER'?editions:{}),...relations,...(dataset==='real'?{INSTITUTION:kinds.INSTITUTION}:{})
  }});
  const names=required('关联或资源名称','label',{maxLength:300});
  const fields=node('div',null,'fields');
  const feedback=status();
  function choose() {
    const type=kind.lastElementChild.value;
    fields.replaceChildren();
    const target=field('目标成果 ID','targetId',{required:Boolean(relations[type]),maxLength:36});
    if(resources[type]) fields.append(urlField('资源地址','resourceUrl'),required('版本或提交号','versionLabel',{maxLength:120}),
      required('许可或授权说明','licenseText',{maxLength:200}),required('访问状态','accessState',{options:access}));
    else if(versions[type]) fields.append(required('版本号','versionLabel',{maxLength:120}),required('版本日期','versionDate',{type:'date'}),
      target,field('外部版本链接','resourceUrl',{type:'url'}),note('目标 ID 和外部链接至少填写一项。起点为当前论文。'));
    else if(relations[type]) fields.append(target,note('当前成果为起点。从目标详情的网址复制 work 参数值，提交时请核对方向。'));
    else fields.append(required('认领机构编号','institutionId',{maxLength:80}));
  }
  kind.lastElementChild.addEventListener('change',choose);choose();
  box.append(note('当前成果 ID · '+data.work.id),form([kind,names,fields,urlField(),
    required('公开依据','evidence',{type:'textarea',maxLength:1500})],'提交核验',async (dataForm,operation)=>{
      await api('proposals',{...values(dataForm),workId:data.work.id,revision:data.revision});
      operation.reset();choose();feedback.replaceChildren('已提交。',link('跟踪进度',local({view:'desk'})));
    },feedback),feedback);
  return box;
}

function accessPane(data) {
  const box=panel('全文获取');
  if(data.work.lifecycleState!=='ACTIVE') box.append(note('该论文已撤回，仅保留题录和核验入口。'));
  else if(data.oaPdfUrl||data.oaLandingPage) box.append(external('打开开放全文',data.oaPdfUrl||data.oaLandingPage));
  else if(!data.verifiedAuthors.length) box.append(note('暂无可联系的认证作者。'));
  else if(!session()) box.append(loginHint());
  else {
    const authors=Object.fromEntries(data.verifiedAuthors.map(p=>[p.scholarId,p.name+' · '+p.scholarId]));
    const feedback=status();
    box.append(note('通过站内消息请求可分享的全文链接，双方无需交换邮箱。'),
      form([required('已认证作者','scholarId',{options:authors})],'请求全文',async fd=>{
        await api('requests',{scholarId:fd.get('scholarId'),workId:data.work.id});
        feedback.replaceChildren('已发送。',link('查看进度',local({view:'requests'})));
      },feedback),feedback);
  }
  if(data.publisherUrl) box.append(external('访问出版页',data.publisherUrl));
  return box;
}

function recordPane(data) {
  const box=panel('版本、资源与成果关系');
  box.append(link('反馈链接失效或资料错误','directory.html?'+params({view:'feedback',kind:'WORK',id:data.work.id,dataset})));
  box.append(note('仅列审核通过的记录。访问状态来自核验时的记录，不代表独立复现实验。'));
  if(!data.records.length) box.append(note('此目录版本暂无已核验关联。'));
  for(const row of data.records) {
    const card=node('article',null,'item');
    const heading=node('h3');
    heading.append(node('span',kinds[row.kind]),' · ',original(row.label));card.append(heading);
    const meta=[row.versionDate,row.versionLabel,row.licenseText,access[row.accessState],row.institutionName,'核验于 '+date(row.verifiedAt),row.publishedRevision!=null?'目录 R'+row.publishedRevision:''];
    card.append(note(meta.filter(Boolean).join(' · ')));
    const links=controls(external('查看依据',row.evidenceUrl));
    if(row.other) {
      const outgoing=row.workId===data.work.id;
      card.append(node('p',(outgoing?'指向 ':'来自 ')+row.other.title));
      const id=row.other.id;
      links.append(link(versions[row.kind]?(outgoing?'切换到该版本':'查看来源版本'):'查看关联成果',detail(id,data.revision)),
        link('展开关联图',local({dataset,revision:data.revision,id})));
    }
    if(row.resourceUrl&&row.accessState!=='OFFLINE') links.append(external(versions[row.kind]?'打开对应版本':'打开资源',row.resourceUrl));
    card.append(raw(node('p',row.evidence)),links);
    if(versions[row.kind]) {
      const cite=node('textarea');
      cite.readOnly=true;cite.setAttribute('aria-label','指定版本引文');
      const target=row.other?(row.workId===data.work.id?{...row.other,contributors:row.contributors}:data.work):null;
      const reference=target?window.PaperTools.citation(target,'gb'):row.label;
      const render=()=>[reference,ui(versions[row.kind]),row.versionLabel,row.versionDate,
        target?.doi?'https://doi.org/'+target.doi:(row.accessState!=='OFFLINE'&&row.resourceUrl)||row.evidenceUrl]
        .filter(Boolean).join(' ');
      generatedCitations.set(cite,render);cite.value=render();
      const response=status();
      const copy=button('复制版本引文',async()=>{
        try {await navigator.clipboard.writeText(cite.value);response.textContent='已复制。';}
        catch {cite.focus();cite.select();response.textContent='已选中引文，请手动复制。';}
      });
      card.append(disclosure('引用指定版本',controls(cite,copy,response)));
    }
    box.append(card);
  }
  return box;
}

const directions={all:'全部关联',out:'参考文献',in:'引用本文',other:'其他成果与资源'};
function edgesFor(data) {
  const id=data.work.id;
  const result=[];
  for(const row of data.references||[]) result.push({from:id,to:row.id,node:row,type:'out',label:'参考文献',row});
  for(const row of data.citing||[]) result.push({from:row.id,to:id,node:row,type:'in',label:'引用',row});
  for(const row of data.records) {
    const virtual={id:'resource-'+row.id,title:row.label,type:row.kind,year:Number(row.versionDate?.slice(0,4))||null,
      resource:true,url:row.accessState==='OFFLINE'?null:row.resourceUrl,version:row.versionLabel};
    const target=row.other||virtual;
    result.push({from:row.workId,to:row.targetId||target.id,node:target,type:'other',label:kinds[row.kind],row});
  }
  return result;
}
const svg=(tag,attrs={})=>{
  const el=document.createElementNS('http://www.w3.org/2000/svg',tag);
  for(const [name,value] of Object.entries(attrs)) el.setAttribute(name,value);
  return el;
};

function graphPane(data) {
  const box=panel('关系图谱');
  const tools=node('div',null,'fields');
  const direction=field('关系方向','direction',{options:directions});
  const from=field('起始年','start',{type:'number'}),to=field('截至年','end',{type:'number'});
  const person=field('贡献者','person',{options:{'':'全部贡献者'}});
  tools.append(direction,from,to,person);
  const stage=node('div',null,'stage');
  const info=node('div',null,'inspector');
  const tally=note('');
  const links=node('div',null,'related-table');
  const timeline=node('ol',null,'timeline');
  const shell=node('div',null,'graph-layout');shell.append(stage,info);
  const root=data.work;
  const cap=48;
  const evidenceRows=[];
  const nodes=new Map([[root.id,root]]);
  const loaded=new Set();
  const totals=new Map();
  const history=[];
  const seen=new Set();
  let zoom=1,selected=null,aborted,visible=[],shown=[],windowIndex=0;
  function updatePeople() {
    const select=person.lastElementChild,previous=select.value;
    const actors=new Map();
    for(const edge of evidenceRows) for(const a of edge.row.contributors||[]) {
      if(a.scholarId) actors.set(a.scholarId,a.name+' · '+a.scholarId);
    }
    select.replaceChildren(new Option('全部贡献者',''));
    for(const [id,label] of actors) select.add(new Option(label,id));
    if(actors.has(previous)) select.value=previous;
  }
  function add(batch) {
    loaded.add(batch.work.id+'|'+(batch.page||0));
    totals.set(batch.work.id,batch.citingTotal||0);
    const items=edgesFor(batch);
    for(const edge of items) {
      const key=[edge.from,edge.to,edge.type==='other'?edge.row.id:'CITES'].join('|');
      if(seen.has(key)||edge.from===edge.to) continue;
      seen.add(key);
      if(!nodes.has(edge.node.id)) nodes.set(edge.node.id,edge.node);
      evidenceRows.push(edge);
    }
    updatePeople();
  }
  add(data);
  function snapshot() {
    history.push({nodes:new Map(nodes),size:evidenceRows.length,loaded:new Set(loaded),seen:new Set(seen),windowIndex});
  }
  const restore=button('回退一层',()=>{
    if(!history.length) return;
    const prior=history.pop();
    evidenceRows.length=prior.size;
    for(const [a,b] of [[seen,prior.seen],[loaded,prior.loaded]]) {a.clear();for(const key of b) a.add(key);}
    nodes.clear();prior.nodes.forEach((v,k)=>nodes.set(k,v));
    updatePeople();
    aborted?.abort();windowIndex=prior.windowIndex;selected=null;draw();
  });
  const cancel=button('取消加载',()=>aborted?.abort());cancel.hidden=true;
  const pageStatus=status();
  async function expand(id,page=0) {
    if(loaded.has(id+'|'+page)) {pageStatus.textContent='该层已经展开。';return;}
    if(history.length>=20) {pageStatus.textContent='已展开 20 批，请回退或转为新中心继续。';return;}
    aborted?.abort();
    const task=new AbortController();aborted=task;cancel.hidden=false;
    pageStatus.textContent='正在加载关系…';
    try {
      const result=await api('works/'+encodeURIComponent(id)+'?'+params({dataset,revision:data.revision,page}),null,task.signal);
      if(task.signal.aborted) return;
      if(result.revision!==data.revision||result.work.id!==id||(result.dataset&&result.dataset!==dataset))
        throw Error('目录版本或成果编号不一致，请重新加载。');
      const before=evidenceRows.length;
      snapshot();add(result);
      if(evidenceRows.length>before) {windowIndex=Infinity;selected=evidenceRows.at(-1);}
      draw();pageStatus.textContent=evidenceRows.length>before?'已读取同一目录版本。':'已核验，没有更多关联。';
    } catch(e) {
      if(aborted===task) pageStatus.replaceChildren(task.signal.aborted?'已取消。':e.message,button('重试',()=>expand(id,page)));
    } finally {if(aborted===task) cancel.hidden=true;}
  }

  function inspect(edge) {
    selected=edge;
    const row=edge.row;
    info.replaceChildren(node('h3',edge.label),raw(node('p',nodes.get(edge.from).title+' → '+nodes.get(edge.to).title)),evidence(row));
    for(const id of new Set([edge.from,edge.to])) {
      const target=nodes.get(id);
      if(target.resource) {
        if(target.url) info.append(external('访问资源',target.url));
      } else if(id!==root.id) {
        let page=0;while(loaded.has(id+'|'+page)) page++;
        const tools=controls(link('打开详情',detail(id,data.revision)),link('转为中心',local({dataset,revision:data.revision,id})));
        if(!page||totals.get(id)>page*20) tools.append(button(page?'继续加载被引':'展开一层',()=>expand(id,page)));
        info.append(tools);
      }
    }
    for(const line of stage.querySelectorAll('[data-edge]')) line.classList.toggle('active',shown[Number(line.dataset.edge)]===edge);
  }

  function renderSvg(active,layer) {
    stage.replaceChildren();
    const columns=new Map();
    for(const id of active) {
      const level=layer.get(id);
      if(!columns.has(level)) columns.set(level,[]);
      columns.get(level).push(id);
    }
    const min=Math.min(...columns.keys()),max=Math.max(...columns.keys());
    const originX=130-min*254;
    const width=(max-min)*254+260,height=Math.max(300,...[...columns.values()].map(ids=>96*ids.length+36));
    const diagram=svg('svg',{viewBox:'0 0 '+width+' '+height,role:'group','aria-label':'选择关系边检查依据，选择成果节点打开详情'});
    diagram.style.width=width*zoom+'px';
    diagram.style.height=height*zoom+'px';
    const defs=svg('defs');
    const arrow=svg('marker',{id:'arrow',viewBox:'0 0 8 8',refX:7,refY:4,markerWidth:7,markerHeight:7,orient:'auto'});
    arrow.append(svg('path',{d:'M0 0 8 4 0 8Z',fill:'#aeb7ff'}));defs.append(arrow);diagram.append(defs);
    const plane=svg('g',{transform:'translate('+originX+' '+height/2+')'});
    diagram.append(plane);stage.append(diagram);
    const positions=new Map();
    for(const [level,ids] of columns) ids.forEach((id,i)=>positions.set(id,[level*254,(i-(ids.length-1)/2)*96]));
    requestAnimationFrame(()=>{
      if(!diagram.isConnected) return;
      const [x,y]=positions.get(shown.includes(selected)?selected.node.id:root.id)||[0,0];
      stage.scrollLeft=(originX+x/2)*zoom-stage.clientWidth/2;
      stage.scrollTop=(height/2+y)*zoom-stage.clientHeight/2;
    });
    shown.forEach((edge,index)=>{
      const [sx,sy]=positions.get(edge.from),[tx,ty]=positions.get(edge.to);
      const d=Math.hypot(tx-sx,ty-sy)||1;
      const x=tx-(tx-sx)/d*(edge.to===root.id?25:15),y=ty-(ty-sy)/d*(edge.to===root.id?25:15);
      const bend=sx===tx?64:shown.some(e=>e.to===edge.from&&e.from===edge.to)?25:10;
      const path='M'+sx+','+sy+' Q'+((sx+x)/2-(ty-sy)/d*bend)+','+((sy+y)/2+(tx-sx)/d*bend)+' '+x+','+y;
      const g=svg('g',{'data-edge':index,role:'button',tabindex:0,'aria-label':nodes.get(edge.from).title+' → '+nodes.get(edge.to).title+'，查看依据'});
      g.append(svg('path',{d:path,class:'wire','marker-end':'url(#arrow)'}),svg('path',{d:path,class:'hit'}));
      g.addEventListener('click',()=>inspect(edge));
      g.addEventListener('keydown',e=>{if(['Enter',' '].includes(e.key)){e.preventDefault();inspect(edge);}});
      plane.append(g);
    });
    for(const [id,[x,y]] of positions) {
      const work=nodes.get(id),center=id===root.id;
      const attrs=work.resource?{role:'button',tabindex:0}:{href:detail(id,data.revision)};
      const g=svg(work.resource?'g':'a',{...attrs,transform:'translate('+x+' '+y+')','aria-label':work.title,class:center?'core':'leaf'});
      const title=raw(svg('title'));title.textContent=work.title;
      const radius=center?21:11;
      const caption=raw(svg('text',{y:radius+21,'text-anchor':'middle'}));
      const count=13;
      caption.textContent=Array.from(work.title).slice(0,count).join('')+(work.title.length>count?'…':'');
      const meta=svg('text',{y:radius+41,'text-anchor':'middle',class:'node-meta'});
      meta.textContent=[workTypes[work.type]||kinds[work.type]||'论文',work.year||'缺年',
        work.version|| (work.contentRevision!=null?'R'+work.contentRevision:'')].filter(Boolean).join(' · ').slice(0,26);
      g.append(title,svg('circle',{r:radius+7,class:'orbit'}),svg('circle',{r:radius}),caption,meta);
      if(work.resource) {
        const choose=()=>inspect(shown.find(e=>e.to===id));
        g.addEventListener('click',choose);
        g.addEventListener('keydown',e=>{if(e.key==='Enter') choose();});
      }
      plane.append(g);
    }
  }

  function zoomBy(change) {
    zoom=change?Math.max(.65,Math.min(2,zoom+change)):1;
    draw();
  }
  const timeControls=controls();
  const back=button('上一年',()=>step(-1)),next=button('下一年',()=>step(1));
  function step(by) {
    const years=[...new Set([...nodes.values()].map(n=>n.year).filter(Boolean))].sort((a,b)=>a-b);
    if(!years.length) return;
    const current=Number(to.lastElementChild.value);
    const available=years.filter(y=>!current||(by>0?y>current:y<current));
    if(!available.length) return;
    to.lastElementChild.value=by>0?available[0]:available.at(-1);
    windowIndex=0;draw();
  }
  const clearTime=button('全部年份',()=>{from.lastElementChild.value=to.lastElementChild.value='';draw();});
  timeControls.append(back,next,clearTime);
  const loadMore=button('加载更多被引',()=>{
    let p=1;while(loaded.has(root.id+'|'+p)) p++;expand(root.id,p);
  });
  const prior=button('上一批节点',()=>{windowIndex--;selected=null;draw();});
  const following=button('下一批节点',()=>{windowIndex++;selected=null;draw();});

  // Retain a complete path to the center even when a large direct neighborhood spans several batches.
  function batches(edges) {
    const adjacent=new Map();
    for(const edge of edges) for(const id of [edge.from,edge.to]) {
      if(!adjacent.has(id)) adjacent.set(id,[]);
      adjacent.get(id).push(edge);
    }
    const layers=new Map([[root.id,0]]),parents=new Map(),queue=[root.id];
    for(const parent of queue) for(const edge of adjacent.get(parent)||[]) {
      const id=edge.from===parent?edge.to:edge.from;
      if(layers.has(id)) continue;
      const layer=layers.get(parent);
      layers.set(id,layer?layer+Math.sign(layer):edge.from===parent?1:-1);
      parents.set(id,{parent,edge});queue.push(id);
    }
    const empty=()=>({active:new Set([root.id]),links:new Set()});
    const windows=[empty()];
    for(const edge of edges) {
      if(!layers.has(edge.from)) continue;
      const path=new Set([edge]),nodes=new Set();
      for(let id of [edge.from,edge.to]) while(id!==root.id&&!nodes.has(id)) {
        nodes.add(id);const step=parents.get(id);path.add(step.edge);id=step.parent;
      }
      if(new Set([...windows.at(-1).active,...nodes]).size>cap) windows.push(empty());
      const frame=windows.at(-1);
      for(const id of nodes) frame.active.add(id);
      for(const item of path) frame.links.add(item);
    }
    windowIndex=Math.max(0,Math.min(windows.length-1,windowIndex));
    prior.hidden=following.hidden=windows.length===1;
    prior.disabled=windowIndex===0;following.disabled=windowIndex===windows.length-1;
    return {...windows[windowIndex],layers,total:windows.length};
  }

  // Walk citation edges in one direction only. A mixed or non-citation link cannot
  // be used as a missing step, even when it connects a node to the diagram.
  function citationPaths(reverse) {
    const paths=new Map([[root.id,[root.id]]]),queue=[root.id];
    for(const id of queue) for(const e of shown) {
      if(e.type==='other'||(reverse?e.to:e.from)!==id) continue;
      const next=reverse?e.from:e.to;
      if(paths.has(next)) continue;
      paths.set(next,reverse?[next,...paths.get(id)]:[...paths.get(id),next]);
      queue.push(next);
    }
    paths.delete(root.id);
    return paths;
  }
  function draw() {
    const dir=direction.lastElementChild.value,start=Number(from.lastElementChild.value),end=Number(to.lastElementChild.value);
    const who=person.lastElementChild.value;
    visible=evidenceRows.filter(edge=>{
      if(dir!=='all'&&dir!==edge.type) return false;
      const row=edge.node;
      if((start||end)&&(!row.year||row.year<start||end&&row.year>end)) return false;
      return !who || (edge.row.contributors||[]).some(a=>a.scholarId===who);
    });
    const frame=batches(visible);
    const active=frame.active;shown=[...frame.links];
    restore.disabled=!history.length;
    loadMore.hidden=!(data.citingTotal>[...loaded].filter(k=>k.startsWith(root.id+'|')).length*20);
    tally.textContent='第 '+(windowIndex+1)+' / '+frame.total+' 批 · '+active.size+' / '+cap+' 个节点 · '+shown.length+' 条关系'+
      (visible.length>shown.length?' · 另有 '+(visible.length-shown.length)+' 条在其他批次或与中心断开':'')+
      (start||end?' · 未知年份不计入':'');
    renderSvg(active,frame.layers);
    if(!shown.length) info.replaceChildren(note('当前条件下没有已核验关系。孤立节点不代表现实中没有引用或成果关联。'));
    else inspect(shown.includes(selected)?selected:shown[0]);
    const headers=['起点','关系','终点','关联成果年份','依据'];
    const references=shown.map(e=>[verbatim(nodes.get(e.from).title),e.label,verbatim(nodes.get(e.to).title),e.node.year,
      verbatim([e.row.source,e.row.identifier,e.row.evidence,e.row.evidenceUrl].filter(Boolean).join(' · '))]);
    const works=[...active].map(id=>nodes.get(id)).sort((a,b)=>(a.year||9999)-(b.year||9999));
    const paths=[...citationPaths(false).values(),...citationPaths(true).values()];
    timeline.replaceChildren(...works.map(work=>{
      const li=node('li');
      li.append(node('strong',work.year||'未知'),work.resource?original(work.title):raw(link(work.title,detail(work.id,data.revision))));
      if(work.id===root.id) li.append(note('中心成果'));
      else for(const path of paths.filter(p=>p[0]===work.id||p.at(-1)===work.id)) {
        const route=note('已知引用路径 ');
        path.forEach((id,i)=>{
          if(i) route.append(' → ');
          route.append(raw(link(nodes.get(id).title,detail(id,data.revision))));
        });
        li.append(route);
      }
      return li;
    }));
    links.replaceChildren(exportButton('关系证据-R'+data.revision,[
      ['中心成果',root.id,verbatim(root.title),'目录版本',data.revision,'数据集',dataset],
      ['当前图谱批次',windowIndex+1,'总批次',frame.total,'方向',directions[dir],'年份',start||'不限',end||'不限','贡献者',who||'不限'],
      ...(root.type==='PAPER' ? [
        ['参考清单状态',data.referencesState,'已收录条目',data.referencesState==='UNKNOWN'?'未知':data.referenceEntries,
          '来源清单总数',data.referenceTotal??'未知','站内匹配',data.referencesState==='UNKNOWN'?'未知':data.references.length],
        ['站内被引',data.matchable?data.citingTotal:'无法匹配','外部被引',data.citationCount??'未知','计数来源',data.citationSource||'未知'],
        ['参考清单来源',data.referencesSource,data.referencesEvidenceUrl,'核验时间',date(data.referencesCheckedAt)]
      ]:[]),
      ['目录版本','数据集','起点 ID','终点 ID',...headers,'原清单序号'],
      ...references.map((cells,i)=>[data.revision,dataset,shown[i].from,shown[i].to,...cells,shown[i].row.position]),
      ['当前批次最短引用路径','关系数'],...paths.map(path=>[path.join(' → '),path.length-1])
    ]),table(headers,shown.map(edge=>[original(nodes.get(edge.from).title),button(edge.label,()=>{
      inspect(edge);info.scrollIntoView({block:'center'});
    }),edge.node.resource?original(edge.node.title):raw(link(nodes.get(edge.to).title,detail(edge.to,data.revision))),edge.node.year||'未知',evidence(edge.row)])));
  }
  tools.addEventListener('change',()=>{windowIndex=0;selected=null;draw();});
  const chartActions=controls(button('放大',()=>zoomBy(.25)),button('缩小',()=>zoomBy(-.25)),button('还原',()=>zoomBy(0)),
    restore,prior,following,loadMore,cancel);
  const datasetTable=disclosure('关系数据与证据导出',links);
  box.append(note('箭头由引用方指向被引用方，成果关系按审核方向展示。选择边查看证据，选择节点打开详情。引用不代表因果。年份与贡献者筛选针对展开的关联成果，中心始终保留，未登记贡献者的资源不参与人员筛选。'),
    tools,chartActions,tally,pageStatus,shell,datasetTable,disclosure('时间轴与逐年回看',controls(timeControls,
      note('按当前批次的引用证据列出与中心之间每个方向的一条最短路径。箭头从引用方指向被引用方。'),timeline)));
  draw();
  return box;
}

function showWork(data) {
  const {work}=data;
  const top=panel(null,controls(link('返回成果',detail(work.id,data.revision)),
    link('最新目录',local({id:work.id,dataset})),link('提交关联','#submit')));
  top.append(raw(node('h2',work.title)),note([workTypes[work.type],work.year||'年份未知','题录 R'+work.contentRevision,
    work.lifecycleState==='RETRACTED'?'已撤回':''].filter(Boolean).join(' · ')));
  if(work.type==='PAPER') {
    const state={UNKNOWN:'参考清单未知',KNOWN_EMPTY:'参考清单已知为空',PARTIAL:'参考清单不完整',AVAILABLE:'已有参考清单'};
    const stats=node('div',null,'numbers');
    for(const [title,value] of [
      [state[data.referencesState]||'参考清单未知',data.referencesState==='UNKNOWN'?'—':data.referenceEntries+(data.referenceTotal!=null?' / '+data.referenceTotal:'')],
      ['匹配站内参考文献',data.referencesState==='UNKNOWN'?'—':data.references.length],['站内被引论文',data.matchable?data.citingTotal:'无法匹配'],
      [data.citationSource||'来源被引次数',data.citationCount??'未知']]) {
      const item=node('div');item.append(note(title),node('strong',value));stats.append(item);
    }
    top.append(stats,note('站内按同版 DOI 或 OpenAlex 标识去重。被引每次加载 20 篇，与来源计数不可相加。'),
      note('参考清单核验于 '+date(data.referencesCheckedAt)+' · 来源被引核验于 '+date(data.citationCheckedAt)));
    if(data.referencesEvidenceUrl) top.append(external(data.referencesSource||'参考清单来源',data.referencesEvidenceUrl));
    if(data.unmatched.length) top.append(disclosure('未匹配站内成果的参考条目（'+data.unmatched.length+'）',
      table(['序号','标识或著录'],data.unmatched.map(row=>[row.position,original(row.identifier||row.title||row.citation||'—')]))));
  }
  if(work.type==='PROJECT') top.append(link('查看项目成果报告',local({view:'report',dataset,project:work.id,revision:data.revision})));
  content.append(top,graphPane(data),recordPane(data));
  if(work.type==='PAPER') content.append(accessPane(data));
  content.append(proposal(data));
  if(location.hash==='#submit') document.getElementById('submit').scrollIntoView({block:'start'});
}

async function desk() {
  if(!session()) {content.append(loginHint());return;}
  const page=Number(options.page)||0;
  const data=await api('desk?'+params({page,state:options.state}));
  const filter=field('状态','state',{options:{'':'全部',...states},value:options.state||''});
  filter.lastElementChild.onchange=()=>location.assign(local({view:'desk',state:filter.lastElementChild.value}));
  const checks=[];
  const box=panel('我的申请与待审关联',controls(filter,link('刷新','relations.html?view=desk')));
  const feedback=status();
  const review=required('处理操作','action',{options:actionsWithoutSubmit()});
  function actionsWithoutSubmit() {
    return Object.fromEntries(Object.entries(actions).filter(([key])=>key!=='SUBMIT'));
  }
  function sync() {
    const available=checks.filter(({check})=>check.checked);
    const choices=Object.keys(actionsWithoutSubmit()).filter(key=>available.every(({allowed})=>allowed.includes(key)));
    review.lastElementChild.replaceChildren(...choices.map(k=>new Option(actions[k],k)));
    if(!choices.length) feedback.textContent='请选择同一状态和权限的记录。';
    else feedback.textContent='已选择 '+available.length+' 项。';
  }
  for(const row of data.items) {
    const item=node('article',null,'item');
    const allowed=row.mine?({REJECTED:['APPEAL'],NEEDS_INFO:['RESUBMIT']}[row.state]||[]):
      ({PENDING:['APPROVE','REQUEST_INFO','REJECT'],APPROVED:['REVOKE']}[row.state]||[]);
    const check=node('input');check.type='checkbox';check.disabled=!allowed.length;
    check.addEventListener('change',sync);
    checks.push({row,check,allowed});
    const title=node('label',null,'row-select');title.append(check,node('span',states[row.state]+' · '+kinds[row.kind]),' · ',original(row.label));
    item.append(title,note((row.mine?'我提交的':'授权审核')+' · 修订 '+row.version+' · 题录 R'+row.submittedRevision),
      controls(raw(link(row.title,detail(row.workId,null,row.simulated?'demo':'real')))));
    if(row.targetId) item.append(link('→ '+row.targetTitle,detail(row.targetId,null,row.simulated?'demo':'real')));
    if(row.resourceUrl) item.append(external('检查关联地址',row.resourceUrl));
    item.append(note([row.institutionName,row.versionDate,row.versionLabel,row.licenseText,access[row.accessState]].filter(Boolean).join(' · ')),
      evidence(row),disclosure('审核记录',table(['修订','操作者','操作','说明','目录','来源'],
        row.history.map(h=>[h.version,original(h.actor||'—'),actions[h.action],original(h.reason||'—'),'R'+h.revision,external('证据',h.evidenceUrl)]))));
    box.append(item);
  }
  if(data.items.length) box.append(form([review,required('处理说明或补件内容','reason',{type:'textarea',maxLength:1500}),urlField()],
    '处理所选记录',async fd=>{
      const items=checks.filter(c=>c.check.checked).map(({row})=>({id:row.id,version:row.version,...values(fd)}));
      if(!items.length) throw Error('请先勾选关联记录。');
      if(!confirm(ui('确认对 '+items.length+' 条记录执行“'+actions[fd.get('action')]+'”？核验和撤销将变更公开目录。'))) return;
      const result=await api('reviews',{items});
      feedback.replaceChildren(table(['申请','处理结果'],result.items.map(r=>[
        checks.find(c=>c.row.id===r.id).row.label,r.error||states[r.state]])),link('刷新列表',location.href));
    },feedback),feedback);
  else box.append(note('此状态下没有可处理的记录。'));
  box.append(pager(page,data.more));content.append(box);
  if(data.admin) {
    box.prepend(controls(link('运行监控',local({view:'monitor'}))));
    const unitStatus=status(),grantStatus=status();
    const structure=form([required('已有机构编号','id'),field('上级机构编号','parent'),required('组织类别','kind',{
      options:{SCHOOL:'学校',COLLEGE:'学院',LAB:'实验室'}}),urlField()],'发布层级',async fd=>{
      const result=await api('units',{...values(fd),revision:data.revision});
      unitStatus.replaceChildren('已发布 R'+result.revision+'。',link('刷新目录',location.href));
    },unitStatus);
    const grant=form([required('授权机构编号','institution'),required('用户名','username'),required('授权修订号，首次为 0','version',{type:'number',value:0}),
      required('权限','enabled',{options:{true:'授予机构认领审核',false:'收回授权'}}),required('理由','reason')],
      '更新权限',async fd=>{
        const result=await api('stewards',{...values(fd),version:Number(fd.get('version')),enabled:fd.get('enabled')==='true'});
        grantStatus.textContent='操作成功，授权修订号为 '+result.version+'。';
      },grantStatus);
    content.append(panel('机构管理',note('使用机构目录中的规范编号。仅授权处理指定机构的认领，不能核验本人申请。'),
      link('机构目录','directory.html?view=institutions'),structure,unitStatus,grant,grantStatus));
  }
}

async function requests() {
  if(!session()) {content.append(loginHint());return;}
  const page=Number(options.page)||0;
  const data=await api('requests?page='+page);
  const box=panel('全文请求',note('仅分享有权公开的 HTTPS 链接。不会向对方展示邮箱。'));
  const outcomes={SHARED:'已回应',CLOSED:'已关闭',BLOCKED:'已关闭',OPEN:'待处理',DECLINED:'已拒绝'};
  for(const row of data.items) {
    const item=node('article',null,'item');
    item.append(note((row.incoming?'收到的请求':'我的请求')+' · '+date(row.createdAt)+' · '+outcomes[row.state]),
      raw(link(row.title,detail(row.workId,null,row.simulated?'demo':'real'))));
    if(row.responseUrl) item.append(external('查看授权链接',row.responseUrl));
    if(row.state==='OPEN') {
      const response=status();
      const fields=[required('操作','action',{options:row.incoming?{SHARE:'回应',DECLINE:'拒绝',BLOCK:'屏蔽该请求者',CLOSE:'关闭'}:{CLOSE:'撤回请求'}})];
      if(row.incoming) fields.push(field('授权链接（回应时必填）','url',{type:'url'}));
      item.append(form(fields,'确认',async fd=>{
        if(fd.get('action')==='BLOCK'&&!confirm(ui('确认屏蔽这位请求者后续的全文请求？'))) return;
        await api('requests/'+row.id,{...values(fd),version:row.version});
        location.reload();
      },response),response);
    }
    box.append(item);
  }
  if(!data.items.length) box.append(note('暂无全文请求。'));
  box.append(pager(page,data.more));content.append(box);
}

function nameKey(term) {
  return term.normalize('NFKC').toLowerCase().trim().replace(/\s+/g,' ');
}
function rank(items,keys) {
  const groups=new Map();
  for(const item of items) for(const key of new Set(keys(item))) {
    if(!key) continue;
    if(!groups.has(key)) groups.set(key,[]);
    groups.get(key).push(item);
  }
  return [...groups.entries()].sort(([a,x],[b,y])=>y.length-x.length||String(a).localeCompare(String(b),'zh-CN'));
}
function pagedDisclosure(title,headers,records,render) {
  const body=node('div');
  const box=disclosure(title+' · '+records.length+' 项',body);
  function show(offset=0) {
    const nav=controls(note('第 '+(offset+1)+' 至 '+Math.min(offset+50,records.length)+' 项'));
    if(offset>0) nav.append(button('上一页',()=>show(offset-50)));
    if(offset+50<records.length) nav.append(button('下一页',()=>show(offset+50)));
    body.replaceChildren(nav,table(headers,records.slice(offset,offset+50).map(render)));
  }
  box.addEventListener('toggle',()=>{if(box.open&&!body.childElementCount) show();});
  return box;
}

function bars(title,groups,open,caption) {
  const box=panel(title);
  if(caption) box.append(note(caption));
  const peak=groups.reduce((max,[,items])=>Math.max(max,items.length),1);
  for(const [key,items] of groups.slice(0,10)) {
    const row=button('',()=>open(key,items));row.className='bar';
    const fill=node('i');fill.style.setProperty('--pct',(100*items.length/peak)+'%');
    row.append(node('span',key),fill,node('b',items.length));
    box.append(row);
  }
  if(groups.length) box.append(pagedDisclosure('查看完整数据',['项目','成果数'],groups,
    ([key,items])=>[button(key,()=>open(key,items)),items.length]));
  else box.append(note('当前范围内没有可统计的数据。'));
  return box;
}

// Schematic country anchors, not geocoded institution addresses. Unmapped names remain in the table.
const positions=[
    ['中国|china|cn|chn',104,35],['美国|united states|us|usa',-99,38],['加拿大|canada|ca',-105,56],
    ['英国|united kingdom|gb|uk',-4,55],['法国|france|fr',2,46],['德国|germany|de',11,51],
    ['意大利|italy|it',12,42],['印度|india|in',78,22],['日本|japan|jp',138,37],
    ['韩国|south korea|kr',127,36],['澳大利亚|australia|au',134,-25],['巴西|brazil|br',-53,-10],
    ['南非|south africa|za',25,-29],['新加坡|singapore|sg',104,1],['俄罗斯|russia|ru',95,61],
    ['西班牙|spain|es',-3,40],['瑞典|sweden|se',15,62],['瑞士|switzerland|ch',8,47],
    ['荷兰|netherlands|nl',5,52],['墨西哥|mexico|mx',-102,23],['新西兰|new zealand|nz',172,-41]
];
function regionName(value) {
  if(!value) return '未知';
  return positions.find(([key])=>key.split('|').includes(nameKey(value)))?.[0].split('|')[0]||value;
}
function geography(groups,open) {
  const box=panel('署名机构地域分布',note('按机构登记来源统计。合并可识别的中英文地区名、代码，同一成果在每个地区各计一次。缺少可核实出处时单列未知。'));
  const map=svg('svg',{class:'geography',viewBox:'0 0 720 360',role:'group','aria-label':'地域示意图，按登记国家或地区粗略定位'});
  const data=table(['登记地区','作品数','位置'],groups.map(([country,items])=>{
    const pos=positions.find(([key])=>key.split('|').includes(nameKey(country)));
    if(pos) {
      const mark=svg('g',{transform:'translate('+(360+pos[1]*2)+' '+(180-pos[2]*2)+')',
        role:'button',tabindex:0,'aria-label':country+' '+items.length+' 项'});
      const label=svg('text',{x:0,y:-18,'text-anchor':'middle'});label.textContent=country;
      mark.append(svg('circle',{r:Math.max(6,20*Math.sqrt(items.length/groups[0][1].length))}),label);
      mark.addEventListener('click',()=>open(country,items));
      mark.addEventListener('keydown',e=>{if(e.key==='Enter') open(country,items);});
      map.append(mark);
    }
    return [button(country,()=>open(country,items)),items.length,pos?'示意位置':'无坐标'];
  }));
  const graphic=node('div');
  if(map.childElementCount) {
    for(const [path] of [
      ['M23 56 90 34 141 25 195 40 240 86 194 108 162 152 126 128 106 92 54 68Z'],
      ['M155 150 198 154 238 196 284 206 217 273 217 296 194 292 180 230 158 208Z'],
      ['M315 89 365 48 422 44 505 28 590 36 672 30 709 61 670 94 620 108 573 160 550 143 509 166 464 125 422 115 358 104Z'],
      ['M317 111 392 113 440 165 456 171 413 207 387 250 366 237 343 181 309 167Z'],
      ['M584 221 626 201 673 223 661 262 604 256 581 243Z']
    ]) map.prepend(svg('path',{d:path}));
    graphic.append(map,note('仅作示意，不代表实际地址或行政边界。未配置示意坐标的地区仍列入表格。'));
  } else graphic.append(note('没有具备可核验位置的地区，请查看表格。'));
  const toggle=button('查看示意图',()=>{
    graphic.hidden=!graphic.hidden;data.hidden=!graphic.hidden;
    toggle.textContent=graphic.hidden?'查看示意图':'查看表格';
  });
  graphic.hidden=true;
  box.append(toggle,graphic,data);
  return box;
}

async function readReport(active) {
  const seen=new Set();
  let data,batch=0;
  while(true) {
    const cancel=new AbortController();
    const progress=data?'已读取 '+seen.size+' / '+data.total+' 项，继续读取…':'正在按目录版本读取成果…';
    message.replaceChildren(progress,button('取消',()=>cancel.abort()));
    const request=new URLSearchParams(active);
    if(batch) request.set('reportBatch',batch);
    let next;
    try {
      next=await api('report?'+request,null,cancel.signal);
      cancel.signal.throwIfAborted();
    } catch(error) {
      if(error.status&&error.status<500&&error.status!==429) throw error;
      await new Promise(resolve=>message.replaceChildren(
        cancel.signal.aborted?'已取消。':error.message,' 已保留 '+seen.size+' 项。',button('重试本批',()=>resolve())));
      continue;
    }
    if(next.dataset!==dataset||next.reportBatch!==batch||(active.has('revision')&&Number(active.get('revision'))!==next.revision)
      ||(data&&(data.total!==next.total||data.basis!==next.basis||data.limit!==next.limit))
      ||(next.truncated&&next.items.length!==next.limit)) throw Error('统计范围或目录版本有变化，请重新加载整份报表。');
    for(const item of next.items) {
      if(!item.id||seen.has(item.id)) throw Error('各批次的成果编号不一致，请重新加载整份报表。');
      seen.add(item.id);
    }
    if(!data) {
      data=next;
      active.set('revision',data.revision);
      history.replaceState(null,'','relations.html?view=report&'+active);
    } else {
      data.items.push(...next.items);
      for(const [key,profile] of Object.entries(next.institutions)) data.institutions[key]=profile;
    }
    if(!next.truncated) {
      if(seen.size!==data.total) throw Error('已加载明细与总量不符，请重新加载整份报表。');
      data.truncated=false;
      return data;
    }
    batch++;
  }
}

async function report() {
  const active=new URLSearchParams(query);
  for(const key of ['view','id','page','size','complete','keyword','threshold','reportBatch','batchSize']) active.delete(key);
  active.set('dataset',dataset);
  const feedback=status();
  const filters=[
    field('检索词','q',{value:options.q}),field('机构与下级编号','unit',{value:options.unit}),
    field('统计口径','basis',{options:{signature:'历史署名',current:'现任人员',claim:'核验认领'},value:options.basis||'signature'}),
    field('起始年','from',{type:'number',value:options.from}),field('截至年','to',{type:'number',value:options.to}),
    field('成果类型','type',{options:{'':'全部',...workTypes},value:options.type||''}),
    field('研究领域','field',{value:options.field}),field('项目成果 ID','project',{value:options.project}),
    field('目录','dataset',{options:{real:'真实数据',demo:'演示样本'},value:dataset})
  ];
  const operation=form(filters,'更新报表',fd=>{
    const next=new URLSearchParams(active);
    for(const [key,value] of fd) {
      if(active.getAll(key).length>1&&options[key]===value) continue;
      if(clean(value)) next.set(key,clean(value));else next.delete(key);
    }
    if(next.get('dataset')!==dataset) next.delete('revision');
    location.assign('relations.html?view=report&'+next);
  },feedback);
  const latest=new URLSearchParams(active);latest.delete('revision');
  content.append(panel('报告范围',operation,feedback,controls(link('最新目录','relations.html?view=report&'+latest),
    link('重置',local({dataset,view:'report'})),link('选择机构','directory.html?view=institutions'))));
  const data=await readReport(active);
  message.replaceChildren();
  const items=data.items;
  const basis={signature:'历史署名',current:'现任人员',claim:'核验认领'}[data.basis];
  const scopeText=(dataset==='demo'?'演示样本':'真实成果')+' · R'+data.revision+' · '+items.length+' 项';
  scope.textContent=scopeText;
  const selected=data.unit?.name||data.project?.title||'全部机构';
  const rules=selected+' · '+(options.from||'不限')+' 至 '+(options.to||'不限')+' · '+(data.unit?basis:'按成果')+
    ' · 按独立成果 ID 去重，院系与地区不可直接相加。'+(data.basis==='current'?'人员归属取查询时的当前登记。':'');
  const overview=panel(selected+' · 产出与合作',note(scopeText),note(rules));
  overview.append(note('检索条件 · '+[...active].map(([k,v])=>k+'='+v).join('，')));
  if(data.unit) {
    const orgs=data.tree.filter(u=>data.unitIds.includes(u.id));
    overview.append(controls(link('机构别名与来源','directory.html?'+params({view:'institution',dataset:'real',id:data.unit.id,revision:data.revision})),
      link('现任成员与研究方向','directory.html?'+params({view:'scholars',dataset:'real',institution:data.unit.id,
        revision:data.revision,field:options.field}))));
    if(orgs.length) overview.append(disclosure('组织层级',table(['机构','类别','上级编号','来源'],orgs.map(u=>[
      link(u.name,local({...options,unit:u.id,revision:data.revision})),{SCHOOL:'学校',COLLEGE:'学院',LAB:'实验室'}[u.unitKind],u.parentId,
      external('核验来源',u.evidenceUrl)]))));
  }
  content.append(overview);
  if(!items.length) {overview.append(note('该口径暂无公开成果。请检查目录版本、机构编号和年份。'));return;}
  const counts=rank(items,w=>[workTypes[w.type]]);
  const strip=node('div',null,'numbers');
  for(const [label,rows] of counts) {const metric=node('div');metric.append(note(label),node('strong',rows.length));strip.append(metric);}
  overview.append(strip);
  const detailBox=panel('明细复核');
  const institution=id=>data.institutions[id]||{name:id};
  const orgNames=w=>w.institutions.map(id=>institution(id).name);
  const regionNames=w=>w.institutions.length?w.institutions.map(id=>regionName(institution(id).country)):['未知'];
  const authors=w=>w.authors.map(a=>a.name+(a.scholarId?'（'+a.scholarId+'）':'')).join('、');
  const rows=(subset,print=false)=>table(['成果名称','出版年','类型','署名机构','状态'],subset.map(w=>[
    print?original(w.title+' · '+w.id+' · '+ui('题录 R'+w.contentRevision)):raw(link(w.title,detail(w.id,data.revision))),w.year||'未知',workTypes[w.type],orgNames(w).join('、')||'未知',w.lifecycleState==='RETRACTED'?'已撤回':'在录'
  ]));
  let subset=items,chosen='全部成果',page=0;
  function show() {
    const buttons=controls(button('查看全部',()=>open('全部成果',items)));
    if(page>0) buttons.append(button('上一页',()=>{page--;show();}));
    if((page+1)*20<subset.length) buttons.append(button('下一页',()=>{page++;show();}));
    detailBox.replaceChildren(node('h2',chosen+' · '+subset.length+' 项'),buttons,rows(subset.slice(page*20,page*20+20)));
  }
  function open(group,workList) {
    subset=workList;chosen=String(group);page=0;show();detailBox.scrollIntoView({block:'start'});
  }
  const panels=node('div',null,'panels');
  if(data.unit) {
    const nameById=new Map();
    for(const w of items) for(const a of w.authors) if(a.scholarId) nameById.set(a.scholarId,a.name);
    const contributors=w=>[...new Set(w.authors.map(a=>a.scholarId).filter(Boolean))].sort();
    const people=rank(items,contributors);
    const teams=rank(items,w=>{
      const ids=contributors(w);
      return ids.length>1?[JSON.stringify(ids)]:[];
    });
    const member=id=>nameById.get(id)+' · '+id;
    const examples=counts.map(([,works])=>works.find(w=>w.lifecycleState==='ACTIVE')).filter(Boolean);
    if(examples.length) overview.append(disclosure('代表成果 · 各类最新在录记录',panel(null,
      note('在本次筛选范围内，每类取年份最新的在录成果一项。同年按成果编号选择，缺年排在最后。'),
      rows(examples),button('复核与导出这组成果',()=>open('代表成果 · 各类最新在录记录',examples)))));
    overview.append(controls(link('本级机构署名共著网络','directory.html?'+params({view:'network',dataset,revision:data.revision,
      institution:data.unit.id,from:options.from,to:options.to,field:options.field}))));
    panels.append(bars('署名成员',people.map(([id,works])=>[member(id),works]),open,
      '按独立学者编号统计，包含合作方。可在目录查看现任成员。'),
      bars('共同署名组合',teams.map(([ids,works])=>[JSON.parse(ids).map(member).join('、'),works]),open,
        '按相同的已识别学者组合汇总，未识别签名跳过。组合不代表正式团队。'));
  }
  const yearly=rank(items,w=>[w.year||'未知']).sort(([a],[b])=>(Number(a)||9999)-(Number(b)||9999));
  const month=w=>w.datePrecision!=='YEAR'&&/^\d{4}-(0[1-9]|1[0-2])(?:-|$)/.test(w.dateValue)?w.dateValue.slice(0,7):'月份未知';
  const monthly=rank(items,w=>[month(w)]).sort(([a],[b])=>a.localeCompare(b,'zh-CN'));
  const fields=rank(items,w=>w.fields.length?w.fields:['未分类']);
  const orgs=rank(items,w=>w.institutions);
  const collaborators=rank(items,w=>{
    if(!data.unitIds) return w.institutions.length>1?w.institutions:[];
    if(!w.institutions.some(id=>data.unitIds.includes(id))) return [];
    return w.institutions.filter(id=>!data.unitIds.includes(id));
  });
  const idsWithNames=groups=>groups.map(([id,rows])=>[institution(id).name+' · '+id,rows]);
  panels.append(bars('年度产出',yearly,open,'每年按独立成果计数，选择条目查看明细。'),
    bars('月度产出',monthly,open,'仅按原始日期的有效月份统计，未注明月的成果单列。'),
    bars('领域分布',fields,open,'同一成果可涉及多个研究方向。'),
    bars('署名机构',idsWithNames(orgs),open),bars('合作机构',idsWithNames(collaborators),open,'仅计算实际署名，按共同成果去重。'));
  const timeline=table(['年份','成果数量','多机构署名','论文数'],yearly.map(([year,rows])=>[
    year,rows.length,rows.filter(w=>w.institutions.length>1).length,rows.filter(w=>w.type==='PAPER').length]));
  overview.append(disclosure('年度合作与论文数量',timeline));
  const aliases=new Map(),keywords=new Map();
  for(const work of items) {
    const terms=new Set();
    for(const original of work.keywords) {
      const key=nameKey(original);terms.add(key);
      if(!aliases.has(key)) aliases.set(key,new Set());
      aliases.get(key).add(original);
    }
    keywords.set(work.id,[...terms].sort());
  }
  const termGroups=rank(items,w=>keywords.get(w.id));
  function pairs(min) {
    // A pair cannot occur more often than either of its terms. Exclude sparse terms before creating pairs.
    const eligible=new Set(termGroups.filter(([,works])=>works.length>=min).map(([key])=>key));
    const groups=rank(items,w=>{
    const words=keywords.get(w.id).filter(key=>eligible.has(key)),result=[];
    for(let i=0;i<words.length;i++) for(let j=i+1;j<words.length;j++) result.push(words[i]+' × '+words[j]);
    return result;
    });
    return groups.filter(([,members])=>members.length>=min);
  }
  const threshold=field('最少共同出现次数','threshold',{type:'number',value:2});
  threshold.lastElementChild.min=1;
  const cooccurrence=node('div',null,'panels');
  function countPairs() {
    const min=Math.max(1,Math.ceil(Number(threshold.lastElementChild.value)||1));
    threshold.lastElementChild.value=min;
    cooccurrence.replaceChildren(bars('关键词热度',termGroups,open),
      bars('关键词共现',pairs(min),open,'同一成果同一词对只计一次，最低 '+min+' 项。'));
  }
  threshold.addEventListener('change',countPairs);countPairs();
  const termBox=panel('关键词口径',note(items.filter(w=>w.keywords.length).length+' / '+items.length+
    ' 项提供关键词。每项最多读取 30 个原词，统一全半角、大小写与空白，不用标题推测缺失关键词。'),threshold,
    pagedDisclosure('规范词和原词',['规范词','原词'],[...aliases],([k,v])=>[k,[...v].join('、')]));
  const groups=rank(items,regionNames);
  const regions=geography(groups,open);
  regions.append(disclosure('地域数据来源',table(['机构','地区','来源'],Object.values(data.institutions).map(org=>[
    org.name,org.country||'未知',org.country?external('登记依据',org.evidenceUrl):'未核验']))));
  show();content.append(panels,termBox,cooccurrence,regions,detailBox);
  {
    const xlsx=()=>[
      ['研究报表',scopeText],['统计口径',rules],['筛选条件',verbatim(active.toString())],['明细范围',chosen,'明细条数',subset.length],
      ['关键词共现阈值',Math.max(1,Math.ceil(Number(threshold.lastElementChild.value)||1))],
      ['年份','全部成果','多机构署名','论文'],
      ...yearly.map(([year,rows])=>[year,rows.length,rows.filter(w=>w.institutions.length>1).length,rows.filter(w=>w.type==='PAPER').length]),
      ['月份','全部成果'],...monthly.map(([key,rows])=>[key,rows.length]),
      ['题名','作者','年份','类型','成果编号','题录版本','状态','署名机构','领域','地区','月份','原词','规范词','署名机构编号'],
      ...subset.map(w=>[verbatim(w.title),verbatim(authors(w)),w.year||'未知',workTypes[w.type],w.id,w.contentRevision,w.lifecycleState,verbatim(orgNames(w).join('、')),
        w.fields.length?verbatim(w.fields.join('、')):'未分类',[...new Set(regionNames(w))].map(ui).join('、'),month(w),verbatim(w.keywords.join('、')),
        verbatim(keywords.get(w.id).join('、')),w.institutions.join('、')])
    ];
    const print=button('打印 / PDF',()=>{
      const printable=panel(scopeText,note(rules),note('筛选条件 '+active.toString()),node('h2','年度汇总'),timeline.cloneNode(true),
        node('h2','明细 · '+chosen+' · '+subset.length+' 项'),rows(subset,true));
      printable.classList.add('print-only');content.append(printable);
      window.localizeTree?.(printable);
      window.print();printable.remove();
    });
    overview.append(controls(exportButton('研究报表-R'+data.revision,xlsx),print,note('导出当前明细和完整年度汇总。选择打印机中的“另存为 PDF”保存报告。')));
  }
}

async function monitor() {
  const data=await api('monitor');
  const timestamp=ms=>ms?new Date(ms).toLocaleString('zh-CN'):'未记录';
  const duration=ms=>ms==null?'—':ms>=3600000?(ms/3600000).toFixed(1)+' 小时':
    ms>=60000?(ms/60000).toFixed(1)+' 分钟':ms>=1000?(ms/1000).toFixed(1)+' 秒':Number(ms).toFixed(1)+' ms';
  const labels={QUERY:'数据行查询',COUNT:'单值查询',UPDATE:'数据写入',CROSSREF:'Crossref',OPENALEX:'OpenAlex',REGISTERED:'其他登记来源',
    CRAWL:'待调度采集',STATISTICS:'排队统计',RESEARCH:'成果关系审核',FEEDBACK:'用户反馈',
    CLAIM:'待审申请',MODERATION:'讨论举报与申诉',STUDY:'待继续研读（手动）',STUDY_FAILED:'研读待重试'};
  scope.textContent='管理员 · 更新于 '+timestamp(data.checkedAt);
  const top=panel('服务状态',controls(button('刷新数据',()=>location.reload()),link('查看审核队列',local({view:'desk',state:'PENDING'}))));
  const numbers=node('div',null,'numbers');
  const sum=(values,key)=>values.reduce((n,r)=>n+r[key],0);
  const db=data.measurements.filter(r=>['QUERY','COUNT','UPDATE'].includes(r.name));
  const upstream=data.measurements.filter(r=>!db.includes(r));
  for(const [label,value] of [
    ['HTTP 5xx / 请求总数',data.http?.count?data.http.server+' / '+data.http.count:'暂无样本'],
    ['慢查询与慢写入',sum(db,'slow')],['来源请求异常',sum(upstream,'errors')],['待处理任务与审核',sum(data.queues,'waiting')]
  ]) {
    const item=node('div');item.append(note(label),node('strong',value));numbers.append(item);
  }
  top.append(numbers,note('本实例自 '+timestamp(data.startedAt)+' 启动后累计。HTTP 4xx 共 '+(data.http?.client??'未知')+' 次，单独统计。重启会清空请求与性能计数。'));
  const summary=values=>table(['类型','次数','平均耗时','最久耗时','慢请求','错误'],values.map(r=>[
    labels[r.name],r.count,r.count?duration(r.meanMs):'—',r.count?duration(r.maxMs):'—',r.slow,r.errors]));
  const details=panel('查询性能',note('Db 访问层耗时含结果转换，达到 500 ms 记慢。仅聚合，不保存 SQL、检索词及请求地址。'),summary(db),
    node('h2','外部来源'),note('达到 3 秒记慢。错误包括异常和 HTTP 4xx / 5xx，不会主动探测外部站点。'),summary(upstream));
  const q=data.quota;
  const usd=v=>v==null?'—':Number(v).toLocaleString('zh-CN',{maximumFractionDigits:6})+' USD';
  const account=panel('OpenAlex 项目额度',note('最近一次授权检查的快照，不含个人账户。'),
    table(['状态','日额度','已用','剩余','最后核验','重置时间'],[[q.status,usd(q.dailyBudgetUsd),usd(q.dailyUsedUsd),usd(q.dailyRemainingUsd),
      timestamp(q.checkedAt),timestamp(q.resetsAt)]]));
  const links=data.deadLinks;
  const backlog=panel('失效链接与任务积压',
    table(['来源返回 404 / 410','已核验下线记录','累计死链反馈','待跟进反馈','已解决反馈'],[[
      sum(upstream,'missing'),data.offline,links.reported,links.unresolved,links.resolved]]),
    note('来源请求缺失按请求次数累计，反馈与下线记录来自数据库。三项不可相加。'),
    table(['当前队列','待处理数量','最早提交时间','最长等待'],data.queues.map(r=>[
      labels[r.queue],r.waiting,r.oldest?timestamp(r.oldest):'—',r.oldest?duration(Math.max(0,data.checkedAt-r.oldest)):'—'])),
    note('采集仅计已到调度时间的可运行任务。成果审核按最近提交、补件或申诉时间计。举报和申诉按首次举报时间计。研读项目由用户手动推进，等待与失败均从最后一次状态更新时间计算。'));
  const reviews=panel('近 30 天处理时长',
    table(['类别','已处理','平均耗时','最长耗时'],data.reviews.map(r=>[labels[r.queue],r.decisions,duration(r.meanMs),duration(r.maxMs)])),
    note('成果关系每次提交到审核决定计一轮，含退回补件。用户反馈从首次提交计至最终解决或驳回。'));
  content.append(top,details,account,backlog,reviews);
}

async function run() {
  for(const link of document.querySelectorAll('[data-catalog]')) {
    const target=new URL(link.href);target.searchParams.set('dataset',dataset);link.href=target.href;
  }
  document.querySelector('h1').textContent=labels[view]||'科研关联';
  const nav=document.querySelector('#research-nav');
  for(const [key,label] of Object.entries(labels)) {
    if(key==='graph'&&!options.id) continue;
    if(key==='monitor'&&view!=='monitor') continue;
    const href=local({view:key,dataset,id:options.id,revision:key==='desk'||key==='requests'?null:options.revision});
    const target=link(label,href);if(key===view) target.setAttribute('aria-current','page');
    nav.append(target);
  }
  message.textContent='正在读取…';
  try {
    if(view==='graph') {
      const data=await api('works/'+encodeURIComponent(options.id)+'?'+params({dataset,revision:options.revision}));
      scope.textContent=(dataset==='demo'?'演示数据':'真实数据')+' · 目录 R'+data.revision;
      showWork(data);
    } else if(view==='report') await report();
    else if(view==='desk') await desk();
    else if(view==='requests') await requests();
    else if(view==='monitor') await monitor();
    else throw Error('未知页面');
    message.replaceChildren();
  } catch(error) {
    message.replaceChildren(error.name==='AbortError'?'加载已取消。':error.message,
      button('重试',()=>location.reload()));
    if(error.status===410) message.append(link('切换至最新版本',local({...options,revision:null})));
    if(error.status===401) message.append(loginHint());
  }
}
window.addEventListener('pageshow',event=>{if(event.persisted) location.reload();});
run();
