import {node, link, button, field, controls, facts, paging, form, params, publicRequest, identifier as id, disclosure} from './ui.js';
import {mountNetwork} from './network.js';
import {mountFeedback} from './feedback.js';

const body = document.querySelector('#directory-body');
const status = document.querySelector('#directory-status');
const title = document.querySelector('#directory-title');
const hint = document.querySelector('#directory-hint');
const context = document.querySelector('#directory-context');
const nav = document.querySelector('#directory-nav');
let activeRequest;

const modes = {scholars:'学者目录', institutions:'机构目录', network:'共著网络', resolve:'DOI 解析', feedback:'数据反馈'};
const datasets = {real:'真实数据', demo:'演示数据'};
const labels = {PAPER:'论文', PATENT:'授权专利', PROJECT:'科研项目', AWARD:'获奖成果'};
const orgLabels = {ACTIVE:'使用中', DISABLED:'已停用', MERGED:'已合并'};
const descriptions = {
  scholars:'按姓名、机构或研究领域查找学者',
  institutions:'查找机构、历史名称与关联学者',
  network:'从共同署名的论文探索学者之间的联系',
  resolve:'从唯一标识定位论文与出版方页面',
  feedback:'提交资料修订建议，跟踪处理进度'
};
const glyphs = {
  scholars:'M15 20v-2a5 5 0 0 0-5-5H8a5 5 0 0 0-5 5v2 M9 3a3.5 3.5 0 1 0 0 7 3.5 3.5 0 1 0 0-7 M15 3.5a3.5 3.5 0 0 1 0 6.5 M17 13.5a5 5 0 0 1 4 5V20',
  institutions:'M3 9h18L12 3 3 9Z M5 12v5m5-5v5m4-5v5m5-5v5 M3 20h18',
  network:'M12 2a3 3 0 1 0 0 6 3 3 0 1 0 0-6 M5 15a3 3 0 1 0 0 6 3 3 0 1 0 0-6 M19 15a3 3 0 1 0 0 6 3 3 0 1 0 0-6 M10.5 8l-4 7m7-7 4 7M8 18h8',
  resolve:'M14 6l1-1a4 4 0 1 1 5 6l-4 4a4 4 0 0 1-6 0 M10 18l-1 1a4 4 0 1 1-5-6l4-4a4 4 0 0 1 6 0',
  feedback:'M4 4h16a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H9l-5 4v-4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1Z M8 9h8m-8 4h5',
  search:'M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0 M16 16l5 5',
  arrow:'M5 19 19 5M6 5h13v13',
  reset:'M3 5v6h6M3 11a9 9 0 1 1 2 7',
  filters:'M3 6h4m4 0h10M3 12h10m4 0h4M3 18h6m4 0h8M9 4a2 2 0 1 0 0 4 2 2 0 1 0 0-4M15 10a2 2 0 1 0 0 4 2 2 0 1 0 0-4M11 16a2 2 0 1 0 0 4 2 2 0 1 0 0-4',
  minus:'M5 12h14',
  plus:'M5 12h14M12 5v14',
  fit:'M3 9V5q0-2 2-2h4m6 0h4q2 0 2 2v4M3 15v4q0 2 2 2h4m6 0h4q2 0 2-2v-4M9 12h6m-3-3v6',
  expand:'M14 4h6v6M20 4l-7 7M10 20H4v-6m0 6 7-7',
  layers:'m3 7 9-5 9 5-9 5-9-5Zm0 5 9 5 9-5M3 17l9 5 9-5',
  path:'M6 6h10a4 4 0 1 1 0 8H8a3 3 0 1 0 0 6h8M3 6a2 2 0 1 0 4 0 2 2 0 1 0-4 0M16 20a2 2 0 1 0 4 0 2 2 0 1 0-4 0',
  paper:'M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8ZM14 2v6h6M8 13h8M8 17h5',
  close:'M5 5l14 14M19 5 5 19'
};
function icon(kind) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns,'svg');
  svg.setAttribute('viewBox','0 0 24 24');
  svg.setAttribute('aria-hidden','true');
  const path = document.createElementNS(ns,'path');
  path.setAttribute('d',glyphs[kind]);
  svg.append(path);
  return svg;
}
function compact(label,placeholder) {
  const control = label.lastElementChild;
  label.firstChild.replaceWith(node('span',label.firstChild.textContent,'sr-only'));
  if (placeholder) control.placeholder = placeholder;
  return label;
}
function href(values) { return 'directory.html?' + params(values); }
function go(values) {
  history.pushState(null, '', href(values));
  render();
  title.focus({preventScroll:true});
  if (title.getBoundingClientRect().top < 0) nav.scrollIntoView({block:'start'});
}
function detailUrl(item, scope) {
  return './?' + params({work:item.id, dataset:scope.dataset, revision:scope.revision});
}
function outbound(label, raw) {
  try {
    const url = new URL(raw);
    if (['https:','http:'].includes(url.protocol) && !url.username && !url.password) {
      const a = link(label,url.href);
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      return a;
    }
  } catch { /* Only web URLs become links. */ }
  return node('span',label);
}
function syncNavigation(dataset) {
  for (const item of document.querySelectorAll('[data-catalog-nav],#directory-nav a')) {
    const url = new URL(item.href);
    if (dataset === 'demo') url.searchParams.set('dataset','demo');
    else url.searchParams.delete('dataset');
    item.href = url.href;
  }
}
function showContext(dataset, revision) {
  context.replaceChildren();
  if (dataset) {
    syncNavigation(dataset);
    context.append(node('span',datasets[dataset],'directory-dataset'));
  }
  if (revision != null) {
    const version = node('span','R' + revision);
    version.title = '目录版本 ' + revision;
    context.append(version);
  }
}
function empty(title, text, ...actions) {
  const box = node('section',null,'directory-empty');
  box.append(icon('scholars'),node('h3',title),node('p',text));
  if (actions.length) box.append(controls(...actions));
  return box;
}
function filterForm(state) {
  const people = state.view === 'scholars';
  const query = field('名称或编号', 'q', {type:'search',value:state.q,maxLength:people ? 80 : 200});
  query.lastElementChild.placeholder = people ? '输入姓名、别名或学者编号' : '输入机构名称、编号、别名或 ROR';
  const selector = people ? field('数据目录','dataset',{value:state.dataset,options:datasets})
    : field('机构状态','state',{value:state.state,options:{all:'全部状态',active:'使用中',disabled:'已停用'}});
  const filter = form([compact(query),compact(selector)], '查找', (values, operation) => {
    const selection = Object.fromEntries(values);
    selection.q = selection.q.trim();
    if (people) {
      selection.institution = selection.institution.trim();
      selection.field = selection.field.trim();
      selection.includeDescendants = String(operation.elements.includeDescendants.checked);
    }
    go({view:state.view,dataset:state.dataset,...selection});
  }, status);
  filter.classList.add('directory-filter','directory-surface');
  filter.querySelector('button').prepend(icon('search'));
  const reset = link('重置',href({view:state.view,dataset:state.dataset}));
  reset.className = 'dir-text-link';
  reset.prepend(icon('reset'));
  filter.append(reset);
  if (people) {
    const institution = field('当前机构编号','institution',{value:state.institution,maxLength:80});
    institution.lastElementChild.placeholder = '可从机构目录查找';
    const domains = field('研究领域','field',{value:state.field,maxLength:100});
    domains.lastElementChild.placeholder = '完整领域名称';
    const advanced = disclosure('更多筛选',controls(institution,domains,
      field('领域范围','fieldScope',{value:state.fieldScope,options:{profile:'学者登记领域',outcomes:'署名成果领域'}}),
      field('包含下级领域','includeDescendants',{type:'checkbox',value:state.includeDescendants !== 'false'})));
    advanced.firstChild.prepend(icon('filters'));
    advanced.open = Boolean(state.institution || state.field || state.fieldScope === 'outcomes' || state.includeDescendants === 'false');
    filter.append(advanced);
  }
  return filter;
}
function directoryCard(row, scope, people) {
  const card = node('article',null,'directory-entry');
  const avatar = node('span',null,'directory-avatar');
  avatar.setAttribute('aria-hidden','true');
  if (people) avatar.textContent = Array.from(row.name.trim())[0] || '—';
  else avatar.append(icon('institutions'));
  const identity = node('div',null,'entry-identity');
  const details = node('div');
  const name = node('h3',row.name);
  name.translate = false;
  const label = [row.id,people ? row.claimed && '已认领' : orgLabels[row.state],row.country].filter(Boolean).join(' · ');
  details.append(name,node('p',label));
  identity.append(avatar,details);
  card.append(identity);
  const meta = node('div',null,'entry-meta');
  if (people) {
    const org = node('p',row.institutionName || '暂未登记机构','entry-affiliation');
    org.prepend(icon('institutions'));
    meta.append(org);
    if (row.researchFields?.length) meta.append(node('p',row.researchFields.join('、'),'entry-fields'));
    if (row.exampleWork) {
      const credit = node('p',null,'entry-fields');
      const paper = node('bdi',row.exampleWork);
      paper.translate = false;
      credit.append(node('span','署名成果'),' · ',paper);
      meta.append(credit);
    }
  } else if (row.englishName || row.rorId) meta.append(node('p',row.englishName || 'ROR ' + row.rorId,'entry-affiliation'));
  card.append(meta);
  const primary = link(people ? '查看学者门户' : '查看机构资料',href({...scope,view:people ? 'scholar' : 'institution',id:row.id}));
  primary.className = 'dir-text-link';
  primary.append(icon('arrow'));
  const secondary = people ? link('查看合作',href({...scope,view:'network',scholar:row.id}))
    : link('查找当前学者',href({...scope,view:'scholars',institution:row.id}));
  secondary.className = 'dir-secondary-link';
  secondary.prepend(icon(people ? 'network' : 'scholars'));
  card.append(controls(secondary,primary));
  return card;
}
async function directory(state, api, signal) {
  const {view, q, dataset, revision, institution, field:domain, fieldScope, includeDescendants, state:orgState, page = 0} = state;
  const people = view === 'scholars';
  body.append(filterForm(state));
  const result = await api('/api/' + view + '?' + params(people
    ? {q, dataset, revision, institution, field:domain, fieldScope, includeDescendants, page, size:20}
    : {q, state:orgState, revision, page, size:20}));
  if (signal.aborted) return;
  const scope = {dataset,revision:result.revision};
  showContext(people ? dataset : null,result.revision);
  if (!result.items.length) {
    const reset = link('清除筛选',href({view,dataset}));
    const filtered = Boolean(q || institution || domain || orgState && orgState !== 'all');
    if (result.page > 0) body.append(empty('此页没有记录','请回到第一页查看当前范围。',
      button('回到第一页',() => go({...state,page:0}))));
    else if (filtered) body.append(empty('没有符合条件的' + (people ? '学者' : '机构'),'可缩短名称或放宽筛选范围。',reset));
    else if (people && dataset === 'real') body.append(empty('真实目录暂无学者资料',
      '论文可在成果检索中查看，也可进入演示目录探索学者与合作关系。',
      link('浏览演示学者',href({view,dataset:'demo'})),link('体验合作图谱',href({view:'network',dataset:'demo'})),link('检索成果','./')));
    else body.append(empty(people ? '暂无学者资料' : '暂无机构资料','可切换目录，或稍后重新载入。',button('重新载入',render)));
    return;
  }
  const heading = node('div',null,'directory-results-heading');
  heading.append(node('h2',people ? '学者列表' : '机构列表'),node('span',result.total.toLocaleString('zh-CN') + (people ? ' 位' : ' 家')));
  if (people) {
    const explore = link('探索共著网络',href({view:'network',...scope}));
    explore.prepend(icon('network'));
    heading.append(explore);
  }
  const grid = node('section',null,'directory-grid');
  grid.append(...result.items.map(row => directoryCard(row,scope,people)));
  body.append(heading,grid);
  if (result.total > result.size) {
    const shown = people ? Math.min(result.total,10000) : result.total;
    body.append(paging({...result,total:shown},next => go({...state,...scope,page:next})));
    if (shown < result.total) body.append(node('p','最多浏览前 10,000 位学者，请缩小检索范围。','directory-note'));
  }
  if (result.notes) body.append(node('p',result.notes,'directory-note'));
}

function profile(person, items, more) {
  const info = node('section',null,'directory-surface profile-summary');
  const names = facts(items.filter(([,value]) => value != null && value !== ''));
  const heading = node('h2',body.dataset.view === 'scholar' ? '学者资料' : '机构资料');
  heading.prepend(icon(body.dataset.view === 'scholar' ? 'scholars' : 'institutions'));
  info.append(heading,names,more);
  title.translate = false;
  title.textContent = person.name;
  document.title = person.name + ' · 学术成果平台';
  hint.textContent = '';
  body.append(info);
  return info;
}
function breakdown(heading, entries, describe, measure) {
  if (!entries?.length) return [];
  const section = node('section');
  const rows = node('ul',null,'migration-bars');
  const max = Math.max(1,...entries.map(measure));
  for (const entry of entries) {
    const row = node('li');
    const meter = node('meter');
    meter.max = max;
    meter.value = measure(entry);
    meter.setAttribute('aria-label',describe(entry));
    row.append(node('span',describe(entry)),meter,node('strong',measure(entry)));
    rows.append(row);
  }
  section.append(node('h3',heading),rows);
  return [section];
}
async function scholar(state, api, signal) {
  const {id:scholarId, revision, dataset, section = 'confirmed', page = 0} = state;
  const suffix = '/api/scholars/' + id(scholarId);
  const result = await api(suffix + '/portal?' + params({revision,dataset,section,page,size:20}));
  if (signal.aborted) return;
  const person = result.scholar;
  const fixed = {...state, revision:result.works.revision};
  const scope = {dataset,revision:fixed.revision};
  showContext(dataset,fixed.revision);
  const actions = controls(
    link('查看合作',href({...scope,view:'network',scholar:person.id})),
    link('关注新成果','account.html?'+params({dataset,query:params({dataset,scholar:person.id})})+'#subscriptions'),
    link('申请认领此门户','account.html?' + params({kind:'PORTAL',work:person.id,dataset})),
    link('反馈学者资料',href({view:'feedback',kind:'PORTAL',id:person.id,dataset}))
  );
  if (result.cardPublished) actions.append(link('学术名片','account.html?'+params({scholar:person.id,dataset})+'#card'));
  if (person.canonicalInstitutionId && person.institutionState !== 'UNAVAILABLE') {
    actions.append(link('查看机构资料',href({...scope,view:'institution',id:person.canonicalInstitutionId})));
  }
  const intro = profile(person,[['学者编号',person.id],['机构',person.institutionName],['ORCID',person.orcid],['简介',person.bio]],actions);
  const stats = result.statistics;
  const area = node('section',null,'directory-surface profile-works');
  const tabs = controls(...[['confirmed','已确认成果',stats.metrics.total],['candidates','来源候选',result.candidateTotal]].map(([key,label,count]) => {
    const tab = button(label + '（' + count + '）',() => go({...fixed,section:key,page:0}));
    tab.setAttribute('aria-pressed',String(section === key));
    return tab;
  }));
  const confirmed = section === 'confirmed';
  area.append(tabs,node('h2',confirmed ? '已确认成果' : '来源署名候选'));
  if (result.works.items.length) {
    for (const item of result.works.items) {
      const row = node('article');
      const paper = link(item.title,detailUrl(item,scope));
      paper.translate = false;
      row.append(paper,node('p',[labels[item.type],item.venue,item.dateValue || item.year].filter(Boolean).join(' · ')));
      area.append(row);
    }
    if (result.works.total > result.works.size) area.append(paging(result.works,next => go({...fixed,page:next})));
  } else {
    area.append(node('p',confirmed ? '暂无已确认成果。来源署名候选尚未计入个人统计。' : '当前目录没有待确认的署名记录。','directory-note'));
  }
  body.append(area);
  if (stats.metrics.total) {
    const summary = node('section',null,'directory-surface profile-statistics');
    summary.append(node('h2','确认成果统计'),
      ...breakdown('成果类型',stats.types,row => labels[row.type] || row.type,row => row.count),
      ...breakdown('成果年份',stats.years,row => row.year ?? '年份未知',row => row.count),
      ...breakdown('引用数据覆盖篇数',stats.citations,row => row.source,row => row.covered));
    body.append(summary);
  }
  body.append(node('p',result.notes,'directory-note'));
  try {
    const domains = await api(suffix + '/fields?' + params({revision:fixed.revision}));
    if (!signal.aborted && domains.fields.length) intro.insertBefore(facts([['登记研究领域',domains.fields],['登记来源',domains.sourceName]]),actions);
  } catch (error) {
    if (!signal.aborted) intro.append(node('p','研究领域资料暂时无法读取。','directory-note'),node('p',error.message,'directory-note'));
  }
}
async function org(state, api, signal) {
  const result = await api('/api/institutions/' + id(state.id) + '?' + params({revision:state.revision}));
  if (signal.aborted) return;
  const scope = {dataset:state.dataset,revision:result.catalogRevision,institution:result.id};
  showContext(null,scope.revision);
  const actions = controls(link('查找当前学者',href({view:'scholars',...scope})),
    link('查找历史署名成果','./?' + params(scope)));
  actions.append(link('机构主页与报表','relations.html?' + params({
    view:'report',dataset:'real',revision:scope.revision,unit:result.canonicalId || result.id
  })));
  if (result.website) actions.append(outbound('访问机构官网',result.website));
  const intro = profile(result,[['机构编号',result.id],['原机构编号',result.merged ? result.requestedId : null],['状态',orgLabels[result.state] || result.state],
    ['英文名称',result.englishName],['国家或地区',result.country],['官网',result.website],['ROR',result.rorId]],actions);
  if (Array.isArray(result.aliases) && result.aliases.length) intro.append(node('h3','历史名称与别名'),node('p',result.aliases.map(row => row.aliasText || row.alias || row.name || row).join('、')));
  try {
    const members = await api('/api/scholars?' + params({...scope,page:0,size:6}));
    if (signal.aborted) return;
    const heading = node('div',null,'directory-results-heading');
    heading.append(node('h2','当前学者'),node('span',datasets[scope.dataset] + ' · ' + members.total + ' 位'));
    if (members.total > members.size) heading.append(link('查看全部',href({view:'scholars',...scope})));
    body.append(heading);
    if (!members.items.length) body.append(node('p','当前目录尚未登记隶属于本机构的学者。','directory-note'));
    else {
      const grid = node('section',null,'directory-grid');
      grid.append(...members.items.map(row => directoryCard(row,{dataset:scope.dataset,revision:scope.revision},true)));
      body.append(grid);
    }
  } catch (error) {
    if (!signal.aborted) intro.append(node('p','暂时无法读取当前学者。','directory-note'),node('p',error.message,'directory-note'));
  }
}
function resolve(state, api, signal) {
  const result = node('section',null,'doi-result');
  result.setAttribute('aria-live','polite');
  const input = field('DOI 或 DOI 链接','doi',{value:state.doi,required:true,maxLength:500});
  input.lastElementChild.placeholder = '10.xxxx/… 或 https://doi.org/…';
  const search = form([input,field('数据目录','dataset',{value:state.dataset,options:datasets})],'解析 DOI',async values => {
    const doi = String(values.get('doi')).trim();
    result.replaceChildren(node('p','正在匹配论文…'));
    try {
      const data = await api('/api/papers/resolve?' + params({doi,dataset:values.get('dataset'),revision:state.revision}));
      if (signal.aborted) return;
      showContext(data.dataset,data.revision);
      const links = controls(outbound('在出版方网站打开',data.publisherUrl));
      if (data.local) links.prepend(link('查看库内详情',detailUrl(data.local,data)));
      const heading = node('h2',data.local?.title || '当前目录没有收录该 DOI。');
      if (data.local?.title) heading.translate = false;
      result.replaceChildren(heading,node('p','DOI ' + data.doi),links);
    } catch (error) {
      if (signal.aborted) return;
      result.replaceChildren();
      status.textContent = error.message;
      if (error.status === 410) result.append(link('使用最新目录',href({view:'resolve',doi,dataset:values.get('dataset')})));
    }
  },status);
  search.classList.add('directory-filter','directory-surface','doi-form');
  const guide = node('div',null,'doi-guide');
  guide.append(icon('resolve'),node('h2','通过 DOI 查找论文'),node('p','支持 DOI 编号和 doi.org 链接。未收录的论文可前往出版方网站查看。'));
  search.querySelector('button').prepend(icon('search'));
  body.append(guide,search,result);
}
async function render() {
  activeRequest?.abort();
  activeRequest = new AbortController();
  const {signal} = activeRequest;
  const state = {view:'scholars', ...Object.fromEntries(new URL(location.href).searchParams)};
  state.dataset = state.dataset === 'demo' ? 'demo' : 'real';
  if (state.state) state.state = state.state.toLowerCase();
  const api = (path, options) => publicRequest(path,{...options,signal});
  const section = state.view === 'institution' ? 'institutions' : Object.hasOwn(modes,state.view) ? state.view : 'scholars';
  nav.replaceChildren(...Object.entries(modes).map(([view, label]) => {
    const item = link(label,href({view,dataset:state.dataset}));
    item.prepend(icon(view));
    if (view === section) item.setAttribute('aria-current','page');
    return item;
  }));
  syncNavigation(state.dataset);
  body.dataset.view = state.view;
  title.removeAttribute('translate');
  title.textContent = modes[section];
  hint.textContent = descriptions[section];
  context.replaceChildren();
  document.title = modes[section] + ' · 学术成果平台';
  status.textContent = '';
  body.replaceChildren();
  const pending = node('p','正在读取资料…','directory-loading');
  try {
    if (state.view === 'network') mountNetwork(body,{state,api,status,signal,detailUrl,showContext,icon,compact});
    else if (state.view === 'resolve') resolve(state,api,signal);
    else if (state.view === 'feedback') {
      const account = link('使用账号提交反馈','account.html?' + params({kind:'FEEDBACK',target:state.kind,work:state.id,dataset:state.dataset}));
      await mountFeedback(body,{api,status,signal,state,account,icon});
    } else {
      body.append(pending);
      if (state.view === 'scholar') await scholar(state,api,signal);
      else if (state.view === 'institution') await org(state,api,signal);
      else await directory({...state,view:section},api,signal);
    }
  } catch (error) {
    if (signal.aborted) return;
    status.textContent = error.message || '暂时无法加载，请检查网络。';
    if (error.status === 410) body.append(button('使用最新目录',() => go({...state,page:0,revision:null})));
    else body.append(button('重新加载',render),link('返回' + modes[section],href({view:section,dataset:state.dataset})));
  } finally { pending.remove(); }
}

window.addEventListener('popstate', render);
render();
