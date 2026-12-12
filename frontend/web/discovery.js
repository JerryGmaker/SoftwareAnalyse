(() => {
  'use strict';
  const tools = window.PaperTools;
  const el = (tag,cls,content) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (content != null) node.textContent = content;
    return node;
  };
  const route = (label, params, className) => {
    const link = el('a',className,label);
    link.href = '?' + params;
    link.dataset.route = '';
    return link;
  };
  const external = (label,raw,cls) => {
    try {
      const url = new URL(raw);
      if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) return null;
      const link = el('a',cls,label);
      link.href = url.href;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      return link;
    } catch { return null; }
  };
  const dataset = work => work.simulated ? 'demo' : 'real';

  function selectAll(choices, count) {
    const label = el('label','batch-toggle');
    const check = el('input');
    check.type = 'checkbox';
    const title = el('span');
    function update() {
      const selected = choices.filter(item => item.checked).length;
      check.checked = selected === count;
      check.indeterminate = selected > 0 && selected !== count;
      title.textContent = selected ? '已选 ' + selected + ' 条' : '本页 ' + count + ' 条';
    }
    label.append(check,title);
    check.addEventListener('change', () => {
      for (const choice of choices) choice.checked = check.checked;
      update();
    });
    check.setAttribute('aria-label','全选本页');
    for (const choice of choices) choice.addEventListener('change',update);
    update();
    return label;
  }
  function catalog({detail:{data,state,results}}) {
    window.academicTrends?.show(data.dataset);
    window.AcademicLibrary?.catalog(data,state);
    if (!data.items.length) {
      if (data.dataset !== 'demo' && !state.has('q') && !state.has('type') && !state.has('topic') && !state.has('page')
            && results.querySelector('.empty-state h3')?.textContent === '暂无已发布成果') {
        results.querySelector('.empty-state').append(' ', route('浏览演示数据',new URLSearchParams({dataset:'demo'}),'page-link'));
      }
      return;
    }
    const cards = [...results.querySelectorAll('article[data-work-id]')];
    const works = new Map(data.items.map(w => [w.id,w]));
    const choices = [];
    for (const card of cards) {
      const work = works.get(card.dataset.workId);
      if (!work) continue;
      const choose = el('input','choose-work');
      choose.type = 'checkbox';
      choose.value = work.id;
      choose.setAttribute('aria-label','选择 ' + work.title);
      choices.push(choose);
      const head = el('div','card-info');
      head.append(choose,card.querySelector('.result-type'));
      if (work.oaStatus === 'OPEN' && work.type === 'PAPER') head.append(el('span','open-label','开放获取'));
      if (work.ccfJournal) head.append(el('span','venue-label','CCF ' + work.ccfJournal.tier));
      if (work.lifecycleState === 'RETRACTED') head.append(el('span','venue-label','已撤回'));
      if (work.citationCount != null) head.append(el('span','citation-count','被引 ' + work.citationCount));
      if (window.AcademicLibrary) head.append(window.AcademicLibrary.favorite(work));
      card.prepend(head);
      const foot = el('div','record-tools');
      foot.append(tools.cite(work));
      if (work.doi) {
        const link = external('DOI · ' + work.doi,'https://doi.org/' + work.doi.split('/').map(encodeURIComponent).join('/'),'doi-link');
        if (link) foot.append(link);
      }
      card.append(foot);
    }
    const batch = el('div','batch-tools');
    const bar = tools.exportBar(() => {
      const selected = choices.filter(c => c.checked).map(c => works.get(c.value));
      return selected.length ? selected : data.items;
    });
    bar.title = '未勾选时导出本页，勾选后仅导出选中成果';
    batch.append(selectAll(choices,data.items.length),bar);
    const graph = results.querySelector(':scope > a[href*="view=network"]');
    if (graph) {
      graph.textContent = '共著网络';
      batch.append(graph);
    }
    cards[0]?.before(batch);
  }

  function keywords(work,header) {
    const raw = work.details?.keywords;
    const terms = Array.isArray(raw) ? raw.filter(t => typeof t === 'string' && t.trim()) : [];
    const fallback = [...new Set([...(work.paperThemes || []),...(work.fields || []).map(f => f.fieldName)].filter(Boolean))];
    if (!terms.length && !fallback.length) return;
    const line = el('div','topic-links record-terms');
    line.append(el('span',null,terms.length ? '关键词' : '主题与领域'));
    for (const term of (terms.length ? terms : fallback).slice(0,12)) {
      const filter = !terms.length && work.fields?.some(f => f.fieldName === term) ? {field:term} : {q:term};
      line.append(route(term, new URLSearchParams({dataset:dataset(work),revision:work.revision,...filter})));
    }
    header.append(line);
  }

  function pdfActions(work,actions) {
    const info = work.paperAccess;
    if (work.oaStatus !== 'OPEN' || work.lifecycleState !== 'ACTIVE' || !info?.oaPdfUrl) return;
    const reader = external('阅读 PDF',info.oaPdfUrl,'primary-button');
    if (!reader) return;
    const button = el('button','secondary-button','下载 PDF');
    button.type = 'button';
    const note = el('span','download-status');
    note.setAttribute('role','status');
    button.addEventListener('click',async () => {
      button.disabled = true;
      note.textContent = '正在读取开放全文…';
      window.academicTrends?.download(work.id);
      try {
        // Do not send credentials, proxy arbitrary URLs through the API or count simple page views.
        const response = await fetch(reader.href,{credentials:'omit',referrerPolicy:'no-referrer',
          signal:AbortSignal.timeout(30000)});
        if (!response.ok || !response.body || Number(response.headers.get('content-length')) > 64000000) throw Error();
        const stream = response.body.getReader(), chunks = [];
        let bytes = 0;
        while (true) {
          const {done,value} = await stream.read();
          if (done) break;
          if ((bytes += value.length) > 64000000) { await stream.cancel(); throw Error(); }
          chunks.push(value);
        }
        const blob = new Blob(chunks,{type:'application/pdf'});
        if (!(await blob.slice(0,5).text()).startsWith('%PDF-')) throw Error();
        tools.save(blob,work.title.replace(/[\\/:*?"<>|]/g,'_').slice(0,100) + '.pdf');
        note.textContent = '已交给浏览器保存。';
      } catch {
        note.replaceChildren('无法直接下载，请在',external('来源阅读页',reader.href),'中使用下载或另存为。');
      } finally { button.disabled = false; }
    });
    actions.append(reader,button,note);
  }

  function connections(work, host) {
    const container = el('div','connections');
    host.append(container);
    function group(title, rows, empty, note) {
      const section = el('section','detail-section');
      section.append(el('h3',null,title));
      if (!rows?.length) section.append(el('p','result-meta',empty));
      else {
        if (note) section.append(el('p','result-meta',note));
        const list = el('ol');
        for (const row of rows) {
          const item = el('li');
          const params = new URLSearchParams(location.search);
          params.set('work',row.id);
          params.set('revision',work.revision);
          const meta = [row.lifecycleState === 'RETRACTED' && '已撤回',row.year,row.venue,row.reason].filter(Boolean).join(' · ');
          item.append(route(row.title,params));
          if (meta) item.append(el('p','result-meta',meta));
          list.append(item);
        }
        section.append(list);
      }
      return section;
    }
    async function load() {
      container.textContent = '正在查找关联论文…';
      try {
        const response = await fetch('/api/works/' + encodeURIComponent(work.id) + '/connections?revision=' +
          encodeURIComponent(work.revision), {signal:AbortSignal.timeout(12000)});
        if (!response.ok) throw Error();
        const data = await response.json();
        if (!container.isConnected) return;
        container.replaceChildren(
          group('引用本文的论文',data.citing,'当前目录暂无可匹配的引用记录，实际被引次数以来源统计为准。','根据本站收录的参考文献匹配，最多显示 20 篇。'),
          group('相关论文',data.related,'尚无足够信息推荐相关论文。'));
      } catch {
        const retry = el('button','page-link','重试');
        retry.type = 'button';
        retry.addEventListener('click',load);
        container.replaceChildren('关联论文暂时不可用。',retry);
      }
    }
    load();
  }

  function detail({detail:{work,detail}}) {
    const actions = detail.querySelector('.detail-actions');
    const header = detail.querySelector('.detail-header');
    window.AcademicLibrary?.detail(actions,work);
    keywords(work,header);
    const links = el('div','record-tools');
    links.append(tools.cite(work));
    if (work.type === 'PAPER') {
      pdfActions(work,links);
      connections(work,detail);
    }
    header.append(links);
  }

  document.addEventListener('academic:catalog',catalog);
  document.addEventListener('academic:detail',detail);
  const state = new URLSearchParams(location.search);
  if (!state.has('work') && state.get('view') !== 'statistics') window.academicTrends?.show(state.get('dataset'));
})();
