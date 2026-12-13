(() => {
  'use strict';
  const query=new URLSearchParams(location.search);
  const dataset=query.get('dataset')==='demo'?'demo':'real';
  const ids=[...new Set((query.get('ids')||'').split(',').filter(Boolean))];
  const revision=query.has('revision')?Number(query.get('revision')):null;
  const root=document.querySelector('#hub-main');
  const notice=document.querySelector('#hub-notice');
  const token=()=>{try{return sessionStorage.getItem('academic-workspace-session')}catch{return null}};
  const el=(name,text,cls)=>{
    const node=document.createElement(name);
    if(text!=null) node.textContent=text;
    if(cls) node.className=cls;
    return node;
  };
  const t=text=>window.uiText?.(text)??text;
  // Keep authored text intact even if it is identical to a translated menu label.
  const raw=node=>{node.setAttribute('translate','no');return node};
  const row=(...nodes)=>{const box=el('div',null,'hub-row');box.append(...nodes);return box};
  const muted=text=>el('p',text,'muted');
  function panel(title,...nodes){
    const box=el('section',null,'hub-panel');
    if(title)box.append(el('h2',title));
    box.append(...nodes);return box;
  }
  const url=(file,params={})=>file+'?'+new URLSearchParams({dataset,...params});
  const link=(label,href,cls='')=>{const a=el('a',label,cls);a.href=href;return a};
  const msg=(text,bad=false)=>{
    notice.textContent=text;notice.classList.toggle('hub-alert',bad);
    if(text && notice.getBoundingClientRect().top<0)notice.scrollIntoView({block:'start'});
  };
  function failure(error) {
    if(error.name==='AbortError')return;
    msg(error.message || '请求未完成，请重试。',true);
    if(error.status===401) {
      const sign=link('登录工作台',url('account.html',{returnHub:location.pathname.split('/').pop()+location.search}),'page-link');
      notice.append(' ',sign);
    }
  }
  function button(label,fn,cls='secondary-button'){
    const b=el('button',label,cls);b.type='button';
    b.onclick=async()=>{
      b.disabled=true;msg('');
      try {await fn(b)}catch(error){failure(error)}
      finally {b.disabled=false}
    };
    return b;
  }
  const primary=(label,fn)=>button(label,fn,'primary-button');
  function field(label,value='',type='text',max=120){
    const wrap=el('label',label,'hub-field');
    const input=el(type==='area'?'textarea':'input');
    if(type!=='area')input.type=type;
    input.value=value??'';input.maxLength=max;
    wrap.append(input);wrap.input=input;return wrap;
  }
  function choose(label,options){
    const wrap=el('label',label,'hub-field');
    const input=el('select');
    for(const [v,t] of Object.entries(options))input.add(new Option(t,v));
    wrap.append(input);wrap.input=input;return wrap;
  }
  function val(wrap){return wrap.input.value.trim()}
  async function api(path,method='GET',body,open=false,signal) {
    const headers={}, session=token();
    if(!open && session)headers.Authorization='Bearer '+session;
    if(body!==undefined) headers['Content-Type']='application/json';
    const r=await fetch('/api/'+path,{method,headers,credentials:'omit',redirect:'error',cache:'no-store',signal:signal || AbortSignal.timeout(45000),body:body===undefined?undefined:JSON.stringify(body)});
    const data=await r.json().catch(()=>null);
    if(!open && token()!==session)throw Error('账号已切换，请刷新页面。');
    if(!r.ok)throw Object.assign(new Error(data?.message || '请求未完成，请重试。'),{status:r.status});
    return data;
  }
  function paper(work,source=dataset,at=null){
    if(work.unavailable)return muted('该成果已下架，当前不可用');
    const entry=el('div',null,'hub-paper');
    const href=url('./',{dataset:source,work:work.id,...(at!=null?{revision:at}:{})});
    const names=(work.contributors||[]).map(a=>a.name).join('、');
    entry.append(raw(link(work.title,href)),raw(muted([names,work.venue,work.year,work.doi].filter(Boolean).join(' · '))));
    if(work.lifecycleState==='RETRACTED')entry.prepend(el('span','已撤稿，请谨慎引用','venue-label'));
    return entry;
  }
  const selected=()=>api('works/selection','POST',{dataset,revision,workIds:ids},true);
  function nav(source=dataset){
    for(const a of document.querySelectorAll('.site-header a,.hub-intro a')){
      const target=new URL(a.href);
      if(a.hasAttribute('data-stats'))target.pathname=new URL('./',location.href).pathname;
      target.searchParams.set('dataset',source);
      a.href=target.href;
      if(target.pathname===location.pathname)a.setAttribute('aria-current','page');
    }
  }
  nav();
  window.addEventListener('pageshow',e=>{if(e.persisted)location.reload()});
  window.addEventListener('pagehide',()=>{root.replaceChildren();notice.replaceChildren()});
  window.Hub={api,el,t,raw,row,muted,panel,link,url,msg,button,primary,field,val,choose,paper,token,query,root,ids,revision,dataset,selected,nav,
    start:async run=>{
      try{await run()}catch(e){
        const tabs=root.querySelector('.hub-tabs');
        root.replaceChildren();
        if(tabs)root.append(tabs);
        if(e.status!==401)root.append(button('重新读取',()=>location.reload()));
        failure(e);
      }
    }};
})();
