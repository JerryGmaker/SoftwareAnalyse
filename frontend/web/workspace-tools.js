import {uiText,literal,inline,node,button,controls,field,form,link,params,paging,disclosure} from './ui.js';

export const muted = text => node('p',text,'desk-hint');
export const date = value => value ? new Date(value).toLocaleString('zh-CN',{hour12:false}) : '未知';
export const send = (view,path,body={}) => view.api(path,{method:'POST',body});
export function action(view,label,run) {
  return button(label,async event=>{
    const b=event.currentTarget;
    if (b.disabled || view.signal.aborted) return;
    b.disabled=true;
    view.status.textContent='';
    try { await run(b); }
    catch(error) { if (error.name!=='AbortError') view.status.textContent=error.message; }
    finally { b.disabled=false; }
  });
}
export function block(title,...nodes) {
  const section=node('section',null,'desk-block');
  if (title) section.append(node('h3',title));
  section.append(...nodes);
  return section;
}
export function download(name,content,type='application/json') {
  const target=node('a'); target.download=uiText(name);
  target.href=URL.createObjectURL(new Blob([content],{type}));
  target.click();
  setTimeout(()=>URL.revokeObjectURL(target.href),2000);
}
export function secret(label,name) {
  const wrap=field(label,name,{type:'password',required:true,maxLength:128});
  const input=wrap.querySelector('input');
  input.autocomplete=name==='password'?'current-password':'new-password';
  if (name==='replacement') input.minLength=12;
  return wrap;
}

export async function mountSubscriptions(host,view) {
  const {api,status}=view;
  const url=new URLSearchParams(location.search);
  const data=await api('/api/me/subscriptions');
  if (view.signal.aborted) return;
  const dataset=url.get('dataset')==='demo'?'demo':'real';
  const initial=url.get('query')||'';
  const query=new URLSearchParams(initial);
  const kinds={q:'关键词',author:'作者',scholar:'学者编号',field:'领域',venue:'期刊或会议',trackedWork:'追踪成果编号',citedWork:'论文被引'};
  if (initial) kinds.current='当前组合条件';
  function replay(row) {
    const args=new URLSearchParams(row.queryString);
    for (const key of ['trackedWork','citedWork']) if (args.has(key)) {args.set('work',args.get(key));args.delete(key);}
    if (row.mode==='SNAPSHOT'&&!row.expired) args.set('revision',row.startRevision);
    return './?'+args;
  }
  const name=field('名称','name',{required:true,maxLength:100,value:(query.get('q')||query.get('author')||query.get('field')||
    (query.has('citedWork')?uiText('论文被引')+' · '+query.get('citedWork'):'')).slice(0,100)});
  const kind=field('订阅类型','kind',{options:kinds,value:initial?'current':'q'});
  const term=field('内容','term',{maxLength:300,required:!initial});
  const mode=field('保存方式','mode',{options:{LATEST:'追踪最新版本',SNAPSHOT:'固定目录快照'}});
  const area=node('div',null,'query-criteria');
  for (const [key,value] of query) area.append(inline(node('span'),[kinds[key]||key,literal(value)]));
  const choose=()=>{
    const current=kind.querySelector('select').value==='current';
    term.hidden=current; term.querySelector('input').required=!current;area.hidden=!current;
  };
  kind.addEventListener('change',choose);choose();
  const create=form([name,kind,term,mode,area],'保存方案',async values=>{
    const key=values.get('kind');
    const args=key==='current'?query:new URLSearchParams({[key]:values.get('term').trim()});
    if (!args.has('dataset')) args.set('dataset',dataset);
    await send(view,'/api/me/subscriptions/save',{name:values.get('name'),mode:values.get('mode'),query:args.toString(),
      revision: Number(url.get('revision')) || Number(query.get('revision')) || data.revision});
    history.replaceState(null,'','account.html?dataset='+dataset+'#subscriptions');
    await refresh('检索方案已保存。');
  },status);
  create.classList.add('desk-fields');
  const refresh=async message=>{await mountSubscriptions(host,view);status.textContent=message;};
  host.replaceChildren(block('新建检索方案',muted((dataset==='demo'?'演示数据':'真实数据')+' · 追踪从当前版本开始，暂停期间的变更不会补发。'),create));
  if (!data.items.length) host.append(muted('未保存方案。保存后，即使清空历史也可以再次检索。'));
  for (const row of data.items) {
    const run=async (action,name)=>{await send(view,'/api/me/subscriptions/'+row.id,{action,name});await refresh('已更新。');};
    const tools=controls(link(row.expired?'检索最新版':'再次检索',replay(row)),
      action(view,'改名',()=>{const name=window.prompt(uiText('新名称'),row.name);if (name?.trim()) return run('RENAME',name.trim());}),
      action(view,row.mode==='SNAPSHOT'?'转为追踪':row.paused?'继续追踪':'暂停',()=>run(row.mode==='SNAPSHOT'?'LATEST':row.paused?'RESUME':'PAUSE')),
      action(view,'删除',()=>{if (confirm(uiText('删除该方案？'))) return run('DELETE');}));
    if (row.attempts) tools.append(action(view,'重新同步',async()=>{
      await send(view,'/api/me/subscriptions/'+row.id,{action:'RETRY'});
      const result=await send(view,'/api/me/inbox/sync');
      await refresh(result.failed?'部分订阅同步失败，请稍后重试。':'已同步。');
    }));
    const state=row.mode==='SNAPSHOT'?(row.expired?'快照过期':'固定快照'):(row.paused?'已暂停':'追踪中');
    const entry=block(row.name,muted(state+' · R'+row.lastRevision+' · '+date(row.createdAt)),inline(muted(),[...new URLSearchParams(row.queryString)].map(([key,value])=>inline(node('span'),[kinds[key]||key,literal(value)],' '))),
      ...(row.lastFailure?[muted(row.lastFailure+' · '+row.attempts+' 次')]:[]),tools);
    entry.querySelector('h3').translate=false;
    host.append(entry);
  }
}

const categories={SYSTEM:'系统',REVIEW:'审核与补件',RESEARCH:'研究动态',INTERACTION:'互动',INVITE:'邀请',TASK:'任务',SUBSCRIPTION:'订阅摘要'};
const deliveries={INBOX:'仅站内',PENDING:'邮件待发送',SENT:'邮件已发送',FAILED:'邮件失败'};
export async function mountInbox(host,view) {
  const {api,status}=view;
  let category='',unread=false,page=0,sequence=0;
  async function load(message='') {
    const run=++sequence;
    const data=await api('/api/me/inbox?'+params({category,unread,page}));
    if (view.signal.aborted||run!==sequence) return;
    status.textContent=message;
    const picker=field('消息分类','category',{options:{'':'全部分类',...categories},value:category});
    const only=field('只看未读','unread',{type:'checkbox',value:unread});
    const filters=form([picker,only],'查看',values=>{category=values.get('category'); unread=values.has('unread'); page=0;return load();},status);
    filters.classList.add('queue-filter');
    const sync=async()=>{const result=await send(view,'/api/me/inbox/sync'); await load(result.failed?'部分订阅同步失败，请稍后重试。':'已同步。');};
    const header=controls(node('strong','未读 '+data.unread),action(view,'全部已读',async()=>{
      await send(view,'/api/me/inbox/read');page=0;await load();
    }),action(view,'同步动态',sync));
    const settings=controls();
    for (const [key,label] of Object.entries(categories)) {
      const muted=data.muted.includes(key);
      const toggle=action(view,(muted?'恢复':'静音')+label,async()=>{
        await send(view,'/api/me/inbox/mute',{category:key,muted:!muted});await load();
      });
      toggle.setAttribute('aria-pressed',String(muted));settings.append(toggle);
    }
    host.replaceChildren(header,filters,disclosure('分类静音',settings));
    if (!data.items.length) host.append(block('暂无消息',muted('新消息会出现在这里。')));
    for (const item of data.items) {
      const actions=controls(link('查看来源',item.href));
      if (!item.readAt) actions.append(action(view,'标为已读',async()=>{await send(view,'/api/me/inbox/read?id='+item.id);await load();}));
      if (item.deliveryState==='FAILED') actions.append(action(view,'重试邮件',async()=>{await send(view,'/api/me/inbox/retry?id='+item.id);await load('已安排重试。');}));
      const delivery=(deliveries[item.deliveryState]||'')+(item.deliveryState==='FAILED'?' × '+item.attempts:'');
      host.append(block(item.title,inline(muted(),[item.readAt?'已读':'未读',categories[item.category],delivery,date(item.createdAt),...item.reasons.map(literal)]),actions));
    }
    if (data.total>data.size||page) host.append(paging(data,next=>{page=next;load().catch(error=>status.textContent=error.message);}));
  }
  const result=await send(view,'/api/me/inbox/sync').catch(()=>({failed:true}));
  await load(result.failed?'部分订阅同步失败，请稍后重试。':'');
}
