import {uiText,literal,inline,original,node,button,controls,field,form,link,params,disclosure} from './ui.js';
import {muted,date,action,send,block,download} from './workspace-tools.js';

const fields={question:'研究问题',method:'方法',dataset:'数据集',sample:'样本',conditions:'实验条件',baseline:'基线',metrics:'指标',openSource:'开源状态',limitations:'局限'};
const noteFields={...fields,quote:'高亮摘录',annotation:'批注'};
const root='/api/me/lab';
const workLink=item=>'./?'+params({dataset:item.simulated?'demo':'real',work:item.workId});
const state=percent=>percent>=100?'已完成':percent>0?'阅读中':'待读';
const formatLink=(section,entry)=>'#'+section+'/'+encodeURIComponent(entry);

function importer(view,reload) {
  const {status}=view;
  const area=node('section');
  const file=field('文献文件（可选）','file',{type:'file'});
  file.querySelector('input').accept='.bib,.bibtex,.ris,.txt';
  const kind=field('格式','format',{options:{DOI:'DOI 清单',BIBTEX:'BibTeX',RIS:'RIS'}});
  const dataset=field('匹配目录','dataset',{options:{real:'真实数据',demo:'演示数据'},value:new URLSearchParams(location.search).get('dataset')||'real'});
  const text=field('粘贴记录，DOI 每行一个','text',{type:'textarea',maxLength:500000,required:true});
  const output=node('div');
  const preview=form([kind,dataset,file,text],'预览导入',async values=>{
    const body={format:values.get('format'),dataset:values.get('dataset'),text:values.get('text'),confirm:false};
    output.replaceChildren(muted('正在检查…'));
    const result=await send(view,root+'/import',body);
    const list=node('ol',null,'import-results');
    for (const row of result.items) {
      const line=node('li');
      const state=node('strong',({NEW:'新增',FAILED:'失败',DUPLICATE:'重复',CONFLICT:'冲突'})[row.status]);
      state.dataset.kind=row.status;line.append(state,' ',literal(row.title),muted(row.reason));list.append(line);
    }
    const commit=action(view,'确认新增 '+result.newCount+' 条',async()=>{
      const saved=await send(view,root+'/import',{...body,confirm:true});
      await reload('已新增 '+saved.added+' 条，未匹配资料仅在私人库中保存。');
    });
    commit.disabled=!result.newCount;
    output.replaceChildren(list,commit);
  },status);
  preview.classList.add('desk-fields');
  file.addEventListener('change',async()=>{
    const source=preview.elements.file.files[0];
    if (!source) return;
    if (source.size>500000||!/\.(bib|bibtex|txt|ris)$/i.test(source.name)) {status.textContent='请选择 500 KB 以内的 BibTeX、RIS 或 TXT 文件。';return;}
    preview.elements.format.value=/\.ris$/i.test(source.name)?'RIS':/\.bib(tex)?$/i.test(source.name)?'BIBTEX':'DOI';
    try {preview.elements.text.value=await source.text();} catch {status.textContent='文件读取失败，请重新选择。';}
  });
  preview.oninput=()=>output.replaceChildren();
  area.append(muted('每次最多 200 条。匹配 DOI 的条目加入收藏，未匹配的资料仅保存在此。'),preview,output);
  return disclosure('导入 BibTeX、RIS 或 DOI 清单',area);
}

function noteEditor(item,note,view,reload) {
  const page=field('原文页码','page',{type:'number',value:note?.pageNumber});
  const input=page.querySelector('input');input.min=1;input.max=100000;
  const rows=Object.entries(noteFields).map(([key,title])=>field(title,key,{type:['annotation','quote','limitations'].includes(key)?'textarea':'text',maxLength:4000,value:note?.fields[key]}));
  const editor=form([page,...rows],note?'保存修改':'保存私人笔记',async values=>{
    if (note?.contentRevision!=null && note.contentRevision!==item.revision && !confirm(uiText('原文版本已变化，确认已核对页码和摘录？'))) return;
    const page=values.get('page')?Number(values.get('page')):null;values.delete('page');
    await send(view,root+'/notes',{entryId:item.id,id:note?.id,fields:Object.fromEntries(values),page,revision:item.revision});
    await reload('笔记已保存。');
  },view.status);
  editor.classList.add('desk-fields');
  return disclosure(note?'编辑笔记':'新建私人笔记',editor);
}

function planEditor(item,plan,view,reload) {
  const progress=field('进度（%）','progress',{type:'number',value:plan?.progress??item.readingProgress??0,required:true});
  const input=progress.querySelector('input');input.min=0;input.max=100;
  const operation=form([field('截止日期','dueDate',{type:'date',value:plan?.dueDate}),progress,
    field('下一步待办','todo',{value:plan?.todo,maxLength:2000})],'保存阅读计划',async values=>{
      await send(view,root+'/plans',{entryId:item.id,...Object.fromEntries(values),progress:Number(values.get('progress'))});
      await reload('计划已更新。');
    },view.status);
  operation.classList.add('desk-fields');
  if (plan) operation.append(action(view,'移除计划',async()=>{
    if (!confirm(uiText('移除待办和截止日期？阅读记录仍然保留。'))) return;
    await view.api(root+'/plans/'+item.id,{method:'DELETE'});await reload('已移除。');
  }));
  return disclosure(plan?'更新阅读计划':'添加阅读计划',operation);
}

function notePanel(item,note,view,reload) {
  const details=node('div',null,'private-note');
  const facts=node('dl',null,'migration-facts');
  const stale=note.contentRevision!=null&&note.contentRevision!==item.revision;
  for (const [key,label] of Object.entries(noteFields)) {
    if (!note.fields[key]) continue;
    const value=node('dd');value.append(original(node(key==='quote'?'mark':'span',note.fields[key])));
    facts.append(node('dt',label),value);
  }
  const bar=controls(muted((note.pageNumber?'第 '+note.pageNumber+' 页 · ':'')+date(note.updatedAt)));
  if (note.pageNumber&&item.workId) bar.append(action(view,'定位原文',async()=>{
    const paper=await view.api('/api/works/'+encodeURIComponent(item.workId));
    const raw=paper.paperAccess?.oaPdfUrl;
    if (!raw||paper.oaStatus!=='OPEN') throw Error('暂无可用的开放 PDF，请从成果详情查看来源。');
    const target=new URL(raw);
    if (!['https:','http:'].includes(target.protocol)||target.username||target.password) throw Error('PDF 地址无效');
    target.hash='page='+note.pageNumber;
    const open=link('打开 PDF 第 '+note.pageNumber+' 页',target.href);
    open.target='_blank';open.rel='noopener noreferrer';bar.replaceChildren(open);
  }));
  bar.append(action(view,'删除笔记',async()=>{
    if (!confirm(uiText('永久删除该笔记？'))) return;
    await view.api(root+'/notes/'+note.id,{method:'DELETE'});await reload('已删除。');
  }));
  if (stale) details.append(muted('题录已换版，请重新核对摘录和页码。'));
  details.append(bar,facts,noteEditor(item,note,view,reload));
  return details;
}

export async function mountLab(host,view) {
  const selected=new Set();
  const filter={q:'',topic:'',status:''};
  const {api,status}=view;
  let openId=view.subview;
  async function reload(message='') {
    const data=await api(root);
    if (view.signal.aborted) return;
    status.textContent=message;
    const names=[...new Set(data.topics.map(t=>t.topic))];
    const topics=Object.fromEntries(names.map(value=>[value,value]));
    const filterBox=form([
      field('题名、标签或笔记','q',{value:filter.q,type:'search'}),
      field('专题','topic',{options:{'':'全部专题',...topics},value:filter.topic}),
      field('阅读状态','status',{options:{'':'全部状态',待读:'待读',阅读中:'阅读中',已完成:'已完成'},value:filter.status})
    ],'查找',values=>{Object.assign(filter,Object.fromEntries(values));selected.clear();render();},status);
    filterBox.classList.add('queue-filter');
    const counter=node('strong','已选 0 项');
    const organize=form([
      field('批量操作','operation',{options:{ADD:'加入专题',REMOVE:'移出专题',MOVE:'从所筛专题移动',MERGE:'合并到首项',SPLIT:'取消合并'}}),
      field('专题名称','topic',{maxLength:80})
    ],'应用',async values=>{
      if (!selected.size) throw Error('请先选择条目');
      const op=values.get('operation');
      if (op==='MERGE'&&!confirm(uiText('按勾选顺序合并至首项？原始资料和每份笔记都会保留。'))) return;
      await send(view,root+'/organize',{...Object.fromEntries(values),from:filter.topic,ids:[...selected]});
      selected.clear();filter.topic='';await reload('整理完成，可撤销上一步。');
    },status);
    organize.classList.add('queue-filter');
    if (data.undo) organize.append(action(view,'撤销上一步',async()=>{await send(view,root+'/undo');await reload('已撤销。');}));
    for (const option of filterBox.querySelectorAll('select[name=topic] option')) if (option.value) original(option);
    const list=node('div');
    const groups=new Map(data.merges.map(row=>[row.entryId,row.targetId]));
    const available=new Set(data.items.map(row=>row.id));
    const topicMap=new Map(),noteMap=new Map();
    for (const [rows,map] of [[data.topics,topicMap],[data.notes,noteMap]]) for (const row of rows) {
      if (!map.has(row.entryId)) map.set(row.entryId,[]);
      map.get(row.entryId).push(row);
    }
    const plans=new Map(data.plans.map(row=>[row.entryId,row]));
    const compare=action(view,'比较所选论文',()=>{
      const papers=data.items.filter(i=>selected.has(i.id));
      if (papers.length<2||papers.length>10||papers.some(p=>!p.workId||p.simulated!==papers[0].simulated))
        throw Error('请从同一目录选择 2 至 10 篇公开论文。');
      location.href='account.html?'+params({dataset:papers[0].simulated?'demo':'real',ids:papers.map(p=>p.workId).join(',')})+'#compare';
    });
    const update=()=>{counter.textContent='已选 '+selected.size+' 项';};
    function record(item) {
      const notes=noteMap.get(item.id)||[],plan=plans.get(item.id);
      const topics=(topicMap.get(item.id)||[]).map(t=>t.topic);
      const group=groups.get(item.id);
      const label=field(item.title||'题录不可用',item.id,{type:'checkbox',value:selected.has(item.id)});
      if (item.title) original(label);
      label.addEventListener('change',e=>{if(e.target.checked)selected.add(item.id);else selected.delete(item.id);update();});
      const progress=plan?.progress??item.readingProgress??0;
      const sources=[item.authorText,item.doi,item.folder,item.tags,...topics].filter(Boolean).map(literal);
      const meta=[item.workId?'公开题录':'私人资料',item.year,...sources,state(progress)+' '+progress+'%',notes.length+' 份笔记'];
      const article=node('article',null,'lab-record');
      article.append(label,inline(muted(),meta));
      if (plan) article.append(inline(muted(),[plan.dueDate?'截止 '+plan.dueDate:'',plan.todo&&literal(plan.todo)]));
      const bar=controls();
      if (item.workId) bar.append(link('查看成果',workLink(item)),link('追踪更正','account.html?'+params({dataset:item.simulated?'demo':'real',query:params({trackedWork:item.workId,dataset:item.simulated?'demo':'real'})})+'#subscriptions'));
      if (item.workType==='PAPER') {
        const dataset=item.simulated?'demo':'real';
        bar.append(link('追踪被引','account.html?'+params({dataset,query:params({citedWork:item.workId,dataset})})+'#subscriptions'));
      }
      if (item.importFormat) bar.append(action(view,'删除私人资料',async()=>{
        if (!confirm(uiText('删除这份私人资料及其所有笔记和计划？'))) return;
        await api(root+'/imports/'+item.id,{method:'DELETE'});selected.delete(item.id);await reload('已删除。');
      }));
      const panel=node('div');
      panel.append(bar,planEditor(item,plan,view,reload),noteEditor(item,null,view,reload));
      for (const note of notes) panel.append(notePanel(item,note,view,reload));
      const details=disclosure('计划与笔记',panel);
      details.open=openId===item.id;
      details.ontoggle=()=>{if(details.open) openId=item.id;};
      article.append(details);
      if (group) article.classList.add('grouped');
      return article;
    }
    function matches(item) {
      const notes=noteMap.get(item.id)||[],plan=plans.get(item.id);
      const query=[item.title,item.authorText,item.doi,item.tags,item.folder,plan?.todo,...notes.map(n=>Object.values(n.fields).join(' '))].join(' ').toLowerCase();
      return query.includes(filter.q.trim().toLowerCase())&&(!filter.topic||topicMap.get(item.id)?.some(t=>t.topic===filter.topic))&&
        (!filter.status||state(plan?.progress??item.readingProgress??0)===filter.status);
    }
    function render() {
      list.replaceChildren();update();
      for (const item of data.items) {
        if (available.has(groups.get(item.id))) continue;
        const children=data.items.filter(other=>groups.get(other.id)===item.id);
        if (!matches(item)&&!children.some(matches)) continue;
        const main=record(item);
        if (children.length) {
          const body=node('div');children.forEach(child=>body.append(record(child)));
          const merged=disclosure('合并的资料（'+children.length+'）',body);
          merged.open=children.some(child=>child.id===openId)||!!filter.q;main.append(merged);
        }
        list.append(main);
      }
      if (!list.childElementCount) list.append(muted(data.items.length?'未找到匹配项。':'先收藏一篇成果，或导入私人资料。'));
    }
    host.replaceChildren(importer(view,reload));
    if (data.items.length) host.append(filterBox,controls(counter,compare),organize);
    host.append(list);render();
    if (openId) list.querySelector('details[open]')?.scrollIntoView({block:'nearest'});
  }
  await reload();
}

export async function mountCompare(host,view) {
  const {api,status}=view;
  const query=new URLSearchParams(location.search);
  const ids=query.get('ids')?.split(',').filter(Boolean)||[];
  const editor=node('div');
  const saved=node('div');
  async function drafts() {
    const rows=await api(root+'/comparisons');
    saved.replaceChildren();
    for (const draft of rows) {
      saved.append(controls(original(action(view,draft.name,async()=>show(await api(root+'/comparisons/'+draft.id)))),
        muted('R'+draft.revision+' · '+date(draft.updatedAt)),action(view,'删除草稿',async()=>{
          if(!confirm(uiText('永久删除此比较草稿？')))return;
          await api(root+'/comparisons/'+draft.id,{method:'DELETE'});editor.replaceChildren();await drafts();
        })));
    }
  }
  function show(data) {
    const wrap=node('div',null,'comparison-wrap');
    const table=node('table',null,'comparison');
    const title=table.createTHead().insertRow();
    title.append(node('th','比较维度'));
    const body=table.createTBody();
    const inputs=new Map();
    const columnIds=new Map();
    for (const row of data.rows) {
      const cell=node('th');
      const name=original(link(row.title,'./?'+params({work:row.id,dataset:data.dataset,revision:data.revision})));
      name.id='compare-paper-'+columnIds.size;
      columnIds.set(row.id,name.id);
      cell.scope='col';
      cell.append(name,muted(row.doi||'DOI 未知'));
      title.append(cell);inputs.set(row.id,{});
    }
    for (const [key,label] of Object.entries(fields)) {
      const line=body.insertRow(), criterion=node('th',label);
      criterion.scope='row';criterion.id='compare-'+key;line.append(criterion);
      for (const row of data.rows) {
        const text=node('textarea');
        text.setAttribute('aria-labelledby',columnIds.get(row.id)+' '+criterion.id);
        text.value=row.fields[key]||'';text.placeholder='未知';
        text.maxLength=1000;line.insertCell().append(text);inputs.get(row.id)[key]=text;
      }
    }
    const edits=()=>Object.fromEntries([...inputs].map(([id,values])=>[id,Object.fromEntries(Object.entries(values).map(([key,input])=>[key,input.value.trim()]))]));
    wrap.append(table);
    const exportCsv=action(view,'导出 CSV',()=>{
      const rows=[['标题','DOI','目录','版本','原始编号',...Object.values(fields)].map(uiText)];
      const draft=edits();
      for (const row of data.rows) rows.push([row.title,row.doi,data.dataset,data.revision,row.id,...Object.keys(fields).map(k=>draft[row.id][k])]);
      const quote=raw=>{
        let value=String(raw??'')||uiText('未知');
        if (/^[\s]*[+\-=@]/.test(value)) value="'"+value;
        return '"'+value.replaceAll('"','""')+'"';
      };
      download('论文比较.csv','\ufeff'+rows.map(row=>row.map(quote).join(',')).join('\r\n'),'text/csv;charset=utf-8');
    });
    const save=form([field('比较名称','name',{value:data.name||uiText('论文比较'),maxLength:100,required:true})],'保存草稿',async values=>{
      const result=await send(view,root+'/compare',{id:data.id,name:values.get('name'),dataset:data.dataset,revision:data.revision,ids:data.rows.map(row=>row.id),edits:edits()});
      data.id=result.id;status.textContent='已保存私人草稿。';await drafts();
    },status);
    save.classList.add('queue-filter');save.append(exportCsv);
    editor.replaceChildren(muted('R'+data.revision+' · 每篇论文单列，内容来自私人笔记，可手动编辑。不同实验条件下的指标不作直接排名。'),save,wrap);
  }
  host.replaceChildren(editor,saved);
  await drafts();
  if (ids.length) {
    const data=await send(view,root+'/compare',{ids,dataset:query.get('dataset')||'real',revision:query.has('revision')?Number(query.get('revision')):null});
    show(data);
  } else editor.append(muted('可从跨页选集或私人研读库选择同一目录的 2 至 10 篇论文。'),controls(link('从研读库选择','#lab'),link('检索论文','./?'+params({dataset:query.get('dataset'),type:'PAPER'}))));
}
