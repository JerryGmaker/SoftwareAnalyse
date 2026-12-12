(() => {
  'use strict';

  const form = document.querySelector('#search-form');
  const hint = form.elements.q.placeholder;
  function sizeHint() {
    const width = form.elements.q.clientWidth;
    form.elements.q.placeholder = width < 155 ? '题名、关键词' : width < 260 ? '题名、关键词、DOI'
      : width < 415 ? '题名、关键词、DOI 或 arXiv ID' : hint;
  }
  new ResizeObserver(sizeHint).observe(form.elements.q);
  sizeHint();
  const summary = document.querySelector('#result-summary');
  const results = document.querySelector('#results');
  const pagination = document.querySelector('#pagination');
  const statistics = document.querySelector('#statistics');
  const detail = document.querySelector('#detail');
  const types = { PAPER: '论文', PATENT: '授权专利', PROJECT: '科研项目', AWARD: '获奖' };
  const roles = { AUTHOR: '作者', INVENTOR: '发明人', PI: '负责人', AWARDEE: '完成人' };
  const dates = { publication_date: '出版时间', grant_date: '授权时间', funding_year: '资助年度', award_year: '奖励年度' };
  const identifiers = {
    application_number: '申请号', approval_number: '批准号', award_project_number: '奖励项目编号',
    department_number: '科学部编号', scientific_department_number: '科学部编号', source_number: '来源编号'
  };
  const pageSizes = ['10', '20', '50', '100'];
  const advanced = document.querySelector('#advanced-search');
  const multiKeys = ['type', 'institution', 'field', 'scholar', 'venue', 'publisher', 'oa'];
  const typeFields = {
    patentInventor:['PATENT','发明人编号'], patentApplicant:['PATENT','申请人'], patentHolder:['PATENT','权利人'],
    patentNumber:['PATENT','专利号'], grantBasis:['PATENT','授权依据'],
    projectLead:['PROJECT','负责人编号'], funder:['PROJECT','资助机构'], projectNumber:['PROJECT','项目号'],
    awardName:['AWARD','奖项名称'], awardAuthority:['AWARD','授奖机构'], awardObject:['AWARD','获奖对象']
  };
  const advancedKeys = [...multiKeys.slice(1), 'author', 'sourceInstitution', 'excludeRetracted', 'booleanQuery', 'openFulltext', 'ccfTier', 'jcr', 'cas', 'institutionScope', 'includeDescendants', ...Object.keys(typeFields)];
  const advancedOptions = {
    institutionScope:{'':'人物与机构同一署名',any_contribution:'任一成果署名机构'},
    includeDescendants:{'':'包含下级领域',false:'仅匹配当前领域'}
  };
  const extraNames = ['其他成果类型（PAPER / PATENT / PROJECT / AWARD）','其他机构编号','其他研究领域','其他学者编号','其他发表载体','其他出版商','其他开放状态（OPEN / NOT_FOUND / UNKNOWN）'];
  const extraFields = document.querySelector('#desktop-filters');
  function advancedControl(label, name, control) {
    const field = el('label','',label);
    control.name = name;
    field.append(control);
    extraFields.append(field);
  }
  for (const [key, options] of Object.entries(advancedOptions)) {
    const control = el('select');
    for (const [value, label] of Object.entries(options)) control.add(new Option(label,value));
    advancedControl(key === 'institutionScope' ? '机构匹配口径' : '领域范围', key, control);
  }
  for (const [key, [kind, title]] of Object.entries(typeFields)) {
    const control = el('textarea');
    control.rows = 2;
    advancedControl(title + '（每行一项）',key,control);
    control.parentElement.dataset.typeFilter = kind;
  }
  multiKeys.forEach((key,index) => {
    const control = el('textarea');
    control.rows = 2;
    advancedControl(extraNames[index] + '（每行一项）','extra_' + key,control);
  });
  function updateTypeFilters() {
    for (const field of extraFields.querySelectorAll('[data-type-filter]'))
      field.hidden = field.dataset.typeFilter !== form.elements.type.value || Boolean(form.elements.extra_type.value.trim());
    const selected = [form.elements.type.value,...splitLines(form.elements.extra_type.value)].filter(Boolean);
    const noPapers = selected.length > 0 && !selected.includes('PAPER');
    for (const key of ['author','sourceInstitution','ccfTier','jcr','cas','openFulltext','publisher','oa','extra_publisher','extra_oa']) {
      const control = form.elements.namedItem(key);
      control.disabled = noPapers;
      control.parentElement.title = noPapers ? '此条件仅适用于论文' : '';
    }
  }
  const splitLines = value => String(value || '').split(/\r?\n/).map(line => line.trim()).filter(Boolean);
  const externalForm = document.querySelector('#external-search-form');
  const expansions = document.querySelector('#external-expansions');
  const externalStatus = document.querySelector('#external-search-status');
  const outsideResults = document.querySelector('#external-search-results');
  let expandTimer, externalRequest;
  externalForm.elements.problem.addEventListener('input', () => {
    clearTimeout(expandTimer);
    externalRequest?.abort();
    outsideResults.replaceChildren();
    externalStatus.textContent = '';
    expansions.replaceChildren();
    const query = externalForm.elements.problem.value.trim();
    if (!query) return;
    expandTimer = setTimeout(async () => {
      try {
        const response = await fetch('/api/papers/search-expansions?' + new URLSearchParams({q:query}),{signal:AbortSignal.timeout(5000)});
        if (!response.ok) return;
        const terms = await response.json();
        if (externalForm.elements.problem.value.trim() !== query || !terms.length) return;
        expansions.append(el('span', '', '扩展词'));
        for (const value of terms) {
          const label = el('label');
          const item = document.createElement('input');
          item.type = 'checkbox'; item.name = 'terms'; item.value = value; item.checked = true;
          label.append(item, ' ' + value);expansions.append(label);
        }
      } catch { /* Suggestions are optional. */ }
    }, 300);
  });
  externalForm.addEventListener('submit', async event => {
    event.preventDefault();
    const submit = externalForm.querySelector('button[type=submit]');
    if (submit.disabled) return;
    const values = new FormData(externalForm);
    const body = {query:String(values.get('problem') || '').trim(), mode:values.get('mode'), arxiv:values.has('arxiv'),
      openFulltext:values.has('openFulltext'), terms:values.getAll('terms')};
    const request = new AbortController();
    externalRequest = request;
    const timeout = setTimeout(() => request.abort('timeout'),45000);
    submit.disabled = true;
    outsideResults.replaceChildren();externalStatus.textContent = '正在查询外部论文…';
    try {
      const response = await fetch('/api/papers/external-search', {method:'POST', signal:request.signal, headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)});
      const data = await response.json();
      if (request.signal.aborted) return;
      if (!response.ok) throw Error(data.message || '外部检索暂时不可用。');
      const state = {OK:'已返回', PARTIAL:'仅返回部分结果', LIMITED:'达到额度或频率限制', FAILED:'暂时不可用', UNAVAILABLE:'未启用'};
      const summaries = Object.entries(data.sources).filter(([,value]) => value !== 'SKIPPED').map(([name,value]) => `${name} ${state[value] || value}`);
      externalStatus.textContent = [`${data.items.length} 项外部结果`, ...summaries].join(' · ');
      for (const work of data.items) {
        const row = el('li', 'result-card');
        row.append(el('h3', '', work.title));
        const info = [work.year, work.venue, work.doi].filter(Boolean).join(' · ');
        if (info) row.append(el('p', '', info));
        const versions = el('ul');
        for (const version of work.versions) {
          const entry = el('li');
          const title = version.published ? '正式发表版' : version.source === 'arXiv' ? '预印本' : '来源记录';
          entry.append(externalLink(`${version.source} · ${title}`, version.url));
          if (version.fulltextUrl) entry.append(' · ', externalLink('免费全文', version.fulltextUrl));
          versions.append(entry);
        }
        row.append(versions);outsideResults.append(row);
      }
    } catch (error) {
      if (request.signal.reason === 'timeout') externalStatus.textContent = '外部检索超时，请稍后重试。';
      else if (!request.signal.aborted) externalStatus.textContent = error.message || '外部检索暂时不可用。';
    } finally {
      clearTimeout(timeout);
      submit.disabled = false;
    }
  });
  const topicLinks = [...document.querySelectorAll('[data-topic]')];
  const clearTopic = document.querySelector('[data-clear-topic]');
  const moreTopics = document.querySelector('.more-topics');
  const external = document.querySelector('#external-search');
  const backTop = document.querySelector('#back-top');
  const applied = document.querySelector('#applied-filters');
  const queryField = form.elements.q;
  const applyChanges = document.querySelector('#apply-changes');
  let lastSelection;
  let displayedQuery;
  moreTopics.addEventListener('click', () => {
    const show = moreTopics.getAttribute('aria-expanded') !== 'true';
    moreTopics.setAttribute('aria-expanded',String(show));
    moreTopics.textContent = show ? '收起' : '更多';
  });
  const syncBackTop = () => { backTop.hidden = window.scrollY < window.innerHeight * .8; };
  window.addEventListener('scroll',syncBackTop,{passive:true});
  syncBackTop();
  backTop.addEventListener('click', () => {
    window.scrollTo(0,0);
    document.querySelector('.brand').focus({preventScroll:true});
  });
  document.addEventListener('keydown',event => {
    if (event.defaultPrevented || event.isComposing || event.ctrlKey || event.metaKey || event.altKey) return;
    if (event.key === '/' && !event.target.closest('input,select,textarea,[contenteditable]') && queryField.getClientRects().length) {
      event.preventDefault();
      queryField.focus();
      queryField.select();
    }
    if (event.key === 'Escape' && !event.target.matches('input[type=search]:not(:placeholder-shown)')) {
      const drawer = event.target.closest('details[open]');
      if (drawer) {
        drawer.open = false;
        drawer.querySelector('summary').focus();
      }
    }
  });
  form.querySelector('[data-fold]').addEventListener('click', () => {
    advanced.open = false;
    advanced.querySelector('summary').focus();
  });
  for (const [drawer,other] of [[advanced,external],[external,advanced]]) {
    drawer.addEventListener('toggle', () => {
      if (drawer.open) other.open = false;
    });
  }
  let referenceRevision, referenceRequest;
  const format = new Intl.NumberFormat('zh-CN');
  let activeRequest;

  function el(tag, className, value) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (value != null) node.textContent = String(value);
    return node;
  }

  function changedUrl(changes) {
    const url = new URL(location.href);
    for (const [name, value] of Object.entries(changes)) {
      if (Array.isArray(value)) {
        url.searchParams.delete(name);
        for (const item of value) url.searchParams.append(name, item);
      } else if (value == null || value === '') url.searchParams.delete(name);
      else url.searchParams.set(name, value);
    }
    url.hash = '';
    return url;
  }

  function navigate(url) {
    const before = new URL(location.href);
    if (!before.searchParams.has('work') && url.searchParams.has('work')) {
      const row = [...results.querySelectorAll('[data-work-id]')].find(item => item.dataset.workId === url.searchParams.get('work'));
      lastSelection = row ? {
        scope:before.search, id:row.dataset.workId, top:row.getBoundingClientRect().top,
        checked:new Set([...results.querySelectorAll('.choose-work:checked')].map(box => box.value)),
        format:results.querySelector('.batch-tools select')?.value
      } : null;
    }
    if (url.href !== location.href) history.pushState(null, '', url);
    render();
    if (before.searchParams.get('view') !== url.searchParams.get('view')) {
      window.scrollTo(0,0);
      return;
    }
    if (!url.searchParams.has('work')) {
      const target = url.searchParams.get('view') === 'statistics'
        ? document.querySelector('#stats-heading') : document.querySelector('.catalog-feed');
      // Page changes and searches must not leave the reader at the bottom of the new list.
      if (before.searchParams.has('work') || before.searchParams.get('page') !== url.searchParams.get('page')
          || target.getBoundingClientRect().top > innerHeight * .55 || target.getBoundingClientRect().top < 0)
        target.scrollIntoView({block:'start'});
    }
  }

  function resumeList() {
    const saved = lastSelection;
    lastSelection = null;
    if (saved?.scope !== location.search) return;
    const row = [...results.querySelectorAll('[data-work-id]')].find(item => item.dataset.workId === saved.id);
    if (!row) return;
    const entries = results.querySelectorAll('.choose-work');
    for (const box of entries) box.checked = saved.checked.has(box.value);
    entries[0]?.dispatchEvent(new Event('change'));
    const formatSelect = results.querySelector('.batch-tools select');
    if (formatSelect && saved.format) formatSelect.value = saved.format;
    row.querySelector('.result-link').focus({preventScroll:true});
    if (saved.top < -row.offsetHeight || saved.top > innerHeight) row.scrollIntoView({block:'center'});
    else window.scrollBy(0,row.getBoundingClientRect().top - saved.top);
  }

  function routeLink(label, changes, className) {
    const link = el('a', className, label);
    link.href = changedUrl(changes);
    link.dataset.route = '';
    return link;
  }

  function externalLink(label, rawUrl) {
    try {
      const url = new URL(rawUrl);
      if (['https:', 'http:'].includes(url.protocol) && !url.username && !url.password) {
        const link = el('a', '', label);
        link.href = url.href;
        link.target = '_blank';
        link.rel = 'noopener noreferrer';
        return link;
      }
    } catch { /* Some historical source records have no usable URL. */ }
    return document.createTextNode(label);
  }

  function notice(heading, description, error = false) {
    const box = el('div', error ? 'error-state' : 'empty-state');
    box.append(el('h3', '', heading), el('p', '', description));
    return box;
  }

  function resetFilters() {
    return { q: null, variant: null, topic: null, type: null, from: null, to: null, sort: null, page: null, work: null, revision: null, keyword: null, complete: null,
      ...Object.fromEntries(advancedKeys.map(key => [key, null])) };
  }

  function directoryLink(label, values) {
    const link = el('a', 'page-link', label);
    link.href = 'directory.html?' + new URLSearchParams(values);
    return link;
  }

  async function referenceOptions() {
    if (!advanced.open) return;
    const revision = new URL(location.href).searchParams.get('revision');
    const dataset = form.elements.dataset.value;
    const scope = dataset + ':' + revision;
    if (revision == null || scope === referenceRevision) return;
    referenceRequest?.abort();
    const request = new AbortController();
    referenceRequest = request;
    const status = document.querySelector('#reference-status');
    const institution = form.elements.institution;
    const source = form.elements.sourceInstitution;
    const field = form.elements.field;
    referenceRevision = undefined;
    status.textContent = '正在读取当前目录的可用筛选项…';
    document.querySelector('#field-names').replaceChildren();
    document.querySelector('#source-institutions').replaceChildren();
    const previous = institution.value;
    institution.replaceChildren(new Option('全部机构', ''));
    if (previous) institution.add(new Option(previous, previous, true, true));
    try {
      const response = await fetch('/api/reference?' + new URLSearchParams({revision,dataset}), {signal:request.signal});
      if (!response.ok) throw new Error();
      const reference = await response.json();
      if (request.signal.aborted || new URL(location.href).searchParams.get('revision') !== revision || dataset !== form.elements.dataset.value) return;
      const selected = institution.value;
      const sources = reference.sourceInstitutions || [];
      institution.replaceChildren(new Option(reference.institutions.length ? '全部机构' : '暂无历史署名机构', ''));
      for (const row of reference.institutions) institution.add(new Option(row.name, row.id));
      if (selected && !Array.from(institution.options).some(o => o.value === selected)) institution.add(new Option(selected, selected));
      institution.value = selected;
      institution.disabled = !selected && !reference.institutions.length;
      document.querySelector('#field-names').replaceChildren(...reference.fields.map(row => new Option(row.name, row.name)));
      document.querySelector('#source-institutions').replaceChildren(...sources.map(row => new Option(row.name, row.name)));
      field.placeholder = reference.fields.length ? '领域名称' : '暂无可用领域';
      source.placeholder = sources.length ? '部分名称或来源编号' : '暂无可用来源机构';
      const notes = [];
      for (const scheme of ['JCR','CAS']) {
        const control = form.elements.namedItem(scheme.toLowerCase());
        const value = control.value;
        const tiers = (reference.journalRankings || []).filter(row => row.scheme === scheme);
        control.replaceChildren(new Option('全部分区',''));
        for (const {editionYear,tier} of tiers) {
          const label = scheme === 'CAS' ? tier + ' 区' : tier;
          control.add(new Option(label + '（' + editionYear + ' 年）',tier));
        }
        if (value && !tiers.some(row => row.tier === value)) {
          control.add(new Option(value + '（当前版本不可用）',value));
          notes.push('当前目录未收录所选分区，可清除此筛选。');
        }
        control.value = value;
        control.parentElement.hidden = !tiers.length && !value;
      }
      if (!reference.institutions.length) notes.push('当前目录暂无已关联的历史署名机构。');
      if (sources.length) notes.push('来源机构按整篇论文匹配，可输入部分名称，候选最多显示 100 家。');
      else if (dataset === 'real') notes.push('此版本暂无经来源标识核验的论文机构。');
      if (!reference.fields.length) notes.push('当前成果暂未分类，暂无可用领域。');
      status.textContent = notes.join(' ');
      referenceRevision = scope;
    } catch (e) { if (e.name !== 'AbortError') status.textContent = '暂时无法读取机构和领域选项，收起后重新展开可重试。'; }
  }
  advanced.addEventListener('toggle', referenceOptions);
  form.elements.dataset.addEventListener('change', () => {
    form.elements.institution.value = '';
    referenceOptions();
  });

  function snapshotControls(data) {
    const latest = routeLink('最新目录首页', {revision:null, page:null}, 'page-link');
    latest.title = '保留检索条件，回到最新目录的第一页';
    const copy = el('button','page-link snapshot','复制快照链接');
    copy.type = 'button';
    const url = changedUrl({revision:data.revision, page:data.page || null});
    copy.title = '固定目录 R' + data.revision + '，第 ' + (data.page + 1) + ' 页';
    copy.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(url.href);
        copy.textContent = '已复制 R' + data.revision + ' 第 ' + (data.page + 1) + ' 页';
      } catch {
        const field = el('input');
        field.readOnly = true;
        field.value = url.href;
        field.setAttribute('aria-label', '快照链接，可手动复制');
        copy.replaceWith(field);
        field.select();
      }
    });
    const actions = el('div','summary-links');
    actions.append(latest,copy);
    if (data.items.length) {
      const density = el('button','density');
      density.type = 'button';
      density.setAttribute('aria-label','紧凑列表');
      const icon = el('span','icon');
      icon.setAttribute('aria-hidden','true');
      density.append(icon);
      function updateDensity(compactMode) {
        results.dataset.density = compactMode ? 'compact' : 'standard';
        density.setAttribute('aria-pressed',String(compactMode));
        density.title = compactMode ? '显示摘要与引用工具' : '切换紧凑列表';
      }
      density.addEventListener('click',() => {
        updateDensity(results.dataset.density !== 'compact');
        try { localStorage.setItem('academic-list-density',results.dataset.density); } catch { /* Optional preference. */ }
      });
      let preferred = results.dataset.density;
      try { preferred ||= localStorage.getItem('academic-list-density'); } catch { /* Use the page default. */ }
      updateDensity(preferred === 'compact');
      actions.append(density);
    }
    summary.append(actions);
  }

  function externalSearchButton(query) {
    const button = el('button','page-link','用相同问题查外部论文');
    button.type = 'button';
    button.addEventListener('click', () => {
      document.querySelector('#external-search').open = true;
      const problem = externalForm.elements.problem;
      problem.value = query;
      problem.dispatchEvent(new Event('input'));
      outsideResults.replaceChildren();
      externalStatus.textContent = '确认检索方式与数据源后，点击“查找外部论文”发送问题。';
      problem.focus();
      problem.scrollIntoView({block:'center'});
    });
    return button;
  }

  function agentControls(data, query) {
    const controls = el('p', 'search-suggestions');
    const variants = data.effectiveFilters?.variants || [];
    if (variants.length) {
      controls.append(el('span', '', '已加入扩展词 · ' + variants.join(' / ')),
        routeLink('清除扩展', { variant: null, page: null }, 'page-link'));
    } else if (data.searchGlossaryVariants?.length) {
      controls.append(routeLink('扩展检索', { variant: data.searchGlossaryVariants, page: null }, 'page-link'));
    } else if (data.searchAgentEnabled && query && query.length <= 160) {
      const button = el('button', 'secondary-button', '扩展检索');
      const status = el('span');
      status.setAttribute('role', 'status');
      button.type = 'button';
      button.addEventListener('click', async () => {
        const signal = activeRequest.signal;
        button.disabled = true;
        status.textContent = '正在生成多语种检索词…';
        try {
          const response = await fetch('/api/works/expansions', {
            method: 'POST', signal, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ q: query })
          });
          const plan = await response.json();
          if (signal.aborted) return;
          if (!response.ok) throw new Error(plan.message || '扩展检索暂时不可用');
          if (plan.queries.length) navigate(changedUrl({ variant: plan.queries, page: null }));
          else status.textContent = '没有可用的扩展词';
        } catch (error) {
          if (!signal.aborted) status.textContent = error.message || '扩展检索暂时不可用';
        } finally {
          button.disabled = false;
        }
      });
      controls.append(button, status);
    }
    return controls.hasChildNodes() ? [controls] : [];
  }

  // Mark literal matches by splitting text nodes. Catalog content is always treated as text.
  function highlight(node, query) {
    if (!query || query.length > 100) return;
    const raw = node.textContent;
    const lower = raw.toLowerCase();
    const term = query.toLowerCase();
    if (!term || lower.length !== raw.length || term.length !== query.length) return;
    let start = 0, pos = lower.indexOf(term);
    if (pos < 0) return;
    node.replaceChildren();
    while (pos >= 0) {
      node.append(raw.slice(start,pos),el('mark','',raw.slice(pos,pos + term.length)));
      start = pos + term.length;
      pos = lower.indexOf(term,start);
    }
    node.append(raw.slice(start));
  }

  function renderCatalog(data, state) {
    const topic = topicLinks.find(link => link.dataset.topic === state.get('topic'));
    const filtered = ['q', 'topic', 'type', 'from', 'to', ...advancedKeys].some(key => state.get(key));
    const query = state.get('q');
    const suggestions = data.arxivId ? [] : agentControls(data, query);
    if (query && !state.get('booleanQuery') && /(?:^|[\s(])(?:AND|OR|NOT)(?=[\s)]|$)/.test(query)) {
      suggestions.push(routeLink('按布尔表达式检索', {q:null,variant:null,booleanQuery:query,page:null}, 'page-link'));
    }
    if (query) suggestions.push(externalSearchButton(query));
    if (data.items.length) {
      const scope = new URLSearchParams(state);
      for (const key of ['view','work','page','size','keyword','complete']) scope.delete(key);
      scope.set('revision',data.revision);
      scope.set('view','network');
      const graph = el('a','page-link','查看当前范围共著网络');
      graph.href = 'directory.html?' + scope;
      suggestions.push(graph);
    }
    if (data.searchSuggestions?.length) {
      const options = el('p', 'search-suggestions', '可进一步检索');
      for (const query of data.searchSuggestions) {
        options.append(routeLink(query, { q: query, variant: null, page: null }, 'page-link'));
      }
      suggestions.push(options);
    }
    summary.textContent = data.quickSearch ? '' : topic
      ? topic.textContent + ' · 共 ' + format.format(data.total) + ' 篇论文'
      : '共 ' + format.format(data.total) + ' 项成果';
    if (data.quickSearch) {
      summary.textContent = topic ? topic.textContent + ' · 快速结果' : '快速结果';
      summary.append(' · ', routeLink('完整检索与精确总数', { complete: 'true', page: null }, 'page-link'));
    }
    if (data.exactLookup) {
      summary.prepend('精确匹配 · ');
      summary.append(' · ', routeLink('查看关键词匹配', { keyword: 'true', page: null }, 'page-link'));
    }
    if (data.arxivId) summary.prepend('arXiv ' + data.arxivId + ' 精确匹配 · ');
    snapshotControls(data);
    if (!data.items.length) {
      if (data.page > 0) {
        const box = notice('这一页没有成果', '可以回到第一页查看当前检索结果。');
        box.append(routeLink('返回第一页', { page: null }, 'page-link'));
        results.replaceChildren(...suggestions, box);
      } else if (filtered) {
        const box = notice('没有匹配的成果', '试试缩短关键词、调整年份范围，或清除筛选重新检索。');
        box.append(routeLink('清除筛选', resetFilters(), 'page-link'));
        results.replaceChildren(...suggestions, box);
      } else {
        const label = data.dataset === 'demo' ? '该版本的演示目录' : '该版本的真实成果目录';
        const box = notice('暂无已发布成果', label + '暂时为空。成果发布后可重新查看最新目录。');
        box.append(routeLink('查看最新目录', { revision: null }, 'page-link'));
        results.replaceChildren(box);
      }
      return;
    }
    const cards = data.items.map(work => {
      const card = el('article', 'result-card');
      card.dataset.workId = work.id;
      const badge = el('span', 'result-type', types[work.type] || '成果');
      badge.dataset.type = work.type;
      const title = el('h3', 'result-title');
      title.append(routeLink(work.title, { work: work.id }, 'result-link'));
      const people = (work.contributors || []).map(person => person.name).filter(Boolean).join('、');
      const meta = [people, work.venue, work.dateValue || work.year].filter(Boolean).join(' · ');
      card.append(badge, title);
      if (meta) card.append(el('p', 'result-meta', meta));
      if (work.expandedMatchQuery) card.append(el('p', 'result-match', '术语扩展命中 · ' + work.expandedMatchQuery));
      if (work.abstractSnippet) card.append(el('p', 'result-description', work.abstractSnippet));
      for (const part of card.querySelectorAll('.result-link,.result-description,.result-meta')) highlight(part,query);
      return card;
    });
    results.replaceChildren(...suggestions, ...cards);
    renderPagination(data, query);
  }

  function renderPagination(data, query) {
    // Page indices are zero-based. Offset 10,000 is valid, so 10 per page permits 1,001 pages.
    const current = data.page + 1;
    const limit = (data.maxPage ?? Math.floor(10000 / data.size)) + 1;
    const pages = data.quickSearch ? null : Math.ceil(data.total / data.size);
    if (pages === 1) return;
    const more = data.quickSearch ? data.hasMore : current < pages;
    if (current > 2) pagination.append(routeLink('首页', {page:null}, 'page-link'));
    if (current > 1) pagination.append(routeLink('上一页', {page:data.page - 1 || null}, 'page-link'));
    const count = pages == null ? '' : ' / ' + format.format(Math.min(limit,pages));
    pagination.append(el('span','page-count','第 ' + format.format(current) + count + ' 页'));
    if (more && current < limit) pagination.append(routeLink('下一页', {page:current}, 'page-link'));
    if (pages > 3) {
      const jump = el('form','page-jump');
      const field = el('input');
      field.type = 'number';
      field.required = true;
      field.min = '1';
      field.max = String(Math.min(limit,pages));
      field.setAttribute('aria-label','跳转页码');
      field.setAttribute('inputmode','numeric');
      const go = el('button','page-link','跳转');
      go.type = 'submit';
      jump.append(field,go);
      jump.addEventListener('submit',event => {
        event.preventDefault();
        navigate(changedUrl({page:field.valueAsNumber - 1 || null}));
      });
      pagination.append(jump);
    }
    if (pages > limit || (current >= limit && more)) {
      pagination.append(el('span','result-meta','当前最多可浏览 ' + format.format(limit) + ' 页。请缩小关键词或年份范围以定位更多成果。'));
    } else if (query && data.quickSearch && !more) {
      pagination.append(routeLink('查看完整检索结果', {complete:'true',page:null}, 'page-link'));
    }
  }

  function insightIcon(name) {
    const paths = {
      stack:'M12 3 2 8l10 5 10-5-10-5Zm-10 9 10 5 10-5M2 16l10 5 10-5',
      page:'M5 3h9l5 5v13H5zM14 3v6h5M9 13h6m-6 4h4',
      quote:'M10 6H4v6h5c0 3-2 5-5 6m16-12h-6v6h5c0 3-2 5-5 6',
      access:'M6 11h12v10H6zM9 11V8a5 5 0 0 1 10 0M12 15v2',
      left:'M20 12H4m7 7-7-7 7-7',
      people:'M7 13a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM1 20a6 6 0 0 1 12 0M15 5a4 4 0 0 1 0 8m2 1a6 6 0 0 1 5 6',
      source:'M10 14a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-2 2m3 4a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l2-2',
      edit:'M4 16 16 4a3 3 0 0 1 4 4L8 20H4zM14 6l4 4M12 20h8'
    };
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    const path = document.createElementNS(ns, 'path');
    svg.setAttribute('viewBox','0 0 24 24');
    svg.setAttribute('aria-hidden','true');
    svg.setAttribute('class','insight-icon');
    path.setAttribute('d',paths[name]);
    svg.append(path);
    return svg;
  }

  function shortenList(host, list, limit, label) {
    if (list.childElementCount <= limit) return;
    const remaining = [...list.children].slice(limit);
    const toggle = el('button','insight-more');
    toggle.type = 'button';
    function expand(open) {
      for (const row of remaining) row.hidden = !open;
      toggle.setAttribute('aria-expanded',String(open));
      toggle.textContent = open ? '收起列表' : '查看全部 ' + format.format(list.childElementCount) + ' ' + label;
    }
    expand(false);
    toggle.addEventListener('click', () => expand(toggle.getAttribute('aria-expanded') !== 'true'));
    host.append(toggle);
  }

  const shareFormat = new Intl.NumberFormat('zh-CN',{style:'percent', maximumFractionDigits:1});
  function share(count, total) {
    if (!total) return '—';
    if (count > 0 && count / total < .001) return '<0.1%';
    return shareFormat.format(count / total);
  }

  function statSection(title, note, className = '') {
    const box = el('section', 'stat-section ' + className);
    box.append(el('h3', '', title));
    if (note) box.append(el('p','stat-note',note));
    return box;
  }

  function statYears(rows) {
    const dated = rows.filter(row => row.year != null);
    const unknown = rows.find(row => row.year == null);
    const note = [dated.length && '选择年份查看对应成果',unknown && '年份未知 ' + format.format(unknown.count) + ' 项'].filter(Boolean);
    const box = statSection('成果年份',note.join(' · '),'stat-years');
    if (!dated.length) return box;
    const bars = el('div', 'year-chart');
    const peak = Math.max(1, ...dated.map(item => item.count));
    const columnWidth = Math.max(36, format.format(peak).length * 8 + 8);
    bars.style.setProperty('--year-label', columnWidth + 'px');
    const range = el('select', 'year-range-picker');
    range.setAttribute('aria-label','选择图表年份范围');
    let size = 0;
    let selectedOffset = 0;
    function update() {
      bars.replaceChildren();
      const end = dated.length - range.selectedIndex * size;
      for (const row of dated.slice(Math.max(0,end - size),end)) {
        const text = format.format(row.count);
        const link = routeLink('', {view:null, page:null, from:row.year, to:row.year}, 'year-column');
        link.setAttribute('aria-label', '查看 ' + row.year + ' 年的 ' + text + ' 项成果');
        const fill = el('i');
        fill.style.height = (row.count / peak * 100) + '%';
        fill.append(el('strong', '', text));
        link.append(fill,el('span','',row.year));
        bars.append(link);
      }
    }
    // Keep the selected period in view when the chart changes width.
    function groupYears(nextSize) {
      if (nextSize === size) return;
      size = nextSize;
      range.replaceChildren();
      for (let end = dated.length; end > 0; end -= size) {
        const first = dated[Math.max(0,end - size)].year;
        const last = dated[end - 1].year;
        range.add(new Option(first === last ? String(first) : first + ' – ' + last));
      }
      range.hidden = range.length <= 1;
      range.selectedIndex = Math.floor(selectedOffset / size);
      update();
    }
    range.addEventListener('change', () => {
      selectedOffset = range.selectedIndex === 0 ? 0 : Math.min(dated.length,(range.selectedIndex + 1) * size) - 1;
      update();
    });
    box.querySelector('h3').append(range);
    box.append(bars);
    groupYears(10);
    if ('ResizeObserver' in window) {
      const observer = new ResizeObserver(([entry]) => {
        if (!bars.isConnected) return observer.disconnect();
        if (entry.contentRect.width) groupYears(Math.max(1,Math.min(10,Math.floor(entry.contentRect.width / columnWidth))));
      });
      observer.observe(bars);
    }
    return box;
  }

  function statTypes(rows, total) {
    const box = statSection('成果类型','选择类型查看对应成果','stat-types');
    const ring = el('div','type-ring');
    if (format.format(total).length >= 7) ring.classList.add('wide-total');
    const center = el('div');
    center.append(el('strong','',format.format(total)),el('span','','成果总数'));
    ring.append(center);
    const legend = el('ul','type-key');
    const palette = {PAPER:'#2459d3',PATENT:'#15a698',PROJECT:'#8962d9',AWARD:'#de8a32'};
    const segments = [];
    let offset = 0;
    for (const row of [...rows].sort((a,b) => b.count - a.count)) {
      const color = palette[row.type] || '#7d8ba4';
      const start = offset / total * 100;
      offset += row.count;
      segments.push(color + ' ' + start + '% ' + (offset / total * 100) + '%');
      const entry = el('li');
      const link = routeLink(types[row.type] || row.type, {view:null,page:null,type:row.type});
      link.style.setProperty('--type-color',color);
      entry.append(link,el('strong','',format.format(row.count)),el('span','',share(row.count,total)));
      legend.append(entry);
    }
    ring.style.background = 'conic-gradient(' + segments.join(',') + ',#edf1f8 ' + (offset / total * 100) + '%)';
    const chart = el('div','type-chart');
    chart.append(ring,legend);
    box.append(chart);
    return box;
  }

  function statRows(box, rows, label, limit = 8) {
    const list = el('ul','stat-list migration-bars');
    const peak = Math.max(1, ...rows.map(row => row.count));
    for (const row of rows) {
      const item = el('li');
      const text = label(row);
      const meter = el('meter');
      meter.max = Math.max(1, row.base ?? peak);
      meter.value = row.count;
      meter.setAttribute('aria-label',text);
      const value = row.base == null ? format.format(row.count)
        : format.format(row.count) + ' / ' + format.format(row.base);
      item.append(row.sourceUrl ? externalLink(text,row.sourceUrl) : el('span','',text),
        meter,el('strong','',value));
      list.append(item);
    }
    box.append(list);
    shortenList(box,list,limit,'项');
    return box;
  }

  function hotspotCharts(data) {
    const section = el('details','stat-section stat-hotspots');
    section.open = data.dataset !== 'demo';
    section.append(el('summary','','词项热点与年度变化'));
    const panels = el('div','stat-panels');
    const counts = statSection('词项热点','标题或摘要可分析成果 ' + format.format(data.hotspotDenominator) + ' 项');
    const trend = statSection('热点年度变化','每年含此词项的成果数 / 该年可分析成果数');
    const topic = el('select');
    topic.setAttribute('aria-label','选择趋势词项');
    for (const row of data.hotspots) topic.add(new Option(row.term,row.term));
    const graph = el('div','hotspot-trend');
    function update() {
      const points = new Map((data.hotspotTrend || []).filter(row => row.term === topic.value).map(row => [row.year,row.count]));
      const rows = (data.hotspotBuckets || []).map(row => ({
        year:row.year, count:points.get(row.year) || 0, base:row.denominator
      }));
      graph.replaceChildren();
      statRows(graph,rows,row => row.year ?? '年份未知',10);
    }
    topic.addEventListener('change',update);
    update();
    trend.querySelector('h3').append(topic);
    trend.append(graph);
    panels.append(statRows(counts,data.hotspots,row => row.term,10),trend);
    section.append(panels);
    return section;
  }

  function renderStats(data) {
    const grid = el('div','stat-grid');
    if (data.metrics) {
      const {total,papers,citationKnown,openPapers} = data.metrics;
      for (const [icon,label,value,sub] of [
        ['stack','成果总数',total,data.types?.length ? '共 ' + data.types.length + ' 种成果类型' : '当前检索范围'],
        ['page','论文',papers,total ? '占全部成果 ' + share(papers,total) : ''],
        ['quote','已知引用数的论文',citationKnown,papers ? '占论文 ' + share(citationKnown,papers) : ''],
        ['access','开放获取论文',openPapers,papers ? '占论文 ' + share(openPapers,papers) : '']
      ]) {
        const card = el('div','stat-card');
        card.append(insightIcon(icon),el('span','',label),el('strong','',format.format(value)),el('small','',sub));
        grid.append(card);
      }
    }
    statistics.replaceChildren(grid);
    if (data.metrics?.total === 0) {
      statistics.append(notice('暂无可统计的成果', '当前目录版本和筛选条件下没有已发布成果。'));
      return;
    }
    const panels = el('div','stat-panels');
    if (data.years?.length) panels.append(statYears(data.years));
    if (data.types?.length && data.metrics?.total) panels.append(statTypes(data.types,data.metrics.total));
    if (data.fields?.length) panels.append(statRows(statSection('研究领域','一项成果可涉及多个领域，最多显示 50 项'),data.fields,row => row.name));
    if (data.institutions?.length) panels.append(statRows(statSection('参与机构','一项成果可计入多家机构，最多显示 100 家'),data.institutions,row => row.name));
    if (data.citations?.length) panels.append(statRows(statSection('按来源统计的引用次数','各来源独立统计'),
      data.citations,row => row.source + '（覆盖 ' + format.format(row.covered) + ' 篇）'));
    const coverage = data.coverage;
    if (coverage?.total) {
      const rows = [
        {label:'提供摘要', count:coverage.abstractAvailable},
        {label:'已分类', count:coverage.total - coverage.unclassified},
        {label:'已匹配机构', count:coverage.total - coverage.institutionUnmatched}
      ].filter(row => Number.isFinite(row.count)).map(row => ({...row,base:coverage.total}));
      if (rows.length) panels.append(statRows(statSection('资料覆盖情况','有对应资料的成果数 / 成果总数'),rows,row => row.label));
    }
    if (data.paperThemes?.length && data.metrics?.papers > 0 && data.dataset === 'real') {
      const processed = format.format(coverage?.papersEnriched ?? 0);
      const section = statSection('论文主题分布','已处理 ' + processed + ' / ' + format.format(data.metrics.papers) + ' 篇论文。同一篇可计入多个主题。');
      panels.append(statRows(section,data.paperThemes,row => row.name));
    }
    if (panels.childElementCount) statistics.append(panels);
    if (data.statisticsStatus) {
      const pending = ['PROCESSING', 'BUSY'].includes(data.statisticsStatus);
      const status = notice(pending ? (data.metrics ? '正在计算详细统计' : '正在计算统计概览') : '统计暂未完成',
        pending ? data.notes || '正在按当前筛选和目录版本计算统计。' : '可以重新读取该版本的统计。');
      status.setAttribute('role', 'status');
      if (pending) {
        const elapsed = el('p','result-meta','每 3 秒自动更新，最长等待 6 分钟。');
        elapsed.dataset.wait = '';
        elapsed.setAttribute('aria-live','off');
        const pause = el('button','page-link','暂停自动更新');
        pause.type = 'button';
        pause.addEventListener('click', () => {
          activeRequest.abort();
          renderStats({...data,statisticsStatus:'PAUSED'});
        });
        status.append(elapsed,pause);
      } else {
        const retry = el('button', 'page-link', '重试统计');
        if (data.statisticsStatus === 'PAUSED') {
          status.querySelector('h3').textContent = '已暂停自动更新';
          retry.textContent = '继续读取';
        }
        retry.type = 'button';
        retry.addEventListener('click', render);
        status.append(retry);
      }
      statistics.append(status);
    }
    if (data.hotspots?.length) statistics.append(hotspotCharts(data));
  }

  const detailLabels = {
    volume: '卷', issue: '期', articleNumber: '文章编号', pageOrArticleNumber: '页码或文章编号',
    publisher: '出版机构', jurisdiction: '司法辖区', grantEvidence: '授权依据', applicationDate: '申请日',
    publicationNumber: '公开号', grantPublicationNumber: '授权公告号', applicants: '申请人',
    patentees: '权利人', patentHoldersRaw: '公布的权利人', ipc: 'IPC 分类', legalStatus: '权利状态',
    legalStatusCheckedAt: '权利状态核验日', projectCategory: '项目类别', fundingAgency: '资助机构',
    startDate: '计划开始日', endDate: '计划结束日', hostInstitutionName: '依托单位', hostInstitution: '公布依托单位',
    awardName: '奖项名称', awardLevel: '奖级', level: '奖励等级', category: '奖励类别', awardingBody: '授奖机构', nominator: '提名者',
    awardeeInstitutions: '公布完成单位', completionUnitsRaw: '公布完成单位（原文）', nominators: '提名者', notice: '资料说明'
  };

  function renderDetail(work) {
    const header = el('header', 'detail-header');
    const badge = el('span', 'result-type', types[work.type] || '成果');
    badge.dataset.type = work.type;
    const heading = el('h1', 'detail-title', work.title);
    heading.tabIndex = -1;
    const flags = el('div','detail-flags');
    flags.append(badge);
    if (work.lifecycleState === 'RETRACTED') flags.append(el('span','withdrawn','已撤回'));
    else if (work.oaStatus === 'OPEN') flags.append(el('span','is-open','开放获取'));
    if (work.citationCount != null) flags.append(el('span','cited','被引 ' + format.format(work.citationCount) + ' 次'));
    flags.append(el('span','detail-version',(work.simulated ? '演示数据' : '真实数据') + ' · 目录 R' + work.revision));
    header.append(flags, heading);
    const actions = el('div', 'detail-actions');
    const back = routeLink('返回检索结果', { work: null, view: null }, 'page-link');
    back.prepend(insightIcon('left'));
    actions.append(back);
    const main = el('article','detail-main');
    const side = el('aside','detail-side');
    const maintain = el('div','detail-maintain');
    maintain.append(directoryLink('反馈成果资料',{view:'feedback',kind:'WORK',id:work.id}));
    for (const [kind, label] of [['OUTCOME', '认领本人贡献'], ['CORRECTION', '申请题录纠错']]) {
      const link = el('a', 'page-link', label);
      link.href = 'account.html?' + new URLSearchParams({ kind, work: work.id, dataset: work.simulated ? 'demo' : 'real' });
      maintain.append(link);
    }
    detail.replaceChildren(actions, main, side);
    main.append(header);
    const facts = el('dl', 'detail-facts');
    function fact(label, raw) {
      const value = Array.isArray(raw) ? raw.join('、') : raw;
      if (value == null || value === '' || typeof value === 'object' && !(value instanceof Node)) return;
      const dd = el('dd');
      dd.append(value instanceof Node ? value : String(value));
      facts.append(el('dt', '', label), dd);
    }
    fact(dates[work.dateKind] || '日期', work.dateValue || work.year || '未提供');
    fact('载体', work.venue);
    fact(identifiers[work.identifierType] || '编号', work.identifier);
    fact('主管机构', work.authority);
    if (work.doi) fact('DOI', externalLink(work.doi, 'https://doi.org/' + work.doi.split('/').map(encodeURIComponent).join('/')));
    const fields = work.details || {};
    if (fields.pages) fact('页码', fields.pages);
    else { fact('起始页', fields.firstPage); fact('结束页', fields.lastPage); }
    for (const [key, label] of Object.entries(detailLabels)) fact(label, fields[key]);
    fact('获奖对象类型', ({ PERSON: '个人', ORGANIZATION: '机构' })[fields.recipientType] || fields.recipientType);
    if (work.type === 'PAPER') {
      if (work.ccfJournal) fact('CCF 软件工程期刊', externalLink(`${work.ccfJournal.tier} 类`, work.ccfJournal.sourceUrl));
      for (const item of work.journalRankings || []) {
        const tier = item.scheme === 'JCR' ? item.tier : item.tier + ' 区';
        fact(item.scheme === 'JCR' ? 'JCR 分区' : '中科院分区',
          externalLink([tier,item.subject,item.editionYear + ' 年',item.sourceName].join(' · '),item.sourceUrl));
      }
      fact('被引次数', work.citationCount == null ? '未知' : format.format(work.citationCount));
      fact('引用数据来源', work.citationSource);
      fact('开放获取', ({ OPEN: '已知开放', NOT_FOUND: '未发现', UNKNOWN: '未知' })[work.oaStatus] || '未知');
      const access = work.paperAccess || {};
      const resources = el('div','detail-resources');
      for (const [key, label] of [['publisherUrl', '出版页'], ['oaLandingPage', '开放获取页'], ['oaPdfUrl', '开放全文']]) {
        if (access[key]) resources.append(externalLink(label, access[key]));
      }
      if (resources.hasChildNodes()) fact('原文链接',resources);
    }
    fact('研究领域', work.fields?.map(field => field.fieldName + (field.fieldSource === 'OPENALEX' ? '（OpenAlex）' :
      field.fieldSource === 'TEXT_RULE' ? '（题录规则推断）' : '')));
    fact('参与机构', work.institutions?.map(item => item.name));
    if (work.sourceInstitutions?.length) {
      const sources = document.createDocumentFragment();
      work.sourceInstitutions.forEach((item, index) => {
        if (index) sources.append('、');
        sources.append(externalLink(item.name, item.sourceUrl));
      });
      fact('来源匹配机构', sources);
    }
    fact('研究主题', work.paperThemes);
    if (work.lifecycleState === 'RETRACTED') fact('成果状态', '已撤回');
    function section(title, body, target = main, icon) {
      const box = el('section', 'detail-section');
      const name = el('h3', '', title);
      if (icon) name.prepend(insightIcon(icon));
      box.append(name, body);
      target.append(box);
      return box;
    }
    section('题录信息', facts, side, 'page');
    if (work.abstractText) section('摘要', el('p', 'detail-abstract', work.abstractText));
    if (work.type === 'PAPER') {
      const access = work.paperAccess || {};
      const references = access.references || [];
      const body = el('div');
      const status = {
        UNKNOWN: '来源未提供参考文献清单。',
        KNOWN_EMPTY: '来源提供的清单为空。',
        PARTIAL: `已收录 ${references.length} 条，来源报告 ${access.referenceTotal} 条。`,
        AVAILABLE: `共 ${references.length} 条。`
      };
      const referenceMeta = el('p', 'result-meta', status[access.referencesState] || status.UNKNOWN);
      if (access.referencesEvidenceUrl) referenceMeta.append(' ', externalLink(access.referencesSource || '参考文献来源', access.referencesEvidenceUrl));
      body.append(referenceMeta);
      if (references.length) {
        const list = el('ol');
        for (const reference of references) {
          const entry = el('li');
          const label = reference.title || reference.local?.title || reference.doi || reference.openAlexId || reference.citation;
          if (reference.local) entry.append(routeLink(label, { work: reference.local.id, revision: work.revision, page: null }));
          else if (reference.publisherUrl || reference.sourceUrl) entry.append(externalLink(label, reference.publisherUrl || reference.sourceUrl));
          else entry.textContent = label;
          if (reference.citation && reference.citation !== label) entry.append(' · ' + reference.citation);
          list.append(entry);
        }
        body.append(list);
        shortenList(body,list,5,'条参考文献');
      }
      section('参考文献', body);
    }
    if (work.contributors?.length) {
      const people = el('div','detail-people');
      const list = el('ol','detail-people-list');
      list.setAttribute('aria-label','贡献者');
      for (const person of work.contributors) {
        const item = el('li');
        if (person.scholarId) {
          item.append(directoryLink(person.name + '（' + person.scholarId + '）', {
            view:'scholar', revision:work.revision, id:person.scholarId, dataset:work.simulated ? 'demo' : 'real'
          }));
        } else item.append(el('span','person-name', person.name || '未署名'));
        if (person.role) item.append(el('span','person-role',roles[person.role] || person.role));
        if (person.institutionName) item.append(el('span','person-place',person.institutionName));
        list.append(item);
      }
      people.append(insightIcon('people'), list);
      shortenList(people,list,4,'名贡献者');
      header.append(people);
    }
    if (work.sources?.length) {
      const list = el('ul');
      for (const source of work.sources) {
        const item = el('li');
        item.append(externalLink(source.sourceName || '来源记录', source.sourceUrl));
        if (source.sourceKey) item.append(el('span','source-id',source.sourceKey));
        list.append(item);
      }
      shortenList(section('数据来源',list,side,'source'),list,4,'条来源');
    }
    section('资料维护',maintain,side,'edit');
    heading.focus({ preventScroll: true });
    if (detail.getBoundingClientRect().top < 0) detail.scrollIntoView({ block: 'start' });
  }

  function syncNavigation(view) {
    const scope = new URLSearchParams(location.search).get('dataset') === 'demo' ? '?dataset=demo' : '';
    document.querySelector('.brand').href = './' + scope;
    document.querySelector('[data-directory]').href = 'directory.html' + scope;
    for (const section of document.querySelectorAll('[data-section]')) section.hidden = section.dataset.section !== view;
    for (const link of document.querySelectorAll('[data-view]')) {
      const target = link.dataset.view;
      link.href = changedUrl({ view: target === 'catalog' ? null : target, work: null });
      link.dataset.route = '';
      if (target === view || (target === 'catalog' && view === 'detail')) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    }
  }

  function showRevision(revision) {
    for (const node of document.querySelectorAll('[data-revision-label]')) {
      node.textContent = revision == null ? '读取中' : 'R' + revision;
    }
  }

  function syncTopics(topic) {
    for (const link of topicLinks) {
      const active = link.dataset.topic === topic;
      if (active) link.setAttribute('aria-current', 'true');
      else link.removeAttribute('aria-current');
      link.href = changedUrl({ topic: link.dataset.topic, type: 'PAPER', q: active ? new URL(location.href).searchParams.get('q') : null,
        variant: active ? new URL(location.href).searchParams.getAll('variant') : null,
        ...Object.fromEntries(Object.keys(typeFields).map(key => [key,null])),
        sort: 'year', field: null, work: null, view: null, page: null, revision: null });
    }
    clearTopic.hidden = !topic;
    clearTopic.href = changedUrl({ topic: null, work: null, page: null, revision: null });
    document.querySelector('[data-topic-hint]').hidden = !topic;
  }

  async function readCatalog(endpoint, params, signal) {
    const attempt = new AbortController();
    const cancel = () => attempt.abort();
    if (signal.aborted) cancel();
    signal.addEventListener('abort',cancel,{once:true});
    const timeout = setTimeout(cancel, 45000);
    try {
      const response = await fetch(endpoint + '?' + params, {signal:attempt.signal, headers: { Accept: 'application/json', Prefer: 'respond-async' } });
      if (response.ok) return await response.json();
      const problem = await response.json().catch(() => ({}));
      throw Object.assign(new Error(problem.message), { status: response.status, code: problem.code });
    } catch (error) {
      if (attempt.signal.aborted && !signal.aborted) throw new Error('本次请求已等待 45 秒，请稍后重试或缩小检索范围。');
      throw error;
    } finally {
      clearTimeout(timeout);
      signal.removeEventListener('abort',cancel);
    }
  }

  function renderFilterTags(state) {
    applied.replaceChildren();
    const names = {type:'类型',from:'起始年',to:'结束年',institution:'机构',field:'领域',scholar:'学者',
      venue:'发表载体',publisher:'出版商',oa:'开放获取',author:'作者',sourceInstitution:'来源机构',
      excludeRetracted:'排除撤回',booleanQuery:'布尔检索',openFulltext:'免费全文',ccfTier:'CCF',
      jcr:'JCR',cas:'中科院分区',institutionScope:'机构范围',includeDescendants:'领域范围'};
    for (const key of ['type','from','to',...advancedKeys]) {
      const values = state.getAll(key).filter(Boolean);
      if (!values.length || (key === 'type' && state.has('topic') && values.length === 1)) continue;
      const label = names[key] || typeFields[key]?.[1] || key;
      const control = form.elements.namedItem(key);
      const changes = {page:null, [key]:null};
      if (key === 'type') {
        for (const field of Object.keys(typeFields)) changes[field] = null;
        changes.topic = null;
      }
      const display = values.map(value => {
        if (control?.type === 'checkbox') return '';
        if (control?.options) return Array.from(control.options).find(option => option.value === value)?.text || value;
        return value;
      }).join('、');
      const caption = display ? label + ' · ' + display : label;
      const tag = routeLink(caption.length > 35 ? caption.slice(0,34) + '…' : caption,changes,'filter-tag');
      tag.title = '移除' + caption;
      tag.setAttribute('aria-label',tag.title);
      applied.append(tag);
    }
    applied.hidden = !applied.childElementCount;
  }

  async function render() {
    displayedQuery = location.search;
    activeRequest?.abort();
    const request = new AbortController();
    activeRequest = request;
    const state = new URL(location.href).searchParams;
    const workId = state.get('work');
    const view = workId ? 'detail' : state.get('view') === 'statistics' ? 'statistics' : 'catalog';
    const dataset = state.get('dataset') === 'demo' ? 'demo' : 'real';
    const topic = state.get('topic');
    form.elements.dataset.value = dataset;
    for (const key of advancedKeys) {
      const control = form.elements.namedItem(key);
      const value = state.get(key) || '';
      if (control.type === 'checkbox') control.checked = value === 'true';
      else if (Object.hasOwn(typeFields,key)) control.value = state.getAll(key).join('\n');
      else {
        if (['institution','jcr','cas'].includes(key) && value && !Array.from(control.options).some(o => o.value === value)) control.add(new Option(value,value));
        if (key === 'institution' && value) control.disabled = false;
        if ((key === 'jcr' || key === 'cas') && value) control.parentElement.hidden = false;
        control.value = value;
      }
    }
    for (const key of multiKeys) form.elements.namedItem('extra_' + key).value = state.getAll(key).slice(1).join('\n');
    const target = view === 'detail' ? detail : view === 'statistics' ? statistics : results;
    syncNavigation(view);
    syncTopics(topic);
    showRevision(state.get('revision'));
    for (const node of document.querySelectorAll('[data-dataset-label]')) node.textContent = dataset === 'demo' ? '演示数据' : '真实数据';
    for (const [field, value] of Object.entries({
      q: state.get('q') || '', type: state.get('type') || (topic ? 'PAPER' : ''), sort: state.get('sort') || 'relevance',
      size: pageSizes.includes(state.get('size')) ? state.get('size') : '10',
      fromYear: state.get('from') || '', toYear: state.get('to') || ''
    })) form.elements.namedItem(field).value = value;
    updateTypeFilters();
    applyChanges.hidden = true;
    renderFilterTags(state);
    form.elements.namedItem('toYear').setCustomValidity('');
    pagination.replaceChildren();
    summary.textContent = '';
    target.setAttribute('aria-busy', 'true');
    target.replaceChildren(el('p', 'loading-state', view === 'statistics' ? '正在读取统计概览，首次计算可能需要一些时间…' : '正在读取…'));
    const params = new URLSearchParams();
    const revision = state.get('revision');
    if (revision !== null) params.set('revision', revision);
    if (!workId) {
      params.set('dataset', dataset);
      for (const key of ['q', 'topic', 'type', 'from', 'to', 'sort', ...advancedKeys])
        for (const value of state.getAll(key)) if (value) params.append(key, value);
      const variants = state.getAll('variant');
      for (const variant of variants) params.append('variant', variant);
      if (view === 'catalog') {
        if (state.get('q') && !variants.length && state.get('keyword') !== 'true') params.set('preferExact', 'true');
        if (state.get('complete') !== 'true' && dataset === 'real') params.set('quick', 'true');
        params.set('size', form.elements.size.value);
        params.set('page', state.get('page') || '0');
      }
    }
    const endpoint = workId ? '/api/works/' + encodeURIComponent(workId) : view === 'statistics' ? '/api/statistics' : '/api/works';
    try {
      let data = await readCatalog(endpoint, params, request.signal);
      if (data.searchStatus) {
        params.delete('quick');
        target.replaceChildren(el('p', 'loading-state', '检索范围较大，正在计算精确结果…'));
        params.set('revision', data.revision);
        const deadline = Date.now() + 360000;
        while (data.searchStatus === 'PROCESSING' && Date.now() < deadline) {
          await new Promise(resolve => setTimeout(resolve, 3000));
          if (request.signal.aborted) return;
          data = await readCatalog(endpoint, params, request.signal);
        }
        if (data.searchStatus) throw new Error('宽范围检索暂未完成，请稍后重试。');
      }
      if (request.signal.aborted) return;
      if (workId && Boolean(data.simulated) !== (dataset === 'demo')) throw Object.assign(new Error(), { status: 404 });
      if (data.revision != null && String(data.revision) !== state.get('revision')) {
        history.replaceState(null, '', changedUrl({ revision: data.revision }));
        displayedQuery = location.search;
        syncNavigation(view);
      }
      showRevision(data.revision);
      referenceOptions();
      if (view === 'catalog') {
        renderCatalog(data, state);
        document.dispatchEvent(new CustomEvent('academic:catalog', {detail:{data,state:new URL(location.href).searchParams,results}}));
        resumeList();
      }
      else if (view === 'statistics') {
        renderStats(data);
        params.set('revision', data.revision);
        target.removeAttribute('aria-busy');
        const started = Date.now();
        const deadline = started + 360000;
        let current = data;
        while (['PROCESSING', 'BUSY'].includes(current.statisticsStatus)) {
          await new Promise(resolve => setTimeout(resolve, 3000));
          if (request.signal.aborted) return;
          const elapsed = statistics.querySelector('[data-wait]');
          if (elapsed) elapsed.textContent = '已等待 ' + Math.round((Date.now() - started) / 1000) + ' 秒，每 3 秒自动更新，最长等待 6 分钟。';
          if (Date.now() >= deadline) {
            renderStats({ ...current, statisticsStatus: 'DELAYED' });
            break;
          }
          try {
            const update = await readCatalog(endpoint, params, request.signal);
            if (request.signal.aborted) return;
            if (update.statisticsStatus !== current.statisticsStatus || Boolean(update.metrics) !== Boolean(current.metrics)
                || Boolean(update.coverage) !== Boolean(current.coverage)) renderStats(update);
            current = update;
          } catch (error) {
            if (request.signal.aborted) return;
            if (error.status === 410) throw error;
            renderStats({ ...current, statisticsStatus: 'DELAYED' });
            break;
          }
        }
      }
      else {
        renderDetail(data);
        document.dispatchEvent(new CustomEvent('academic:detail', {detail:{work:data,detail}}));
      }
      if (view === 'catalog') {
        const scope = new URLSearchParams(params);
        for (const key of ['preferExact','quick','page','size']) scope.delete(key);
        scope.set('revision',data.revision);
        try {
          sessionStorage.setItem('academic-last-catalog',scope);
          sessionStorage.setItem('academic-catalog-resume',location.search);
        } catch { /* Catalog still works without session storage. */ }
      }
    } catch (error) {
      if (request.signal.aborted) return;
      const messages = {
        400: ['检索参数无效', error.message || '请检查检索词和年份范围后重新检索。'],
        404: ['未找到这项成果', '这项成果在当前数据集和目录版本中不可用。'],
        410: ['目录版本已过期', '请切换至最新版本，再查看相同条件下的成果。']
      };
      const [title, message] = error.code === 'WORK_REMOVED' ? ['该成果已移除', '可以返回目录查看其他已发布成果。']
        : messages[error.status] || ['暂时无法读取数据', error.message || '请检查网络连接后重试。'];
      const box = notice(title, message, true);
      if (revision == null) for (const node of document.querySelectorAll('[data-revision-label]')) node.textContent = '未获取';
      if (error.status === 410) box.append(routeLink('查看最新目录', { work: null, page: null, revision: null }, 'page-link'));
      else if (error.status === 404) box.append(routeLink('返回检索结果', { work: null, view: null }, 'page-link'));
      else if (error.status === 400) {
        if (state.has('page')) box.append(routeLink('保留条件，返回第一页', {page:null}, 'page-link'));
        box.append(routeLink('重置检索', resetFilters(), 'page-link'));
      }
      else {
        const retry = el('button', 'page-link', '重试');
        retry.type = 'button';
        retry.addEventListener('click', render);
        box.append(retry);
      }
      target.replaceChildren(box);
    } finally {
      if (!request.signal.aborted) target.removeAttribute('aria-busy');
    }
  }

  const toYear = form.elements.namedItem('toYear');
  form.addEventListener('input', () => { toYear.setCustomValidity(''); updateTypeFilters(); });
  document.querySelector('.search-region').addEventListener('input',event => {
    if (event.target.form === form && !['sort','size','q'].includes(event.target.name)) applyChanges.hidden = false;
  });
  // These two controls are associated via the form attribute in the masthead.
  form.elements.type.addEventListener('input',updateTypeFilters);
  form.elements.type.addEventListener('change',updateTypeFilters);
  queryField.addEventListener('input',() => toYear.setCustomValidity(''));
  for (const field of [form.elements.sort,form.elements.size]) {
    field.addEventListener('change', () => {
      const key = field.name;
      const value = field.value === (key === 'sort' ? 'relevance' : '10') ? null : field.value;
      if (!applyChanges.hidden || queryField.value !== (new URLSearchParams(location.search).get('q') || '')) form.requestSubmit();
      else navigate(changedUrl({[key]:value,page:null}));
    });
  }
  form.addEventListener('submit', event => {
    event.preventDefault();
    const values = new FormData(form);
    const from = values.get('fromYear');
    const to = values.get('toYear');
    toYear.setCustomValidity(from && to && Number(from) > Number(to) ? '结束年份不能早于起始年份。' : '');
    if (!form.reportValidity()) return;
    advanced.open = false;
    external.open = false;
    const q = (values.get('q') || '').trim();
    const dataset = values.get('dataset') === 'demo' ? 'demo' : 'real';
    if (q) window.academicTrends?.search(q, dataset);
    const filters = Object.fromEntries(advancedKeys.map(key => {
      const control = form.elements.namedItem(key);
      if (control.type === 'checkbox') return [key,values.has(key) ? 'true' : null];
      if (Object.hasOwn(typeFields,key)) return [key,control.parentElement.hidden ? null : splitLines(values.get(key))];
      return [key,(values.get(key) || '').trim()];
    }));
    for (const key of multiKeys) filters[key] = [...new Set([String(values.get(key) || '').trim(), ...splitLines(values.get('extra_' + key))].filter(Boolean))];
    navigate(changedUrl({
      q, variant: null, type: values.get('type'), from, to, dataset: dataset === 'demo' ? 'demo' : null,
      topic: values.get('type') === 'PAPER' ? new URL(location.href).searchParams.get('topic') : null,
      ...filters, size:values.get('size') === '10' ? null : values.get('size'),
      sort: values.get('sort') === 'relevance' ? null : values.get('sort'), work: null, page: null, revision: null, keyword: null, complete: null
    }));
  });
  document.addEventListener('click', event => {
    const reset = event.target.closest('[data-reset-search]');
    if (reset) {
      event.preventDefault();
      advanced.open = false;
      navigate(changedUrl(resetFilters()));
      return;
    }
    const link = event.target.closest('a[data-route]');
    if (!link || event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.shiftKey || event.altKey || event.metaKey) return;
    event.preventDefault();
    navigate(new URL(link.href));
  });
  // Native links between the mobile list and trends only change the fragment.
  window.addEventListener('popstate', () => {
    if (displayedQuery !== location.search) render();
  });
  render();
})();
