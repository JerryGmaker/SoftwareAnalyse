(() => {
  'use strict';

  const panel = document.querySelector('#trends');
  if (!panel) return;
  const number = new Intl.NumberFormat('zh-CN');
  let dataset;
  let days = 7;
  let vocabulary;
  let pending;
  let fetching;
  let loadedAt = 0;

  function el(tag, title, className) {
    const item = document.createElement(tag);
    if (title) item.textContent = title;
    if (className) item.className = className;
    return item;
  }

  const header = el('div', '', 'trends-head');
  const title = el('h2', '站内热榜');
  const periods = el('div', '', 'trends-switch');
  periods.setAttribute('role', 'group');
  periods.setAttribute('aria-label', '热榜时间范围');
  const grid = el('div', '', 'trends-grid');
  grid.setAttribute('aria-live', 'polite');
  const note = el('details', '', 'trends-note');
  const about = el('summary','榜单统计规则');
  const guide = el('p');
  about.prepend(el('span','','icon i-info'));
  note.append(about,guide);
  header.append(title, periods);
  const buttons = [7, 30].map(value => {
    const button = el('button', '近 ' + value + ' 天');
    button.type = 'button';
    button.addEventListener('click', () => {
      days = value;
      load();
    });
    periods.append(button);
    return {button, value};
  });
  panel.replaceChildren(header, grid, note);

  function list(kind, items) {
    const keyword = kind === 'keywords';
    const section = el('section');
    const heading = el('h3', keyword ? '搜索热词' : '下载热榜');
    heading.prepend(el('span','', keyword ? 'icon i-flame' : 'icon i-download'));
    section.append(heading);
    if (!items.length) {
      section.append(el('p', keyword ? '暂无达到展示门槛的学术词' : '暂无论文下载请求', 'trends-empty'));
      return section;
    }
    const rows = el('ol', '', 'trends-list');
    for (const item of items) {
      const row = el('li');
      const label = keyword ? (/^(ai|ml|llms?|nlp|gpt|rag|cnn|gnn|bert)$/.test(item.term)
        ? item.term.toUpperCase() : item.term) : item.title;
      const link = el('a');
      const term = el('bdi',label);
      term.translate = false;
      term.title = label;
      link.append(term);
      const params = new URLSearchParams({dataset});
      params.set(keyword ? 'q' : 'work', keyword ? item.term : item.id);
      link.href = '?' + params;
      link.dataset.route = '';
      link.setAttribute('aria-label', (keyword ? '检索热词 ' : '查看论文 ') + label);
      if (keyword) link.addEventListener('click', () => search(item.term, dataset));
      row.append(link, el('span', number.format(item.requests) + ' 次'));
      rows.append(row);
    }
    section.append(rows);
    return section;
  }

  function load() {
    fetching = readRanking();
    return fetching;
  }

  async function readRanking() {
    pending?.abort();
    const request = new AbortController();
    pending = request;
    title.textContent = dataset === 'demo' ? '演示库热榜' : '站内热榜';
    for (const {button, value} of buttons) button.setAttribute('aria-pressed', String(value === days));
    grid.setAttribute('aria-busy', 'true');
    grid.replaceChildren(el('p', '正在读取热榜…', 'trends-empty'));
    note.hidden = true;
    const timeout = setTimeout(() => request.abort(), 10000);
    try {
      const response = await fetch('/api/trends?' + new URLSearchParams({dataset, days}), {
        signal: request.signal, cache: 'no-store', redirect: 'error'
      });
      if (!response.ok) throw Error();
      const data = await response.json();
      if (request !== pending) return;
      vocabulary = new Set(data.vocabulary);
      grid.replaceChildren(list('downloads', data.downloads), list('keywords', data.keywords));
      guide.textContent = '下载按站内请求统计。同一网络地址每项每天计一次，学术词至少有 '
        + data.minSearchClients + ' 个不同地址检索后上榜。';
      note.hidden = false;
      loadedAt = Date.now();
    } catch {
      if (request !== pending) return;
      const retry = el('button', '重试', 'secondary-button');
      retry.type = 'button';
      retry.addEventListener('click', load);
      const error = el('p', '热榜暂时不可用 ', 'trends-empty');
      error.append(retry);
      grid.replaceChildren(error);
      loadedAt = 0;
    } finally {
      clearTimeout(timeout);
      if (pending === request) {
        pending = null;
        grid.removeAttribute('aria-busy');
      }
    }
  }

  function show(scope) {
    const next = scope === 'demo' ? 'demo' : 'real';
    if (dataset === next && (pending || Date.now() - loadedAt < 60000)) return fetching;
    dataset = next;
    return load();
  }

  async function submit(activity, body) {
    try {
      const response = await fetch('/api/trends/' + activity, {
        method: 'POST', headers: {'Content-Type': 'application/json'}, redirect: 'error',
        body: JSON.stringify(body), keepalive: true
      });
      if (response.ok) {
        loadedAt = 0;
        if (!panel.closest('[hidden]')) await load();
      }
    } catch { /* The primary action must work even if analytics are unavailable. */ }
  }

  async function search(input, scope) {
    const term = String(input || '').normalize('NFKC').trim().toLowerCase().replace(/[\s\p{Pd}]+/gu, ' ');
    // Only predefined academic terms go to the public trends API. Do not send arbitrary queries.
    if (!term || term.length > 100) return;
    if (!vocabulary) await show(scope);
    if (vocabulary?.has(term)) return submit('search', {term, dataset: scope === 'demo' ? 'demo' : 'real'});
  }

  window.academicTrends = {show, search, download: workId => submit('download', {workId})};
})();
