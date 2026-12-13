import {uiText, inline, original, literal, node, link, field, facts, form, disclosure, params, identifier as id, button, controls, paging} from './ui.js';

const symbols = {
  profile:'M16 8a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM4 21v-2c0-3 3-4.5 8-4.5s8 1.5 8 4.5v2',
  lock:'M7 10V7a5 5 0 0 1 10 0v3M5 10h14a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1Zm7 4v3',
  eye:'M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Zm13 0a3 3 0 1 1-6 0 3 3 0 1 1 6 0Z',
  badge:'M4 4h16q2 0 2 2v12q0 2-2 2H4q-2 0-2-2V6q0-2 2-2ZM14 10h4m-4 4h3m-6-4a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm-5 6q3-4 6 0',
  logout:'M10 4H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h5M9 12h12m-5-5 5 5-5 5',
  workspace:'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
  library:'M5 5q0-2 2-2h10q2 0 2 2v16l-7-4-7 4ZM9 8h6',
  reading:'M12 6C10 4 5 4 2 4v15c3-1 8-1 10 1 2-2 7-2 10-1V4c-3 0-8 0-10 2Zm0 0v14',
  searches:'M3 5v5h5M3.2 10a9 9 0 1 1 .9 6M12 7v5l3 2',
  outcomes:'M5 5h14v16H5zM9 3h6v4H9zm0 9h6m-6 4h4',
  statistics:'M4 21V11h3v10H4Zm7 0V3h3v18h-3Zm7 0V8h3v13h-3Z',
  feedback:'M5 4h14q2 0 2 2v10q0 2-2 2H9l-6 4V6q0-2 2-2Zm2 5h10M7 13h6',
  quota:'M3 19a10 10 0 1 1 18 0Z M12 15l5-6m-4 6a1 1 0 1 1-2 0 1 1 0 0 1 2 0Z',
  admin:'M12 2 4 5v7q0 6 8 10 8-4 8-10V5Zm-4 10 3 3 5-6',
  crawl:'M4 6c0-4 16-4 16 0S4 10 4 6Zm0 0v12c0 4 16 4 16 0V6M4 12c0 4 16 4 16 0',
  refresh:'M21 4v6h-6m6-1A9 9 0 0 0 4 8m-1 12v-6h6m-6 1a9 9 0 0 0 17 1',
  plus:'M12 5v14M5 12h14',
  back:'M20 12H4m7-7-7 7 7 7',
  next:'M4 12h16m-7-7 7 7-7 7',
  nodes:'M15 5a3 3 0 1 1-6 0 3 3 0 1 1 6 0ZM8 18a3 3 0 1 1-6 0 3 3 0 1 1 6 0ZM22 18a3 3 0 1 1-6 0 3 3 0 1 1 6 0ZM10.5 8 6.5 15M13.5 8l4 7M8 18h8',
  search:'M17.5 10a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0ZM16 16l5 5',
  folder:'M2 7V5q0-1 1-1h6l3 3h9q1 0 1 1v10q0 2-2 2H4q-2 0-2-2V7Z',
  remove:'M3 6h18M9 6V3h6v3m-10 0 1 13q0 2 2 2h8q2 0 2-2l1-13M10 10v7m4-7v7',
  arrow:'M5 19 19 5M6 5h13v13',
  inbox:'M3 14 6 5h12l3 9v5H3Zm0 0h5l2 2h4l2-2h5'
};

export function deskIcon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.classList.add('desk-icon');
  svg.setAttribute('viewBox','0 0 24 24');
  svg.setAttribute('aria-hidden','true');
  const path = document.createElementNS(svg.namespaceURI, 'path');
  const shared = {lab:'folder',compare:'statistics',subscriptions:'search',resume:'badge',privacy:'lock'};
  path.setAttribute('d',symbols[shared[name] || name]);
  svg.append(path);
  return svg;
}

export function deskEmpty(title, hint, icon = 'inbox') {
  const panel = node('div',null,'desk-empty');
  panel.append(deskIcon(icon),node('strong',title),node('p',hint));
  return panel;
}

export async function loadOverview(host, {api, signal}, admin) {
  try {
    const data = await api(admin ? '/api/admin/dashboard' : '/api/me/library?section=reading');
    if (signal.aborted) return;
    const metrics = admin ? [
      ['feedback','待处理反馈',data.feedbackPending],
      ['admin/conflicts','题录冲突',data.openConflicts,'outcomes'],
      ['admin/matches','消歧待复核',data.matchOpen,'nodes']
    ] : [
      ['library','收藏成果',data.counts?.favorites],
      ['reading','阅读记录',data.counts?.reading],
      ['searches','检索记录',data.counts?.search]
    ];
    if (metrics.some(([, , count]) => !Number.isFinite(count))) return;
    const list = node('div',null,'desk-overview');
    for (const [route, label, count, icon = route] of metrics) {
      const item = node('a');
      item.href = '#' + route;
      item.append(deskIcon(icon), node('span',label), node('strong',count.toLocaleString('zh-CN')),deskIcon('arrow'));
      list.append(item);
    }
    host.before(list);
    if (!admin) host.before(readingPreview(data.items));
  } catch { /* The claims list remains usable if optional counts fail. */ }
}

function catalogHome() {
  return new URL(document.querySelector('.brand').href).searchParams.get('dataset') === 'demo' ? './?dataset=demo' : './';
}

function readingPreview(items = []) {
  const recent = items.filter(item => item.id).slice(0,2);
  const panel = node('section',null,'desk-panel reading-preview');
  if (recent.length) {
    const heading = node('div',null,'desk-heading');
    const all = link('全部记录','#reading');
    all.append(deskIcon('next'));
    heading.append(node('h2','最近阅读'),all);
    panel.append(heading);
    for (const item of recent) {
      const record = node('article');
      const title = libraryTitle(item.title, workUrl(item));
      const progress = node('span',item.progress + '%');
      record.append(title,progressMeter(item.progress),progress);
      panel.append(record);
    }
  } else {
    const search = node('form',null,'desk-search');
    search.action = './';
    search.setAttribute('role','search');
    const query = node('input');
    query.type = 'search';
    query.name = 'q';
    query.placeholder = '输入题名、关键词或 DOI';
    query.setAttribute('aria-label','检索成果');
    const submit = node('button','检索','primary-button');
    submit.type = 'submit';
    if (catalogHome().includes('dataset=demo')) {
      const dataset = node('input');
      dataset.type = 'hidden';
      dataset.name = 'dataset';
      dataset.value = 'demo';
      search.append(dataset);
    }
    search.append(deskIcon('search'),query,submit);
    panel.append(node('h2','查找成果'),search);
  }
  return panel;
}

export function mountProfile(host, {api, status, signal, user, refreshUser}) {
  const attached = user.scholarId ? link('查看我的公开门户','directory.html?' + params({view:'scholar',id:user.scholarId})) : null;
  if (attached) host.append(attached);
  let version = user.profileVersion;
  const websites = (user.websites || []).map(site => site.label + ' | ' + site.url).join('\n');
  const profile = form([
    field('显示名称','displayName',{value:user.displayName,required:true,maxLength:80}),
    field('ORCID','orcid',{value:user.orcid,maxLength:80}),
    field('个人简介','aboutMe',{type:'textarea',value:user.aboutMe,maxLength:4000}),
    field('个人网址（每行按「名称 | 网址」填写）','websites',{type:'textarea',value:websites,maxLength:12000})
  ],'保存个人资料',async values => {
    const payload = Object.fromEntries(values);
    payload.websites = payload.websites.split(/\r?\n/).filter(line => line.trim()).map(line => {
      const split = line.indexOf('|');
      if (split < 1 || !line.slice(split+1).trim()) throw new Error('请为每个网址填写名称和地址。');
      return {label:line.slice(0,split).trim(),url:line.slice(split+1).trim()};
    });
    const updated = await api('/api/me/profile',{method:'POST',body:{...payload,version}});
    if (signal.aborted) return;
    version = updated.profileVersion;
    await refreshUser();
    if (!signal.aborted) status.textContent = '个人资料已保存。';
  },status);
  profile.classList.add('profile-form');
  profile.elements.orcid.placeholder = '0000-0000-0000-0000';
  profile.elements.aboutMe.placeholder = '介绍你的研究方向、兴趣和经历';
  profile.elements.websites.placeholder = '个人主页 | https://example.org';
  host.append(profile);
}

export async function mountOutcomes(host, {api,status,signal,user}) {
  const paths = [
    ['已确认成果','/api/me/outcomes'],
    ['失效成果','/api/me/outcomes/inactive'],
    ['撤销关联档案','/api/me/outcome-archives'],
    ['成果归并档案','/api/me/outcome-merge-archives']
  ];
  if (user.role !== 'RESEARCHER') paths.shift();
  const grouped = await Promise.allSettled(paths.map(([, path]) => api(path)));
  if (signal.aborted) return;
  for (const [index,[title,path]] of paths.entries()) {
    const section = node('section',null,'migration-stack');
    section.append(node('h3',title));
    const response = grouped[index];
    if (response.status === 'rejected') section.append(node('p',response.reason.message));
    else if (!response.value.length) section.append(node('p','暂无成果。'));
    else for (const work of response.value) {
      const record = node('div');
      record.append(facts([['编号',work.id || work.workId],['状态',work.lifecycleState || work.reason],['私有标签',work.personalTags],['说明',work.personalNote],['顺序',work.displayOrder]]));
      if (path === '/api/me/outcomes') {
        record.append(link('查看成果','./?' + params({work:work.id,dataset:work.simulated ? 'demo' : 'real'})));
        let version = work.annotationVersion;
        record.append(form([
          field('私有标签','tags',{value:work.personalTags,maxLength:500}),
          field('私有说明','note',{type:'textarea',value:work.personalNote,maxLength:4000}),
          field('展示顺序','displayOrder',{type:'number',value:work.displayOrder,required:true})
        ],'保存成果说明',async values => {
          const displayOrder = Number(values.get('displayOrder'));
          if (!Number.isInteger(displayOrder) || displayOrder < 0 || displayOrder > 100000) throw new Error('展示顺序须为 0 至 100000 的整数。');
          const updated = await api(path + '/' + id(work.id) + '/annotation',{method:'POST',body:{
            bindingId:work.bindingId, version, tags:values.get('tags'), note:values.get('note'), displayOrder
          }});
          if (signal.aborted) return;
          version = updated?.annotationVersion ?? version + 1;
          status.textContent = '成果说明已保存。';
        },status));
      }
      const details = disclosure(work.title || work.workTitle || work.workId || work.id,record);
      original(details.querySelector('summary'));
      section.append(details);
    }
    host.append(section);
  }
}

const libraryTitles = {favorites:'我的收藏', reading:'阅读记录', search:'检索历史'};
const filterTitles = {
  q:'关键词', variant:'扩展词', author:'作者', type:'成果类型', scholar:'学者', institution:'机构', sourceInstitution:'署名单位',
  field:'领域', venue:'载体', publisher:'出版商', oa:'开放获取', topic:'主题', booleanQuery:'布尔检索', ccfTier:'CCF 分级',
  jcr:'JCR 分区', cas:'中科院分区', from:'起始年', to:'截止年', excludeRetracted:'排除撤回', openFulltext:'免费全文', grantBasis:'授权依据',
  patentNumber:'专利号', patentInventor:'发明人', patentApplicant:'申请人', patentHolder:'权利人', funder:'资助机构',
  projectLead:'项目负责人', projectNumber:'项目号', awardName:'奖项', awardAuthority:'授奖机构', awardObject:'获奖对象',
  includeDescendants:'包含下级领域', institutionScope:'机构范围'
};
const types = {PAPER:'论文', PATENT:'专利', PROJECT:'项目', AWARD:'获奖'};
const dateLabel = value => new Date(value).toLocaleString('zh-CN', {hour12:false});
const metadata = values => inline(node('p', null, 'library-meta'), values);
function libraryTitle(text, href) {
  const heading = node('h3');
  const title = text instanceof Node ? inline(link('', href), [text]) : original(link(text, href));
  title.className = 'library-title';
  heading.append(title);
  return heading;
}

function historyEntry(article, item) {
  const query = new URLSearchParams(item.queryString);
  const fields = [];
  for (const [key,value] of query) {
    if (!Object.hasOwn(filterTitles,key)) continue;
    const label = key === 'type' ? types[value] : value === 'true' ? '是' : value === 'false' ? '否' : value;
    const valueNode = key === 'type' || value === 'true' || value === 'false' ? label : literal(label);
    fields.push(inline(node('span'), [filterTitles[key], valueNode], ' '));
  }
  const url = './?' + query;
  const heading = libraryTitle(query.get('q') || query.get('booleanQuery') || fields[0]?.cloneNode(true) || node('span','组合检索'), url);
  article.append(heading, metadata([dateLabel(item.searchedAt), query.get('dataset') === 'demo' ? '演示数据' : '真实数据']));
  if (fields.length > 1) {
    const filters = node('p',null,'query-criteria');
    for (const value of fields) filters.append(value);
    article.append(filters);
  }
  const replay = link('再次检索', url);
  replay.prepend(deskIcon('search'));
  return replay;
}

function workUrl(item) { return './?' + params({work:item.id, dataset:item.simulated ? 'demo' : 'real'}); }

function workEntry(article, item) {
  if (!item.id) {
    article.append(node('h3','该成果已移除'));
    return;
  }
  const heading = libraryTitle(item.title, workUrl(item));
  article.append(heading, metadata([types[item.type], item.simulated ? '演示数据' : '真实数据',
    item.lifecycleState === 'RETRACTED' && '已撤回', item.venue && literal(item.venue), item.year, dateLabel(item.savedAt ?? item.readAt)]));
}

function progressMeter(value) {
  const meter = node('progress', value + '%', 'library-progress');
  meter.max = 100;
  meter.value = value;
  meter.setAttribute('aria-label','阅读进度');
  return meter;
}

function progressEditor(item, status, post) {
  const percent = field('进度（%）', 'progress', {type:'number', value:item.progress, required:true});
  const input = percent.querySelector('input');
  input.min = '0';
  input.max = '100';
  input.step = '1';
  const editor = form([percent], '保存进度', values =>
    post('reading', {workId:item.entryId, progress:Number(values.get('progress'))}, '已更新阅读进度。'), status);
  return disclosure('已读 ' + item.progress + '% · 更新进度', editor);
}

function favoriteEditor(item, status, post) {
  const folder = field('文件夹（可输入新名称）','folder',{value:item.folder, maxLength:80});
  folder.querySelector('input').setAttribute('list','library-folders');
  return disclosure('整理收藏', form([folder,
    field('标签（用逗号分隔）','tags',{value:item.tags,maxLength:500})
  ], '保存分类', values => post('favorite', {
    workId:item.entryId, folder:values.get('folder'), tags:values.get('tags')
  }, '已保存文件夹和标签。'), status));
}

export function mountLibrary(host, {request, section}) {
  const panel = node('section', null, 'desk-panel migration-tools library-panel');
  const status = node('p', '', 'notice');
  status.setAttribute('role','status');
  const body = node('div');
  body.addEventListener('toggle',event => {
    if (event.target.matches('details[open]')) event.target.scrollIntoView({block:'nearest'});
  },true);
  panel.append(status, body);
  host.replaceChildren(panel);
  const api = '/api/me/library';
  let page = 0, folder = null, tag = '', current, closed = false;

  async function load(message = '') {
    if (closed) return;
    current?.abort();
    current = new AbortController();
    const {signal} = current;
    const read = new URLSearchParams({section,page,tag});
    if (folder != null) read.set('folder', folder);
    status.textContent = '正在读取文献库…';
    body.setAttribute('aria-busy','true');
    try {
      const result = await request(api + '?' + read,{signal});
      if (signal.aborted) return;
      if (!result.items.length && page > 0) { page = 0; return load(message); }
      status.textContent = message;
      body.replaceChildren();
      const heading = node('div', null, 'desk-heading');
      const total = result.counts[section];
      const title = node('h2',libraryTitles[section]);
      title.append(node('span','（' + total + '）','library-total'));
      const find = link('查找成果',catalogHome());
      find.prepend(deskIcon('search'));
      heading.append(title,find);
      body.append(heading);
      if (section === 'favorites') {
        if (total) renderFolders(result);
      }
      else if (total) {
        const help = section === 'search' ? '保留最近 100 组条件，再次检索使用最新目录。'
          : '自动记录浏览过的成果，可手动更新进度。';
        const bar = controls(node('span',help,'library-meta'));
        bar.append(action('清空' + libraryTitles[section], () => {
          if (window.confirm(uiText('确认清空全部' + libraryTitles[section] + '？收藏不会受影响。')))
            return post('clear',{section},'已清空' + libraryTitles[section] + '。');
        }));
        body.append(bar);
      }
      if (!result.items.length) {
        const [title,hint,icon] = total ? ['没有符合筛选的收藏','试试其他文件夹，或重置标签筛选。','library'] : {
          favorites:['还没有收藏','在检索结果或成果详情中点击“收藏”即可加入。','library'],
          reading:['还没有阅读记录','打开成果详情后，可在这里标记进度。','reading'],
          search:['还没有检索记录','检索后可在这里快速复用最近 100 组条件。','searches']
        }[section];
        body.append(deskEmpty(title,hint,icon));
        return;
      }
      const list = node('div',null,'library-list');
      for (const item of result.items) {
        const article = node('article',null,'library-item');
        const information = node('div');
        const actions = controls();
        if (section === 'search') actions.append(historyEntry(information,item));
        else {
          workEntry(information,item);
          if (section === 'favorites') {
            const labels = metadata([item.folder ? literal(item.folder) : '未分类', ...item.tags.split(',').filter(Boolean).map(t => literal('#' + t))]);
            labels.classList.add('library-labels');
            labels.prepend(deskIcon('folder'));
            information.append(labels);
            if (item.id) actions.append(link('笔记与计划','#lab/'+encodeURIComponent(item.entryId)),favoriteEditor(item,status,post));
          } else if (item.id) {
            information.append(progressMeter(item.progress));
            actions.append(progressEditor(item,status,post));
          }
        }
        const label = section === 'favorites' ? '取消收藏' : '删除记录';
        const remove = action(label, () => {
          const confirm = section === 'reading' ? '确认删除这条阅读记录和已保存的进度？' : '确认' + label + '？';
          if (window.confirm(uiText(confirm))) return post('remove', {section, key:item.entryId || item.id}, '已' + label + '。');
        });
        remove.classList.add('library-remove');
        remove.prepend(deskIcon('remove'));
        actions.append(remove);
        article.append(information, actions);
        list.append(article);
      }
      body.append(list);
      if (result.total > result.size) body.append(paging(result, next => { page = next; load(); }));
    } catch (error) {
      if (signal.aborted) return;
      status.textContent = error.message;
      body.replaceChildren(button('重新读取', () => load()));
    } finally {
      if (!signal.aborted) body.removeAttribute('aria-busy');
    }
  }

  function action(title, run) {
    return button(title, async event => {
      const control = event.currentTarget;
      control.disabled = true;
      try { await run(); }
      catch (error) { if (error.name !== 'AbortError') status.textContent = error.message; }
      finally { control.disabled = false; }
    });
  }

  async function post(path, data, message, after) {
    const {signal} = current;
    await request(api + '/' + path, {method:'POST', body:data, signal});
    if (signal.aborted) return;
    after?.();
    await load(message);
  }

  function renderFolders(result) {
    const folders = node('datalist');
    folders.id = 'library-folders';
    const select = node('select');
    select.setAttribute('aria-label', '按文件夹筛选');
    select.add(new Option('全部文件夹', ''));
    for (const row of result.folders) {
      if (row.folder) folders.append(original(new Option(row.folder,row.folder)));
      const option = new Option((row.folder || '未分类') + '（' + row.total + '）', 'f:' + row.folder);
      select.add(row.folder ? original(option) : option);
    }
    if (folder != null && !result.folders.some(row => row.folder === folder)) {
      const option = new Option((folder || '未分类') + '（0）','f:' + folder);
      select.add(folder ? original(option) : option);
    }
    select.value = folder == null ? '' : 'f:' + folder;
    const input = node('input');
    input.type = 'search';
    input.maxLength = 40;
    input.value = tag;
    input.placeholder = '输入完整标签';
    input.setAttribute('aria-label','按标签筛选');
    const search = node('form',null,'library-filters');
    const submit = node('button','筛选','secondary-button');
    submit.type = 'submit';
    search.append(select,input,submit);
    search.addEventListener('submit', event => {
      event.preventDefault();
      folder = select.value ? select.value.slice(2) : null;
      tag = input.value.trim();
      page = 0;
      load();
    });
    if (folder !== null || tag) search.append(button('重置', () => { folder = null; tag = ''; page = 0; load(); }));
    const toolbar = node('div', null, 'library-toolbar');
    toolbar.append(search);
    body.append(folders,toolbar);
    if (folder && result.folders.some(row => row.folder === folder)) {
      body.append(disclosure('管理文件夹“' + folder + '”',form([
        field('新名称（与已有名称相同会合并，留空将全部移入未分类）', 'name', {value:folder, maxLength:80})
      ], '移动全部收藏', values => {
        const to = values.get('name').trim();
        if (folder !== to && window.confirm(document.documentElement.lang === 'en'
          ? 'Move all saved works from this folder to “' + (to || uiText('未分类')) + '”?'
          : '确认将该文件夹下的全部收藏移至“' + (to || '未分类') + '”？'))
          return post('folder',{from:folder, to}, '已更新文件夹。', () => { folder = to; page = 0; });
      }, status)));
    }
    const works = result.items.filter(item => item.id);
    if (works.length && window.PaperTools?.exportBar) toolbar.append(window.PaperTools.exportBar(works));
  }

  load();
  return () => { closed = true; current?.abort(); };
}
