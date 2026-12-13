(() => {
  'use strict';
  const {api,root,panel,el,field,row,val,button,primary,muted,query,ids,dataset,revision,
         url,link,token,paper,nav,selected,msg}=Hub;
  const {raw}=Hub;
  const share=new URLSearchParams(location.hash.slice(1)).get('share');
  const listId=query.get('list'), topic=query.get('topic');
  const labels={PRIVATE:'仅自己',LINK:'持链接可读',PUBLIC:'公开专题'};
  function picker(records){
    const side=el('aside',null,'hub-side');
    side.append(link('从检索结果新建',url('./'),'page-link'),link('浏览公开专题',url('lists.html',{browse:1}),'page-link'));
    for(const item of records){
      const a=link('',url('lists.html',{list:item.id,dataset:item.dataset}));a.append(raw(el('span',item.title)));
      a.append(muted(labels[item.visibility]+' · '+(item.dataset==='demo'?'演示':'真实')+' · '+date(item)));
      if(item.id===listId)a.setAttribute('aria-current','page');
      side.append(a);
    }
    return panel('我的书单',side);
  }
  const date=l=>new Date(l.updatedAt).toLocaleDateString('zh-CN');
  const items=l=>l.items.filter(w=>!w.unavailable);
  function form(list){
    const title=field('书单名称',list.title,'text',120);
    title.input.required=true;title.input.placeholder='例如 软件缺陷预测入门';
    const intro=field('导读 · 分享时读者可见',list.introduction,'area',4000);
    const saved=items(list);
    const notes=new Map(saved.map(w=>[w.id,field('公开推荐语',w.recommendation,'text',500)]));
    const entries=el('div',null,'hub-stack');
    function refresh(){
      entries.replaceChildren();
      saved.forEach((work,i)=>{
        const section=el('div',null,'hub-entry');
        const move=delta=>{saved.splice(i,1);saved.splice(i+delta,0,work);refresh()};
        const up=button('上移',()=>move(-1)), down=button('下移',()=>move(1));
        up.disabled=!i;down.disabled=i===saved.length-1;
        const del=button('移除',()=>{saved.splice(i,1);refresh()});
        section.append(paper(work,list.dataset),notes.get(work.id),row(muted('第 '+(i+1)+' 项'),up,down,del));
        entries.append(section);
      });
    }
    refresh();
    async function submit(){
      if(!val(title))return title.input.reportValidity();
      if(!saved.length)throw Error('请保留至少一篇成果。');
      const body={title:val(title),introduction:val(intro),workIds:saved.map(w=>w.id),revision:list.revision,
        dataset:list.dataset,version:list.version,reasons:Object.fromEntries(saved.map(w=>[w.id,val(notes.get(w.id))]))};
      const result=await api('me/lists'+(list.id?'/'+list.id:''),list.id?'PUT':'POST',body);
      location.replace(url('lists.html',{list:result.id,dataset:result.dataset}));
    }
    const actions=row(primary(list.id?'保存修改':'保存为私有书单',submit),link('取消',url('lists.html',list.id?{list:list.id}:{}),'page-link'));
    const box=panel(list.id?'编辑书单':'新建书单',title,intro,muted('只复制题录、次序和你在这里填写的文字，不包含个人笔记与标签。'),entries,actions);
    if(list.items.length>saved.length)box.prepend(muted('保存修改时会移除已下架的条目。'));
    return box;
  }
  function invite(shareUrl,box){
    const input=el('input',null,'hub-link');
    input.readOnly=true;input.value=shareUrl;input.setAttribute('aria-label','分享链接');
    const copy=button('复制链接',async b=>{
      try{await navigator.clipboard.writeText(input.value);b.textContent='已复制'}
      catch{input.focus();input.select();msg('请选择并复制链接。')}
    });
    const qr=button('二维码',async b=>{
      const img=el('img',null,'hub-qr');img.alt='访问此书单的二维码';
      const result=await fetch('/api/qr',{method:'POST',body:shareUrl,credentials:'omit',redirect:'error',cache:'no-store'});
      if(!result.ok)throw Error('当前无法生成二维码，请复制链接。');
      const local=URL.createObjectURL(await result.blob());
      img.onload=()=>URL.revokeObjectURL(local);
      img.onerror=()=>{URL.revokeObjectURL(local);img.replaceWith(muted('当前无法生成二维码，请复制链接。'))};
      img.src=local;
      b.replaceWith(img);
    });
    box.replaceChildren(row(input,copy,qr),muted('请保存此链接。重新生成或撤销后，旧链接不能再次读取。'));
  }
  function controls(list,box) {
    const area=el('div'), tools=row();
    const path='me/lists/'+list.id;
    function refresh(){
      area.replaceChildren();tools.replaceChildren();
      const enable=mode=>async()=>{
        if(list.visibility!=='PRIVATE' && !confirm(Hub.t('将替换当前分享方式，旧链接将失效。继续？')))return;
        if(mode==='PUBLIC' && !confirm(Hub.t('将向所有访客公开标题、导读、推荐语及题录。确认发布？')))return;
        const data=await api(path+'/share?visibility='+mode,'POST');
        list.visibility=mode;list.version++;refresh();
        if(data.token)invite(new URL('lists.html#share='+data.token,location.href).href,area);
      };
      tools.append(el('span',labels[list.visibility],'result-type'),primary(list.visibility==='LINK'?'重生成链接':'生成分享链接',enable('LINK')));
      if(list.visibility!=='PUBLIC')tools.append(button('公开发布',enable('PUBLIC')));
      else invite(new URL('lists.html?topic='+list.id,location.href).href,area);
      if(list.visibility!=='PRIVATE')tools.append(button('撤销分享',async()=>{
        await api(path+'/share','DELETE');list.visibility='PRIVATE';list.version++;refresh();msg('已撤销分享。旧链接不能重新读取。');
      }));
      tools.append(button('编辑书单',()=>box.replaceWith(form(list))),button('删除书单',async()=>{
        if(confirm(Hub.t('删除此书单并撤销分享？个人收藏不会变动。'))){await api(path,'DELETE');location.replace(url('lists.html'))}
      }));
      const current=document.querySelector('.hub-side [aria-current] .muted');
      if(current)current.textContent=labels[list.visibility]+' · '+date(list);
    }
    refresh();box.append(tools,area);
  }
  function show(list,mine=false){
    nav(list.dataset);
    const scope=(list.dataset==='demo'?'演示数据':'真实数据')+' · '+list.items.length+' 条 · 编选自 R'+list.catalogRevision+' · '+date(list);
    const box=panel(null);
    const cover=el('header',null,'list-cover');
    cover.append(raw(el('h2',list.title)),el('p',scope));
    box.append(cover,raw(el('p',list.introduction,'hub-copy')));
    if(mine)controls(list,box);
    const works=items(list),ops=row();
    if(works.length){
      const exportBar=PaperTools.exportBar(async()=>{
        const current=await load(list.id,mine).catch(()=>null);
        if(!current){root.replaceChildren(muted('书单已撤销或不可访问。'));return []}
        return items(current).map(work=>({...work,revision:current.revision}));
      });
      exportBar.querySelector('button').textContent='导出书单';
      ops.append(exportBar,button('整单收藏',async()=>{
        const current=await load(list.id,mine);
        const result=await api('me/lists/favorites','POST',{dataset:current.dataset,revision:current.revision,workIds:items(current).map(w=>w.id)});
        msg('已核对 '+result.count+' 条收藏，已有分类和标签保留。');
      }));
      const papers=works.filter(w=>w.type==='PAPER');
      if(papers.length)ops.append(link(papers.length>20?'研读前 20 篇论文':'研读选集',url('study.html',{dataset:list.dataset,revision:list.revision,ids:papers.slice(0,20).map(w=>w.id)}),'page-link'));
    }
    if(topic)for(const enabled of [true,false])ops.append(button(enabled?'关注更新':'取消关注',async()=>{
      await api('topics/'+encodeURIComponent(topic)+'/follow?enabled='+enabled,'POST');msg(enabled?'已关注专题更新。':'已取消关注。');
    }));
    box.append(ops);
    for(const [i,work] of list.items.entries()){
      const entry=el('div',null,'hub-entry');
      entry.append(muted(String(i+1).padStart(2,'0')),paper(work,list.dataset,list.revision));
      if(work.recommendation)entry.append(raw(el('blockquote',work.recommendation)));
      box.append(entry);
    }
    return box;
  }
  function load(id,mine){
    if(mine)return api('me/lists/'+encodeURIComponent(id));
    return share?api('shared/lists','POST',{token:share},true):api('topics/'+encodeURIComponent(id),'GET',undefined,true);
  }
  async function start(){
    if(share || topic) {
      try {root.replaceChildren(show(await load(topic,false)))}
      catch(e){if(e.status!==404)throw e;root.replaceChildren(panel('无法访问书单',muted('链接已撤销、已更换或不存在。')))}
      return;
    }
    const grid=el('div',null,'hub-grid');root.replaceChildren(grid);
    if(!token() && (ids.length || listId))throw Object.assign(Error('登录后即可整理你的私有书单。'),{status:401});
    const mine=token()?await api('me/lists'):[];
    grid.append(token()?picker(mine):panel('我的书单',muted('登录后可创建书单，分享或撤销链接。'),link('登录工作台',url('account.html'),'page-link')));
    if(ids.length)grid.append(form({dataset,revision,items:await selected()}));
    else if(listId)grid.append(show(await load(listId,true),true));
    else {
      const all=await api('topics?dataset='+dataset,'GET',undefined,true);
      const tiles=el('div',null,'hub-tiles');
      for(const item of all){
        const a=link('',url('lists.html',{topic:item.id}),'list-preview');a.append(raw(el('span',item.title)));
        a.append(raw(muted(item.introduction.slice(0,100))),muted(item.followers+' 人关注 · '+date(item)));tiles.append(a);
      }
      grid.append(panel('公开专题 · '+(dataset==='demo'?'演示数据':'真实数据'),all.length?tiles:muted('这里还没有公开书单。可在检索页勾选成果，点击「建书单」编写导读。')));
    }
  }
  window.addEventListener('hashchange',()=>location.reload());
  Hub.start(start);
})();
