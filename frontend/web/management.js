import {node, button, field, form, facts, disclosure, controls, link, params, identifier as id} from './ui.js';
import {listView, open, post, json, reasonField} from './admin-list.js';
import {mountGovernance, mountAuthorization} from './admin-governance.js';
import {mountInstitutions, mountMatches} from './admin-directory.js';

export function mountAdmin(host, view, navigateClaim, subview) {
  host.classList.add('migration-tools', 'admin-tools');
  const area = node('div');
  const tabs = [
    ['overview','总览与待办', panel => overview(panel,view,navigateClaim)],
    ['works','成果治理', panel => mountGovernance(panel,view,location.hash === '#admin/conflicts')],
    ['institutions','机构与学科', panel => mountInstitutions(panel,view)],
    ['matches','人物与机构消歧', panel => mountMatches(panel,view)],
    ['authorization','授权治理', panel => mountAuthorization(panel,view)],
    ['statistics','统计任务与版本', panel => statistics(panel,view)],
    ['imports','导入与审计', panel => history(panel,view)]
  ];
  function select(index) {
    const panel = node('section',null,'migration-stack');
    area.replaceChildren(panel);
    for (const [position,button] of buttons.entries()) button.setAttribute('aria-pressed',String(index === position));
    open(view,() => tabs[index][2](panel))();
  }
  const buttons = tabs.map(([key,title],index) => button(title,() => {
    window.history.replaceState(null,'',index ? '#admin/' + key : '#admin');
    select(index);
  }));
  const tabsBar = controls(...buttons);
  tabsBar.classList.add('admin-switch');
  tabsBar.setAttribute('role','group');
  tabsBar.setAttribute('aria-label','治理功能');
  host.append(tabsBar,area);
  const initial = subview === 'conflicts' ? 'works' : subview;
  select(Math.max(0,tabs.findIndex(([key]) => key === initial)));
}

async function overview(host, view, navigateClaim) {
  const [dashboard,stats] = await Promise.all([view.api('/api/admin/dashboard'),view.api('/api/admin/statistics')]);
  if (view.signal.aborted) return;
  const metrics = facts([
    ['目录版本',stats.catalogRevision],['真实成果',stats.realCatalogTotal],['演示成果',stats.demoCatalogTotal],
    ['用户',stats.users],['科研人员',stats.researchers],['反馈待处理',dashboard.feedbackPending],
    ['题录冲突',dashboard.openConflicts],['消歧待复核',dashboard.matchOpen],['补采提醒',dashboard.indexAttention]
  ]);
  metrics.classList.add('admin-metrics');
  host.append(metrics);
  const rows = node('table',null,'review-table');
  const heading = rows.createTHead().insertRow();
  for (const name of ['申请类型','待审核','处理中','待补充']) {
    const label = node('th',name);
    label.scope = 'col';
    heading.append(label);
  }
  const body = rows.createTBody();
  const labels = {IDENTITY:'身份认证',PORTAL:'认领门户',PORTAL_NEW:'新建门户',OUTCOME:'认领贡献',REVOKE:'撤销贡献',INDEX:'补采',INSTITUTION:'机构登记',SUPPLEMENT:'成果补录',CORRECTION:'题录纠错'};
  for (const row of dashboard.claims) {
    const line = body.insertRow();
    const label = node('th',labels[row.kind] || row.kind);
    label.scope = 'row';
    line.append(label);
    for (const count of [row.pending,row.reviewing,row.needsInfo]) line.append(node('td',count,count ? 'queue-active' : ''));
  }
  const attention = node('section');
  const title = node('h3','各类申请待办');
  title.id = 'queue-heading';
  rows.setAttribute('aria-labelledby',title.id);
  host.append(title,rows,node('p',dashboard.notes,'admin-note'),node('h3','补采异常任务'),attention);
  const load = listView(attention,view,'/api/admin/dashboard/index-attention',{
    rowLabel:row => row.targetLabel || row.id,
    show(out,row) { out.append(node('p',row.attention + (row.errorCode ? ' · ' + row.errorCode : '')),button('打开申请详情',() => navigateClaim(row.id))); }
  });
  await load();
}

function history(host,view) {
  const imports = node('section'), audit = node('section');
  host.append(rankingImport(view),node('h3','导入批次'),imports,node('h3','管理审计'),audit);
  const loadImports = listView(imports,view,'/api/admin/imports',{rowLabel:row => (row.sourceName || '导入') + ' · ' + row.id});
  const loadAudit = listView(audit,view,'/api/admin/audit',{rowLabel:row => [row.action,row.actorName,row.objectId].filter(Boolean).join(' · ')});
  return Promise.all([loadImports(),loadAudit()]);
}

function rankingImport(view) {
  const box = node('section');
  const file = field('期刊分区名录（JSON）','edition',{type:'file',required:true});
  file.querySelector('input').accept = '.json,application/json';
  const permission = field('已核对并获准在本平台公开展示该名录','authorized',{type:'checkbox',required:true});
  file.addEventListener('change', () => { permission.querySelector('input').checked = false; });
  box.append(node('p','选择完整名录。文件须包含 scheme（JCR 或 CAS）、editionYear、sourceName、sourceUrl 和 entries。每条记录须有 venue、subject、tier。'),
    node('p','成功发布后，新目录使用该体系的整份新名录。其他体系和旧快照保持原样。'),
    form([file,permission],'核对并发布名录',async (values,operation) => {
      const selected = values.get('edition');
      if (!selected?.size || selected.size > 12 * 1024 * 1024) throw Error('请提供非空的 JSON 文件，最大 12 MB。');
      let edition;
      try { edition = JSON.parse(await selected.text()); }
      catch { throw Error('文件不是有效的 UTF-8 JSON，请检查后重新选择。'); }
      const {scheme,editionYear,sourceName,sourceUrl,entries} = edition || {};
      if (!['JCR','CAS'].includes(scheme) || !Number.isInteger(editionYear) || editionYear < 1900 || editionYear > 2200 ||
          ![sourceName,sourceUrl].every(v => typeof v === 'string' && v.trim()) ||
          !Array.isArray(entries) || !entries.length || entries.length > 50000 || edition.withdraw) {
        throw Error('名录体系、年份、来源或条目数不正确。请提供 1 至 50,000 条完整记录。');
      }
      const tierPattern = scheme === 'JCR' ? /^Q[1-4]$/ : /^[1-4]$/;
      const clean = entries.map((row,i) => {
        const {venue,subject,tier} = row || {};
        if (![venue,subject,tier].every(v => typeof v === 'string' && v.trim()) || !tierPattern.test(tier))
          throw Error('第 ' + (i+1) + ' 条的期刊、学科或分区不正确，请检查后重新选择。');
        return {venue,subject,tier};
      });
      const {currentRevision} = await view.api('/api/admin/catalog-retention');
      if (view.signal.aborted || !operation.isConnected || selected !== operation.elements.edition.files[0] ||
          !operation.elements.authorized.checked) return;
      const title = scheme === 'JCR' ? 'JCR' : '中科院';
      const description = editionYear + ' 年 ' + title + ' 分区，共 ' + clean.length + ' 条';
      const notice = document.documentElement.lang === 'en'
        ? 'Replace the entire ' + scheme + ' list at R' + currentRevision + '?\n' +
          editionYear + ' ' + scheme + ' rankings (' + clean.length + ' entries)\n' +
          sourceName + '\n' + sourceUrl + '\nPublish to the public catalog?'
        : '将在 R' + currentRevision + ' 的基础上整表替换' + title + '分区名录。\n' +
          description + '\n' + sourceName + '\n' + sourceUrl + '\n确认公开发布？';
      if (!window.confirm(notice)) return;
      const result = await view.api('/api/admin/journal-rankings/' + scheme,{method:'PUT',
        body:{baseRevision:currentRevision,editionYear,sourceName,sourceUrl,publishAuthorized:true,entries:clean}});
      operation.reset();
      view.status.textContent = '已发布到 R' + result.revision + '，' + description + '。';
    },view.status));
  return disclosure('发布已授权的期刊分区名录',box);
}

function taskCatalog(task) {
  const {filters, dataset, targetRevision:revision} = task;
  const criteria = filters.criteria || {};
  return './?' + params({
    q:filters.q, from:filters.from, to:filters.to, revision,dataset,
    type:criteria.types, scholar:criteria.scholars, institution:criteria.institutions, field:criteria.fields,
    author:criteria.author,sourceInstitution:criteria.sourceInstitution,jcr:criteria.jcr,cas:criteria.cas,
    venue:criteria.venues,publisher:criteria.publishers,oa:criteria.oa,includeDescendants:criteria.includeDescendants,
    institutionScope:criteria.institutionScope,topic:criteria.topic,booleanQuery:criteria.booleanQuery,
    openFulltext:criteria.openFulltext,ccfTier:criteria.ccfTier,variant:criteria.variants,
    excludeRetracted:filters.excludeRetracted || null,...criteria.attributes
  });
}

function showSnapshot(task,title) {
  if (!task?.result) return null;
  const snapshot = node('div');
  snapshot.append(facts([
    ['目录版本',task.targetRevision],['成果总数',task.result.metrics?.total],['论文',task.result.metrics?.papers],
    ['已知引用论文',task.result.metrics?.citationKnown],['开放获取论文',task.result.metrics?.openPapers]
  ]),link('打开同版同条件成果',taskCatalog(task)),disclosure('详细统计和计算口径',json(task.result)));
  return disclosure(title,snapshot);
}

async function statistics(host,view) {
  const tasks = node('section');
  const retention = node('section');
  const endpoint = '/api/admin/statistics/tasks';
  const load = listView(tasks,view,endpoint,{
    rowLabel:row => (row.dataset === 'demo' ? '演示数据' : '真实数据') + ' · R' + row.targetRevision + ' · ' + row.id,
    async show(out,row,reload) {
      const path = endpoint + '/' + id(row.id);
      const task = await view.api(path);
      out.append(facts([['任务编号',task.id],['目录版本',task.targetRevision],['状态',task.state],['错误',task.errorMessage],
        ['目录版本现状',task.releaseAvailable ? task.stale ? '历史快照' : '当前目录' : '已过期']]),
      disclosure('固定筛选条件',json(task.filters)));
      for (const result of [showSnapshot(task,'本次统计快照'),showSnapshot(task.previousSuccess,'上次成功的统计快照')]) {
        if (result) out.append(result);
      }
      if (task.releaseAvailable && task.state === 'FAILED') out.append(button('重试失败任务',open(view,async () => {
        const next = await post(view,path + '/retry');
        out.replaceChildren(node('p','已提交重试 · ' + next.id));
        await reload();
      })));
    }
  });
  const subset = [
    field('数据目录','dataset',{options:{real:'真实数据',demo:'演示数据'}}),field('关键词','q'),
    field('起始年','from',{type:'number'}),field('终止年','to',{type:'number'}),
    field('机构编号','institution'),field('领域','field'),field('固定目录版本','revision',{type:'number'}),
    field('成果类型','type',{options:{'':'全部',PAPER:'论文',PATENT:'授权专利',PROJECT:'项目',AWARD:'获奖'}}),
    field('布尔表达式','booleanQuery')
  ];
  host.append(node('h3','统计快照任务'),form(subset,'提交统计更新',async values => {
    const task = await post(view,endpoint + '?' + params(Object.fromEntries(values)));
    view.status.textContent = '已提交统计任务 ' + task.id + '。';
    await load();
  },view.status));
  const previous = sessionStorage.getItem('academic-last-catalog');
  if (previous) host.append(button('沿用最近成功检索提交统计',open(view,async () => {
    const task = await post(view,endpoint + '?' + previous);
    view.status.textContent = '已提交统计任务 ' + task.id + '。';
    await load();
  })));
  host.append(tasks,node('h3','目录保留与回收'),retention);
  await Promise.all([load(),renderRetention()]);
  async function renderRetention() {
    const path = '/api/admin/catalog-retention';
    const policy = await view.api(path);
    if (view.signal.aborted) return;
    retention.replaceChildren(facts([
      ['当前目录版本',policy.currentRevision],['最早可查版本',policy.minimumAvailableRevision],
      ['可回收早于此版本的索引',policy.eligibleBeforeRevision],['保留时长（小时）',policy.retentionHours]
    ]),form([field('回收理由','reason',reasonField),field('确认回收过期检索索引','confirm',{type:'checkbox',required:true})],
      '回收过期索引',async values => {
        const result = await post(view,path + '/reclaim',{reason:values.get('reason')});
        await renderRetention();
        retention.append(disclosure('本次回收计数',json(result.deleted)));
        view.status.textContent = '已记录索引回收。';
      },view.status));
  }
}
