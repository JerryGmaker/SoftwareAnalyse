(() => {
  'use strict';
  const {root,query,url,api,link,button,primary,field,val,choose,row,panel,el,muted,ids,revision,token,paper,dataset,msg}=Hub;
  const {raw,t:ui}=Hub;
  const access={READER:'只读',EDITOR:'编辑',OWNER:'组长'};
  const tag=text=>el('span',text,'result-type');
  const date=t=>new Date(t).toLocaleString('zh-CN');
  const reload=()=>location.reload();
  const exportText=(text,title)=>PaperTools.save(new Blob([text],{type:'text/plain;charset=utf-8'}),ui(title)+'.md');
  const permissions=()=>choose('权限',{READER:'只读',EDITOR:'编辑'});
  const route=(params={})=>url('community.html',{...(ids.length?{ids,revision}:{}),...params});
  async function groups(){
    if(!token())throw Object.assign(Error('请登录后创建或加入课题组。'),{status:401});
    const teams=await api('teams?dataset='+dataset);
    const cards=el('div',null,'hub-tiles');
    const title=field('新组名称'),intro=field('简介','','area',600);
    const privacy=choose('可见范围',{PRIVATE:'私密 · 仅邀请',PUBLIC:'公开介绍 · 可申请'});
    cards.append(panel('创建课题组',title,intro,privacy,primary('创建',async()=>{
      const result=await api('teams','POST',{title:val(title),summary:val(intro),dataset,discoverable:val(privacy)==='PUBLIC'});
      location.assign(route({team:result.id}));
    })));
    for(const t of teams){
      const action=(caption,action)=>button(caption,async()=>{await api('teams/'+t.id,'POST',{action,version:t.version});reload()});
      const content=panel(t.title,row(tag(t.discoverable?'公开介绍':'私密组')),t.summary?raw(muted(t.summary)):muted('暂无简介'));
      raw(content.firstElementChild);
      if(t.state==='ACTIVE')content.append(row(tag(access[t.accessRole]),link('进入组库',route({team:t.id}),'page-link')));
      else if(t.state==='INVITED')content.append(row(action('接受邀请','ACCEPT'),action('拒绝','DECLINE')));
      else if(t.state==='PENDING')content.append(muted('加入申请待处理'));
      else content.append(action('申请加入','APPLY'));
      cards.append(content);
      if(query.get('teamId')===t.id)requestAnimationFrame(()=>content.scrollIntoView({block:'center'}));
    }
    if(ids.length)root.append(muted('已带入 '+ids.length+' 条选集。进入你管理或可编辑的课题组后确认添加。'));
    root.append(cards);
  }

  async function team(id){
    const path='teams/'+encodeURIComponent(id),t=await api(path);
    const writable=t.role!=='READER', owner=t.role==='OWNER';
    const active=t.members.filter(m=>m.state==='ACTIVE');
    const entries=t.entries, papers=t.items.filter(w=>w.id);
    const change=async(action,args={},leave=false)=>{
      await api(path,'POST',{action,version:t.version,...args});
      if(leave)location.assign(url('community.html'));else reload();
    };
    const grid=el('div',null,'hub-grid'), stack=el('div',null,'hub-stack');
    const members=panel('成员 · '+active.length);
    if(owner){
      const name=field('邀请成员的用户名','','text',80), level=permissions();
      members.append(name,level,primary('发出邀请',()=>change('INVITE',{username:val(name),access:val(level)})));
    }
    for(const m of t.members){
      const item=el('div',null,'hub-entry'), username=m.username;
      const state=m.state==='PENDING'?'申请中':m.state==='INVITED'?'已邀请':access[m.accessRole];
      item.append(row(tag(state),raw(el('strong',m.displayName))),muted('@'+username));
      const research=t.research.find(entry=>entry.username===username);
      if(research)item.append(muted('已核验 '+research.count+' 项 · '+(research.fields.join('、')||'未分类')));
      if(owner && m.accessRole!=='OWNER'){
        const opts=row();
        if(m.state==='ACTIVE'){
          const level=m.accessRole==='READER'?'EDITOR':'READER';
          opts.append(button('设为'+access[level],()=>change('ROLE',{username,access:level})),
            button('转让',()=>confirm(ui('确认向 '+username+' 转让组长？'))&&change('TRANSFER',{username})));
        }else if(m.state==='PENDING')opts.append(button('批准加入',()=>change('APPROVE',{username})));
        opts.append(button('移除',()=>confirm(ui('移除 '+username+' 的组内权限？'))&&change('REMOVE',{username})));
        item.append(opts);
      }
      members.append(item);
    }
    const intro=panel(t.title,row(tag(access[t.role]),muted('协作版本 '+t.version+' · '+(t.dataset==='demo'?'演示数据':'真实数据'))),raw(muted(t.summary)));
    raw(intro.firstElementChild);
    intro.append(muted('本组已核验成果 '+t.confirmedTotal+' 项。按当前成员公开确认的有效成果去重，研究方向取自成果学科。'));
    if(owner)members.append(button('解散课题组',async()=>{
      if(prompt(ui('将删除该组的共享资料。输入完整组名确认解散。'))!==t.title)return;
      await api(path+'?version='+t.version,'DELETE');location.replace(url('community.html'));
    }));
    else members.append(button('退出课题组',()=>confirm(ui('退出后将失去组库、附件与笔记的访问权。确认退出？'))&&change('LEAVE',{},true)));
    grid.append(members,stack);stack.append(intro);
    root.append(grid);
    if(writable && ids.length){
      const section=field('课题分类','','text',100);
      intro.append(section,primary('添加或移动所选 '+ids.length+' 条题录',async()=>{
        await api(path,'POST',{action:'ADD',version:t.version,section:val(section),workIds:ids,revision});
        location.replace(url('community.html',{dataset:t.dataset,team:id}));
      }),muted('只复制公开题录。不会共享个人笔记、标签或附件。'));
    }
    const shelf=panel('共享文献 · '+papers.length);
    if(papers.length){
      const bar=PaperTools.exportBar(async()=>{
        try{return (await api(path)).items.filter(w=>w.id)}catch(e){msg(e.message,true);return []}
      });
      bar.querySelector('button').textContent='导出组库';shelf.append(bar);
    }else shelf.append(muted('在检索页勾选文献，选择「加入课题组」带入题录。'));
    for(const w of t.items){
      const item=el('div',null,'hub-entry');
      item.append(paper(w,t.dataset));
      if(w.section)item.prepend(row(raw(tag(w.section))));
      if(w.id){
        for(const entry of entries.filter(e=>e.workId===w.id&&e.entryKind==='NOTE'))item.append(raw(el('blockquote',entry.actor+' · '+entry.content)));
        if(writable){
          const note=field('组内批注','','area',5000);
          const privateNotes=el('div',null,'hub-stack');
          const copy=button('选择私人笔记副本',async()=>{
            const lab=await api('me/lab');
            const local=new Set(lab.items.filter(x=>x.workId===w.id).map(x=>x.id));
            const source=lab.notes.filter(n=>local.has(n.entryId));
            privateNotes.replaceChildren(muted(source.length?'只在本机预览，发布后组员可查看副本。':'该文章暂无私人笔记。'));
            for(const n of source){
              const text=Object.values(n.fields).filter(Boolean).join('\n');
              const preview=field('待分享副本 · '+date(n.updatedAt),text,'area',5000);
              privateNotes.append(preview,button('确认发布这一条副本',()=>{
                if(val(preview).length>5000)throw Error('请先精简至 5,000 字以内。');
                if(confirm(ui('将编辑后的这条笔记复制到「'+t.title+'」？私人笔记后续修改或删除不会更改组内副本。')))
                  return change('NOTE',{workId:w.id,content:val(preview)});
              }));
            }
            privateNotes.append(button('收起私人笔记',()=>privateNotes.replaceChildren()));
          });
          item.append(note,row(button('发布批注',()=>change('NOTE',{workId:w.id,content:val(note)})),copy),privateNotes);
        }
        item.append(window.researchFiles(w.id,id,!writable));
      }
      shelf.append(item);
    }
    const tasks=panel('阅读任务与组会');
    const assignees=Object.fromEntries(active.map(m=>[m.username,m.displayName+' · '+m.username]));
    if(writable){
      if(papers.length){
        const target=choose('文献',Object.fromEntries(papers.map(w=>[w.id,w.title])));
        const person=choose('负责人',assignees),due=field('截止日期','','date'),what=field('阅读任务','','text',500);
        raw(target.input);raw(person.input);
        tasks.append(target,row(person,due),what,primary('分配任务',()=>change('TASK',{workId:val(target),username:val(person),due:val(due),content:val(what)})));
      }
      const entry=field('会议内容','','area',5000);
      tasks.append(entry,row(button('保存议程',()=>change('AGENDA',{content:val(entry)})),button('记录纪要',()=>change('MEETING',{content:val(entry)}))));
    }
    const kinds={TASK:'阅读任务',AGENDA:'议程',MEETING:'纪要',CHANGE:'组库变更',NOTE:'批注'};
    function line(e,exporting=false){
      const title=papers.find(w=>w.id===e.workId)?.title;
      const parts=[kinds[e.entryKind],title,e.content,e.assignee,e.dueDate,e.entryKind==='TASK'?(e.completed?'已完成':'待完成'):null];
      const line=exporting?[]:el('p',null,'hub-copy');
      parts.forEach((value,i)=>{
        if(!value)return;
        const localize=i===0||i===5||i===2&&e.entryKind==='CHANGE';
        if(exporting){line.push(localize?ui(value):value);return;}
        if(line.childNodes.length)line.append(' · ');
        line.append(localize?el('span',value):raw(el('span',value)));
      });
      return exporting?line.join(' · '):line;
    }
    if(entries.length)tasks.append(button('生成组会议程与阅读清单',async()=>{
      const current=await api(path);
      const lines=current.entries.filter(e=>e.entryKind!=='NOTE').map(e=>'- '+line(e,true));
      exportText(['# '+t.title,ui('## 议程与任务'),...lines,ui('## 阅读清单'),...current.items.filter(w=>w.id).map(w=>'- '+w.title)].join('\n'), '组会清单');
    }));
    const me=await api('auth/me');
    for(const e of entries.filter(e=>e.entryKind!=='NOTE')){
      const item=el('div',null,'hub-entry');
      item.append(muted(date(e.createdAt)+' · '+e.actor),line(e));
      if(e.entryKind==='TASK' && e.assignee===me.username && !e.completed)item.append(button('标记完成',()=>change('DONE',{entryId:e.id})));
      tasks.append(item);
    }
    stack.append(shelf,tasks);
  }
  async function forum(){
    const workId=ids[0]||query.get('work')||null;
    const postId=query.get('postId');
    const list=await api('forum?'+new URLSearchParams({dataset,...(workId?{workId}:{}),...(postId?{postId}:{})}));
    if(token()){
      const title=field('问题或主题'), body=field('公开正文','','area',4000);
      root.append(panel(workId?'围绕这篇成果提问':'发表学术问题',title,body,
        primary('发布到讨论区',async()=>{
          await api('forum','POST',{topic:val(title),body:val(body),dataset,workId});reload();
        })));
    }
    const posts=panel('最近讨论');
    if(postId&&!list.some(p=>p.id===postId))posts.append(muted('这条讨论已不可见。'));
    if(!list.length)posts.append(muted('尚无讨论。请登录后发起学术问题。'));
    for(const p of list){
      const entry=el('article',null,'hub-entry');
      posts.append(entry);
      if(p.id===query.get('postId')){
        entry.tabIndex=-1;
        requestAnimationFrame(()=>{entry.focus();entry.scrollIntoView({block:'center'})});
      }
      if(p.state!=='LIVE'){entry.append(muted('该内容已删除或隐藏'));continue}
      const parent=list.find(a=>a.id===p.parentId);
      const title=row(tag(p.parentId?'回复':'主题'),raw(el('h3',p.topic)));
      if(p.parentId)title.append(link('查看上文',route({forum:1,postId:p.parentId}),'page-link'));
      if(parent?.answerId===p.id)title.append(tag('已采纳'));
      entry.append(title,muted(p.author+' · '+date(p.editedAt)+(p.editedAt!==p.createdAt?' · 已编辑':'')),raw(el('p',p.body,'hub-copy')));
      if(p.workId)entry.append(link('查看讨论的成果',url('./',{work:p.workId})));
      if(!token())continue;
      const act=async(action,text)=>{await api('forum/posts/'+p.id,'POST',{action,text});reload()};
      const edit=(label,initial,run)=>button(label,()=>{
        const input=field(label,initial,'area',4000);
        const box=row(input,primary('提交',()=>run(val(input))),button('取消',()=>box.remove()));
        entry.append(box);input.input.focus();
      });
      const tools=row(button((p.voted?'取消推荐':'推荐')+' · '+p.votes,()=>act('VOTE')),edit('回复','',async body=>{
        await api('forum','POST',{topic:p.topic,parent:p.id,dataset,body});reload();
      }));
      if(p.mine)tools.append(edit('编辑',p.body,text=>act('EDIT',text)),button('删除',()=>confirm(ui('删除这条内容？'))&&act('DELETE')));
      else {
        tools.append(edit('举报','',text=>act('REPORT',text)),button('屏蔽',()=>confirm(ui('屏蔽此人并隐藏双方讨论？'))&&act('BLOCK')));
        if(parent?.mine)tools.append(button('采纳',()=>act('ACCEPT')));
      }
      entry.append(tools);
    }
    root.append(posts);
  }
  async function cases(){
    const mine=await api('forum/cases');
    const status={OPEN:'待处理',APPEAL:'申诉中',DISMISS:'未采纳',HIDE:'已隐藏',RESTRICT:'已限制互动',RESTORE:'已恢复',UPHELD:'维持原处理'};
    const box=panel('举报与申诉');
    if(!mine.cases.length)box.append(muted('暂无处理记录。'));
    const act=async(id,action,note)=>{await api('forum/cases/'+id,'POST',{action,text:val(note)});reload()};
    for(const c of mine.cases){
      const item=row(tag(status[c.state]),muted(date(c.filedAt)+' · '+(c.perspective==='AUTHOR'?'我的内容':'我的举报')));
      item.append(c.topic?raw(muted(c.topic)):muted('讨论已隐藏或删除'));
      if(c.perspective==='AUTHOR' && ['HIDE','RESTRICT'].includes(c.state)){
        const note=field('申诉依据','','text',1000);
        item.append(note,button('提交申诉',()=>act(c.id,'APPEAL',note)));
      }
      box.append(item);
    }
    const blocked=panel('已屏蔽的用户');
    if(!mine.blocked.length)blocked.append(muted('暂无屏蔽。'));
    for(const u of mine.blocked)blocked.append(row(raw(muted(u.displayName)),button('取消屏蔽',async()=>{await api('forum/blocks/'+u.targetId,'DELETE');reload()})));
    root.append(box,blocked);
    if(mine.moderator){
      const queue=await api('forum/moderation');
      const review=panel('管理员复核');
      if(!queue.pending.length)review.append(muted('队列已清空。'));
      for(const c of queue.pending){
        const basis=field('处理依据','','area',4000);
        const opts=row();
        for(const action of c.state==='OPEN'?['DISMISS','HIDE','RESTRICT']:['RESTORE','UPHELD'])
          opts.append(button(status[action],()=>act(c.id,action,basis)));
        review.append(raw(el('blockquote',c.evidence)),row(muted('举报理由'),raw(muted(c.reason))),raw(muted(c.appeal)),basis,opts);
      }
      review.append(el('h3','处理日志'));
      for(const r of queue.audit)review.append(muted([date(r.happenedAt),status[r.decision],r.basis,r.actorId].join(' · ')));
      root.append(review);
    }
  }
  async function feed(){
    const all=await api('topics?dataset='+dataset,'GET',undefined,true);
    const latest=await api('works?'+new URLSearchParams({dataset,sort:'year',type:'PAPER',size:10}),'GET',undefined,true);
    const links=panel('热门专题',row(link('全部专题',url('lists.html'),'page-link'),link('下载榜与研究热词',url('./')+'#trends','page-link')));
    for(const t of all.slice(0,8))links.append(raw(link(t.title,url('lists.html',{topic:t.id}),'list-preview')));
    if(!all.length)links.append(muted('还没有公开专题。'));
    const grid=el('div',null,'hub-tiles');
    const recent=panel('关注动态',link(token()?'查看全部消息':'登录查看关注动态',url('account.html')+'#inbox','page-link'));
    grid.append(recent,links,panel('最新论文',...latest.items.map(w=>paper(w,dataset,latest.revision))));
    root.append(grid);
    const trends=panel('近 7 天热词与下载',muted('按本站请求次数统计，下载请求不能代表已完成下载。'));
    grid.append(trends);
    try{
      const data=await api('trends?dataset='+dataset+'&days=7','GET',undefined,true);
      for(const item of [...data.keywords.slice(0,6),...data.downloads.slice(0,5)]){
        trends.append(row(raw(link(item.term||item.title,url('./',item.term?{q:item.term}:{work:item.id}))),muted(item.requests+' 次')));
      }
      if(!data.keywords.length&&!data.downloads.length)trends.append(muted('当前暂无达到展示条件的记录。'));
    }catch{trends.append(muted('暂时无法读取榜单。'))}
    if(token()){
      try{
        const data=await api('me/inbox?dataset='+dataset+'&activity=true');
        for(const item of data.items.slice(0,8)){
          const target=new URL(item.href,location.href);
          if(target.origin!==location.origin||!target.pathname.startsWith(new URL('./',location.href).pathname))continue;
          const section=el('div',null,'hub-entry');
          section.append(link(item.title,target.href),muted(date(item.createdAt)));
          if(item.reasons?.length)section.append(raw(muted(item.reasons.join('、'))));
          recent.append(section);
        }
        if(!data.items.length)recent.append(muted('本库还没有可见的关注动态。'));
      }catch{recent.append(muted('暂时无法读取动态，请前往消息中心重试。'))}
      const recommended=panel('为你推荐');
      grid.append(recommended);
      try{
        const data=await api('me/search-feed?dataset='+dataset+'&revision='+latest.revision);
        for(const item of data.items)recommended.append(paper(item,dataset,latest.revision),muted(item.reason||'最新发表'));
        if(!data.items.length)recommended.append(muted('当前没有可推荐的论文。'));
      }catch{recommended.append(muted('暂时无法读取推荐。'))}
    }
  }
  Hub.start(async()=>{
    const tabs=el('nav',null,'hub-tabs');
    const mode=['forum','cases','feed','teams'].find(k=>query.has(k))||(!token()&&!ids.length&&!query.has('team')?'feed':'teams');
    for(const [k,name] of Object.entries({teams:'我的课题组',forum:'学术问答',cases:'举报与屏蔽',feed:'社区动态'})){
      const a=link(name,route({[k]:1}));if(k===mode)a.setAttribute('aria-current','page');tabs.append(a);
    }
    root.replaceChildren(tabs);
    if(query.has('team'))await team(query.get('team'));
    else await ({forum,cases,feed,teams:groups})[mode]();
  });
})();
