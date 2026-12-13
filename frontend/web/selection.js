// Keep the ordered selection in this tab. No notes, account identifiers or auth tokens are persisted here.
(() => {
  'use strict';
  const key='academic-selection-v1';
  let selected=new Map(), scope='', format='bib', dataset, revision, session;
  const token=()=>{try{return sessionStorage.getItem('academic-workspace-session')}catch{return null}};
  function clear(){
    selected.clear();scope='';format='bib';
    try{sessionStorage.removeItem(key)}catch{}
  }
  function save(){
    try{
      if(!selected.size) sessionStorage.removeItem(key);
      else sessionStorage.setItem(key,JSON.stringify({scope,format,items:[...selected],signedIn:Boolean(session)}));
    }catch{} // Private windows may only support in-memory state.
  }
  session=token();
  try{
    const saved=JSON.parse(sessionStorage.getItem(key));
    if(saved?.signedIn===Boolean(session) && saved.items.length<=100) {
      selected=new Map(saved.items);scope=saved.scope;format=saved.format;
    }else clear();
  }catch{clear()}
  function signature(state){
    const params=new URLSearchParams(state);
    for(const k of ['view','work','page','size','sort','complete'])params.delete(k);
    params.sort();
    return params.toString();
  }
  function allow(next){
    if(!selected.size || signature(next)===scope)return true;
    const warning='切换条件或目录版本会清空已选的 '+selected.size+' 条成果。继续切换？';
    if(!confirm(window.uiText?.(warning)??warning))return false;
    clear();return true;
  }
  function sync(data,state){
    if(session!==token() || scope!==signature(state)) clear();
    scope=signature(state);session=token();
    dataset=data.dataset;revision=data.revision;
    const params=new URLSearchParams(state);
    for(const k of ['page','work','revision','view'])params.delete(k);
    document.querySelector('#save-search').href='account.html?'+new URLSearchParams({dataset,revision,query:params.toString()})+'#subscriptions';
    for(const link of document.querySelectorAll('[data-hub]'))link.search=new URLSearchParams({dataset});
  }
  function mount(host,choices,works){
    const label=document.createElement('label'), all=document.createElement('input');
    all.type='checkbox';all.setAttribute('aria-label','全选本页');
    label.className='batch-toggle';label.append(all,'本页全选');
    const count=document.createElement('strong');
    const tip=document.createElement('span');
    tip.className='selection-tip';tip.setAttribute('role','status');
    const menu=document.createElement('div');menu.className='selection-menu';
    function action(name,run,kind='button'){
      const el=document.createElement(kind);
      el.textContent=name;
      if(kind==='button') {
        el.type='button';el.addEventListener('click',run);
      }
      menu.append(el);
      return el;
    }
    const compare=action('比较',null,'a'), study=action('研读',null,'a'), create=action('建书单',null,'a');
    const send=action('加入课题组',null,'a');
    const remove=action('清空',()=>{selected.clear();update()});
    remove.setAttribute('aria-label','清空选集');
    const bar=PaperTools.exportBar(async()=>{
      tip.textContent='';
      const ids=[...selected.keys()];
      try{
        const response=await fetch('/api/works/selection',{method:'POST',credentials:'omit',cache:'no-store',
          headers:{'Content-Type':'application/json'},body:JSON.stringify({dataset,revision,workIds:ids})});
        if(response.status===410)throw Error('目录版本已过期，请切到最新目录重新核对选集。');
        const result=await response.json();
        if(!response.ok || !Array.isArray(result))throw Error(result.message || '选集核对失败，请重试');
        if(!host.isConnected || session!==token() || JSON.stringify(ids)!==JSON.stringify([...selected.keys()]))return [];
        if(result.length!==ids.length || result.some((row,i)=>row.id!==ids[i]))throw Error('成果已合并，请重新核对选集。');
        return result.map(row=>({...row,revision}));
      }catch(error){tip.textContent=error.message || '导出失败，请重试';return []}
    });
    const dropdown=bar.querySelector('select');
    dropdown.value=format;
    dropdown.onchange=()=>{format=dropdown.value;save()};
    host.append(label,bar,count,menu,tip);
    function update(){
      if(session!==token())clear();
      const total=selected.size;
      const local=choices.filter(item=>(item.checked=selected.has(item.value))).length;
      all.checked=local===choices.length; all.indeterminate=local>0 && !all.checked;
      label.classList.toggle('has-selection',!!total);
      menu.hidden=count.hidden=!total;
      count.textContent='已选 '+total+' 篇';
      const ids=[...selected.keys()].join(',');
      const query=new URLSearchParams({dataset,revision,ids});
      create.href='lists.html?'+query;
      send.href='community.html?'+query;
      study.href='study.html?'+query;
      compare.href='account.html?'+query+'#compare';
      tip.textContent='';save();
    }
    compare.onclick=e=>{
      if(selected.size<2 || selected.size>10 || [...selected.values()].some(type=>type!=='PAPER')){
        e.preventDefault();tip.textContent='比较时请选择 2 至 10 篇论文。';
      }
    };
    function change(boxes,on){
      const added=boxes.filter(box=>!selected.has(box.value)).length;
      if(on && selected.size+added>100){update();tip.textContent='最多选 100 条，请分批操作。';return}
      for(const box of boxes) {
        if(on)selected.set(box.value,works.get(box.value).type);
        else selected.delete(box.value);
      }
      update();
    }
    for(const choice of choices) choice.onchange=()=>change([choice],choice.checked);
    all.onchange=()=>change(choices,all.checked);
    update();
  }
  window.CatalogSelection={sync,allow,mount};
})();
