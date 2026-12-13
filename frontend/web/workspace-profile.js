import {uiText,original,literal,inline,node,button,controls,link,field,form,params,disclosure} from './ui.js';
import {action,send,muted,date,download,secret,block} from './workspace-tools.js';

const privacy='/api/me/privacy';
const emailField=()=>field('邮箱','email',{type:'email',required:true,maxLength:254});
const codeField=()=>field('邮件中的一次性凭证','code',{required:true,maxLength:100});
const channelOff='此站点未启用邮件服务，邮箱验证、密码找回和邮件提醒暂不可用。';

export function mountRecovery(details,request) {
  const content=details.querySelector('div');
  details.ontoggle=async()=>{
    if (!details.open) return;
    try {
      const channels=await request('/api/auth/channels');
      if (!channels.mail) {content.replaceChildren(muted(channelOff));return;}
      const message=muted('');message.setAttribute('role','status');
      content.replaceChildren(form([emailField()],'发送找回邮件',async values=>{
        await request('/api/auth/recovery/start',{method:'POST',body:Object.fromEntries(values)});
        message.textContent='若该邮箱已验证，请在 15 分钟内使用邮件中的凭证。';
      },message),form([codeField(),secret('新密码（12–128 位）','replacement')],'重置密码',async(values,editor)=>{
        await request('/api/auth/recovery/finish',{method:'POST',body:Object.fromEntries(values)});
        editor.reset();message.textContent='重置成功，请重新登录。';
      },message),message);
    } catch(error) {content.replaceChildren(muted(error.message));}
  };
}

export async function mountPrivacy(host,view) {
  const {api,status,clearSession}=view;
  const current=await api(privacy);
  const reload=async text=>{await mountPrivacy(host,view);status.textContent=text;};
  const devices=block('登录设备',muted('浏览器信息由设备提供，仅供识别。'));
  for (const row of current.devices) {
    const line=node('div',null,'device-row');
    line.append(node('strong',row.isCurrent?'当前设备':'其他设备'),muted(row.device||'未知设备'),muted('登录 '+date(row.issuedAt)+' · 到期 '+date(row.expiresAt)));
    devices.append(line);
  }
  devices.append(action(view,'退出其他设备',async()=>{
    if (!confirm(uiText('仅保留当前登录设备？'))) return;
    await send(view,privacy+'/signout-others');await reload('已退出其他设备。');
  }));
  const change=form([secret('当前密码','password'),secret('新密码（12–128 位）','replacement')],'修改密码并退出',async values=>{
    await send(view,privacy+'/password',Object.fromEntries(values));
    clearSession('密码已修改，请重新登录。');
  },status);
  const mail=block('邮箱与提醒');
  if (current.contact.email) {
    const digest=field('邮件频率','frequency',{options:{OFF:'关闭',INSTANT:'即时',DAILY:'每日',WEEKLY:'每周'},value:current.contact.digest});
    mail.append(muted(current.contact.email+' · 已验证'),form([digest],'保存提醒偏好',async values=>{
      await send(view,privacy+'/digest',Object.fromEntries(values));status.textContent='已更新。';
    },status));
  }
  if (current.mail) {
    const bind=node('div');
    bind.append(form([emailField(),secret('当前密码','password')],'发送验证邮件',async(values,editor)=>{
      await send(view,privacy+'/verify-request',Object.fromEntries(values));
      editor.elements.password.value='';status.textContent='请在 15 分钟内使用邮件中的凭证。';
    },status),form([codeField()],'验证邮箱',async values=>{
      await send(view,privacy+'/verify',Object.fromEntries(values));await reload('邮箱已验证。');
    },status));
    mail.append(disclosure('验证或更换邮箱',bind));
  } else mail.append(muted(channelOff));
  const exportData=action(view,'导出个人数据',async()=>{
    const data=await api(privacy+'/export');
    download('个人数据.json',JSON.stringify(data,null,2));
  });
  const clear=action(view,'清空检索与阅读记录',async()=>{
    if(!confirm(uiText('清空检索与阅读历史？不会删除收藏、私人笔记、计划与检索订阅。'))) return;
    await send(view,'/api/me/library/clear',{section:'search'});
    await send(view,'/api/me/library/clear',{section:'reading'});status.textContent='历史已清空。';
  });
  const data=block('个人数据',controls(exportData,clear));
  if(view.user.role!=='ADMIN') {
    const close=form([muted('将退出所有设备，清理私人资料、笔记、收藏、订阅和履历，解除本人门户与成果关联。公共成果、共同作者的贡献、审核材料和审计记录会保留。操作不可撤销。'),
      secret('当前密码','password'),field('输入「确认注销」','confirmation',{required:true})],'永久注销账号',async values=>{
      const phrase=document.documentElement.lang==='en'?'DELETE':'确认注销';
      if (values.get('confirmation')!==phrase) throw Error('输入「确认注销」');
      if (!confirm(uiText('确认永久注销？请先完成个人数据导出。'))) return;
      values.set('confirmation','确认注销');
      await send(view,privacy+'/close',Object.fromEntries(values));clearSession('账号已注销。');
    },status);
    data.append(disclosure('注销账号',close));
  }
  host.replaceChildren(devices,block('修改密码',change),mail,data);
}

const labels={avatar:'头像 HTTPS 地址',aliases:'姓名别名',education:'教育经历',employment:'工作经历及任职时间',affiliation:'现任机构',interests:'研究方向',github:'GitHub 主页'};
const shared={aboutMe:'个人简介',websites:'个人网站',orcid:'手填 ORCID',verifiedOrcid:'已授权 ORCID'};
const types={PAPER:'论文',PROJECT:'科研项目',PATENT:'专利',AWARD:'获奖'};
const cardUrl=id=>'account.html?'+params({scholar:id})+'#card';
export async function mountResume(host,view) {
  const {api,status,user}=view;
  const data=await api('/api/me/resume');
  const summary=block('科研身份',muted([user.role==='RESEARCHER'?'平台已核验科研人员身份':'尚未核验科研人员身份',
    '手填 ORCID '+(user.orcid||'未填写'),'授权绑定 '+(data.verifiedOrcid||'未绑定')].join(' · ')));
  const tools=controls(link('编辑个人资料','#profile'),link('申请与审核','#workspace'),link('申诉反馈','#feedback'));
  if (data.verifiedOrcid) tools.append(action(view,'解除 ORCID 绑定',async()=>{
    if(!confirm(uiText('解除授权绑定？手填编号与平台审核状态不受影响。'))) return;
    await api('/api/me/orcid',{method:'DELETE'});await mountResume(host,view);
  }));
  else if (data.oauth) tools.append(action(view,'ORCID 授权',async()=>{location.href=(await send(view,'/api/me/orcid/start')).href;}));
  else summary.append(muted('本站未配置 ORCID 授权，可通过平台申请核验。'));
  summary.append(tools);
  const inputs=Object.entries(labels).map(([key,label])=>field(label,key,{type:['education','employment'].includes(key)?'textarea':['avatar','github'].includes(key)?'url':'text',maxLength:2000,value:data.fields[key]}));
  const visibility=block('名片可见内容',muted('未勾选的字段仅自己可见。公开名片使用已认领的学者姓名，保留原公开署名。'));
  for (const [key,label] of Object.entries({...labels,...shared})) visibility.append(field('公开'+label,'visible-'+key,{type:'checkbox',value:data.visible.includes(key)}));
  const pins=block('代表作 · 最多 5 项');
  for(const work of data.works) pins.append(original(field(work.title,'pin-'+work.id,{type:'checkbox',value:data.pinned.includes(work.id)})));
  if (!data.works.length) pins.append(muted('确认贡献后可选择代表作。'));
  const published=field('公开学术名片','published',{type:'checkbox',value:data.published});
  if (!user.scholarId) published.querySelector('input').disabled=true;
  const editor=form([...inputs,visibility,pins,published],'保存履历与可见范围',async values=>{
    const fields=Object.fromEntries(Object.keys(labels).map(k=>[k,values.get(k).trim()]));
    const visible=Object.keys({...labels,...shared}).filter(key=>values.has('visible-'+key));
    const pinned=data.works.map(w=>w.id).filter(id=>values.has('pin-'+id));
    await send(view,'/api/me/resume',{fields,visible,pinned,published:values.has('published')});
    await mountResume(host,view);status.textContent='已保存。';
  },status);
  editor.classList.add('desk-fields');
  host.replaceChildren(summary);
  if (!user.scholarId) host.append(muted('认领学者门户后可公开名片。'));
  else if (data.published) host.append(controls(link('预览访客视图与导出简历',cardUrl(user.scholarId))));
  host.append(editor);
}

export async function publicCard(host,api,id) {
  host.replaceChildren(muted('正在读取公开名片…'));
  try {
    const card=await api('/api/research-card/'+encodeURIComponent(id));
    const data=card.fields;
    const dataset=card.simulated?'demo':'real';
    const head=node('div',null,'desk-heading');
    if (data.avatar) {
      const image=node('img');image.src=data.avatar;image.alt='';image.referrerPolicy='no-referrer';image.width=72;image.height=72;
      head.append(image);
    }
    const title=node('div');
    title.append(original(node('h1',card.name)),inline(muted(),[data.affiliation&&literal(data.affiliation),data.interests&&literal(data.interests),card.simulated?'演示数据':'公开名片']));
    const qr=node('img');qr.alt='本页二维码';qr.width=108;qr.height=108;qr.src='/api/qr?'+params({url:new URL(cardUrl(id),location.href).href});
    head.append(title,qr);
    host.replaceChildren(head,controls(
      link('关注新成果','account.html?'+params({dataset,query:params({dataset,scholar:id})})+'#subscriptions'),
      link('查看合作图谱','directory.html?'+params({dataset,view:'network',scholar:id})),
      link('查看学者门户','directory.html?'+params({dataset,view:'scholar',id})),
      button('导出简历 · 打印或 PDF',()=>window.print())));
    for (const [key,label] of Object.entries({...shared,...labels})) {
      if (!data[key]||['avatar','affiliation','interests'].includes(key)) continue;
      if(key==='websites') {
        if (data.websites.length) host.append(controls(...data.websites.map(site=>original(link(site.label,site.url)))));
      } else if(key==='github') host.append(link('GitHub',data.github));
      else host.append(block(label,original(node('p',data[key]))));
    }
    const annual=new Map();
    const years=[...new Set(card.works.map(work=>work.year).filter(Boolean))].sort((a,b)=>b-a);
    const year=field('发表年份','year',{options:{'':'全部年份'}});
    const chooseYear=year.querySelector('select');
    for (const value of years) chooseYear.add(new Option(value,value));
    const kind=field('成果类型','type',{options:{'':'全部类型',...types}});
    const subjects=new Map();
    for (const row of card.subjects||[]) {
      if (!subjects.has(row.fieldName)) subjects.set(row.fieldName,new Set());
      subjects.get(row.fieldName).add(row.workId);
    }
    const subject=field('研究领域','subject',{options:{'':'全部领域'}});
    const chooseSubject=subject.querySelector('select');
    const subjectCounts=[...subjects].sort((a,b)=>b[1].size-a[1].size);
    for (const [label,records] of subjectCounts) chooseSubject.add(new Option(label+' ('+records.size+')',label));
    const timeline=node('div');
    const render=()=>{
      const selected=kind.querySelector('select').value;
      const items=card.works.filter(w=>(!selected||w.type===selected)&&(!chooseYear.value||String(w.year)===chooseYear.value)&&
        (!chooseSubject.value||subjects.get(chooseSubject.value)?.has(w.id)));
      items.sort((a,b)=>Number(b.pinned)-Number(a.pinned));
      timeline.replaceChildren();
      for (const work of items) {
        const item=node('article',null,'lab-record');
        item.append(original(link(work.title,'./?'+params({dataset,work:work.id}))),
          inline(muted(),[work.pinned?'代表作':'',types[work.type],work.year||'年份未知',work.venue&&literal(work.venue),work.lifecycleState==='RETRACTED'?'已撤回或失效':'',
            work.citationCount==null?'引用未知':'引用 '+work.citationCount]));
        timeline.append(item);
      }
      if (!items.length) timeline.append(muted('暂无符合条件的已确认成果。'));
    };
    year.onchange=kind.onchange=subject.onchange=render;render();
    function drillDown(yearValue,fieldValue) {
      chooseYear.value=yearValue;chooseSubject.value=fieldValue;kind.querySelector('select').value='';
      render();timeline.scrollIntoView({block:'start'});
      timeline.querySelector('a')?.focus({preventScroll:true});
    }
    for (const work of card.works) if (work.year) {
      const group=annual.get(work.year)||{total:0,citations:0,known:0};
      group.total++;
      if (work.citationCount!=null) {group.citations+=work.citationCount;group.known++;}
      annual.set(work.year,group);
    }
    const chart=controls();
    for (const value of years) {
      const group=annual.get(value);
      chart.append(button(value+' 年 · '+group.total+' 项 · '+(group.known?'已知引用 '+group.citations+'（'+group.known+' 项）':'引用未知'),()=>{
        drillDown(String(value),'');
      }));
    }
    if (subjectCounts.length) {
      const covered=new Set((card.subjects||[]).map(row=>row.workId)).size;
      host.append(block('研究领域',muted('已收录领域的成果 '+covered+' / '+card.works.length+'，同一成果可属于多个领域。'),
        controls(...subjectCounts.slice(0,12).map(([label,items])=>button(label+' · '+items.size,()=>drillDown('',label))))));
    }
    if (card.works.length) {
      const updates=[...card.works].sort((a,b)=>b.revision-a.revision).slice(0,5);
      host.append(block('最近更新',muted('按目录版本列出最近新增或修订的已确认成果。'),
        ...updates.map(w=>controls(muted('R'+w.revision),original(link(w.title,'./?'+params({dataset,work:w.id})))))));
    }
    if (card.people.length) host.append(block('共同作者',controls(...card.people.map(person=>link(person.name+' · '+person.total+' 项',
      'directory.html?'+params({dataset,view:'scholar',id:person.scholarId}))))));
    const updates=node('div');
    for (const change of card.citationChanges || []) {
      const work=card.works.find(w=>w.id===change.id);
      if (!work) continue;
      updates.append(controls(original(link(work.title,'./?'+params({dataset,work:work.id,revision:change.revision}))),
        muted('R'+change.revision+' · '+change.citationSource+' · '+change.priorCount+' → '+change.citationCount+' 次')));
    }
    host.append(block('引用变化',muted(updates.childElementCount
      ?'同一来源最近 20 条引用数变动。点击题名可查看当时的目录版本。'
      :'尚无可比较的同源引用变动。需至少两次保留的目录记录。'),updates));
    host.append(block('已确认成果',muted('按发表年汇总当前可见的引用，仅包含已核验贡献，不推算缺失数据。'),chart,
      controls(year,kind,...(subjects.size?[subject]:[])),timeline));
  } catch(error) {
    host.replaceChildren(muted(error.status===404?'未发布公开名片，或门户关联已解除。':error.message),link('查看学者目录','directory.html'));
  }
}
