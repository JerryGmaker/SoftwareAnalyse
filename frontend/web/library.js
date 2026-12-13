// Public pages never send anonymous visits to a later account. Each request is
// tied to the active tab's existing bearer token, with no library data cached locally.
(() => {
  'use strict';

  const filters = new Set([
    'q','variant','type','scholar','institution','field','venue','publisher','oa','topic','author','sourceInstitution',
    'excludeRetracted','booleanQuery','openFulltext','ccfTier','jcr','cas','institutionScope','includeDescendants',
    'patentInventor','patentApplicant','patentHolder','patentNumber','grantBasis','projectLead','funder',
    'projectNumber','awardName','awardAuthority','awardObject','from','to'
  ]);
  const options = new Set(['dataset','sort','size','keyword','complete']);
  const token = () => {
    try { return sessionStorage.getItem('academic-workspace-session'); }
    catch { return null; }
  };
  let selection;

  async function post(action, body) {
    const session = token();
    if (!session) throw Object.assign(new Error('请先登录'), {status:401});
    const response = await fetch('/api/me/library/' + action, {
      method:'POST', credentials:'omit', redirect:'error', cache:'no-store',
      headers:{'Content-Type':'application/json', Authorization:'Bearer ' + session},
      body:JSON.stringify(body)
    });
    const result = await response.json().catch(() => null);
    if (token() !== session) throw Object.assign(new Error('会话已变更'), {status:401});
    if (!response.ok || result == null)
      throw Object.assign(new Error(result?.message || '暂时无法同步个人文献库'), {status:response.status});
    return result;
  }

  function catalog(data, state) {
    selection = null;
    if (!token()) return;
    const workIds = data.items.map(work => work.id);
    if (workIds.length) {
      selection = post('selection', {workIds}).then(ids => Array.isArray(ids) ? new Set(ids) : null, () => null);
    }
    const query = {};
    let filtered = false;
    for (const [key, value] of state) {
      if (!value || !(filters.has(key) || options.has(key))) continue;
      if (filters.has(key)) filtered = true;
      (query[key] ??= []).push(value);
    }
    if (!filtered || data.page > 0) return;
    const summary = document.querySelector('#result-summary');
    const active = selection, search = location.search;
    post('search', query).catch(error => {
      if (selection !== active || location.search !== search || !summary) return;
      const note = document.createElement('small');
      note.className = 'library-meta';
      note.textContent = error.status === 401 ? ' 登录已过期，本次检索未记录。' : ' 本次检索未同步到文献库。';
      summary.append(note);
    });
  }

  function signIn(work) {
    const login = document.createElement('a');
    login.href = 'account.html?' + new URLSearchParams({
      returnWork:work.id, dataset:work.simulated ? 'demo' : 'real'
    }) + '#login';
    login.className = 'page-link library-favorite';
    login.textContent = '登录收藏';
    return login;
  }

  function favorite(work, selected = selection) {
    if (!token()) return signIn(work);
    const button = document.createElement('button');
    button.className = 'secondary-button library-favorite';
    button.type = 'button';
    let saved = false;
    function update(value) {
      saved = value;
      button.textContent = saved ? '已收藏' : '收藏';
      button.setAttribute('aria-pressed', String(saved));
      button.title = saved ? '取消收藏' : '添加到我的文献库';
    }
    update(false);
    if (selected) {
      button.disabled = true;
      selected.then(ids => {
        update(Boolean(ids?.has(work.id)));
        button.disabled = false;
      });
    }
    button.addEventListener('click', async () => {
      const warning='取消收藏也会移除该条目的文件夹和标签，确认继续？';
      if (saved && !window.confirm(window.uiText?.(warning)??warning)) return;
      button.disabled = true;
      try {
        if (saved) await post('remove', {section:'favorites', key:work.id});
        else await post('favorite', {workId:work.id});
        update(!saved);
      } catch (error) {
        if (error.status === 401) button.replaceWith(signIn(work));
        else {
          button.textContent = '同步失败，重试';
          button.title = error.message;
        }
      } finally { button.disabled = false; }
    });
    return button;
  }

  function detail(actions, work) {
    if (!token()) { actions.append(signIn(work)); return; }
    const reading = post('reading', {workId:work.id});
    const selected = reading.then(result => new Set(result.saved ? [work.id] : []), () => null);
    const progress = document.createElement('a');
    progress.href = 'account.html#reading';
    progress.className = 'page-link';
    progress.textContent = '阅读记录';
    actions.append(favorite(work, selected), progress);
    reading.then(result => {
      progress.textContent = '阅读进度 ' + result.progress + '%';
      progress.title = '在文献库中更新阅读进度';
    }, error => {
      progress.textContent = error.status === 401 ? '登录已过期' : '阅读记录未同步';
    });
  }

  window.AcademicLibrary = {catalog, favorite, detail};
  window.addEventListener('pageshow', event => {
    if (event.persisted) location.reload();
  });
})();
