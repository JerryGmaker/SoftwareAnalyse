// Optional search tools. Ordinary navigation never waits for suggestions or a model.
(() => {
  'use strict';
  const form = document.querySelector('#search-form');
  if (!form) return;
  const control = name => form.elements.namedItem(name);
  const query = control('q');
  const elem = (tag, cls, text) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text != null) node.textContent = text;
    return node;
  };
  function button(text, callback, cls = 'lab-button') {
    const node = elem('button', cls, text);
    node.type = 'button';
    node.addEventListener('click', callback);
    return node;
  }
  function field(text, input) {
    const label = elem('label','lab-field',text);
    label.append(input);
    return label;
  }
  function check(text, checked = false) {
    const node = elem('input');
    node.type = 'checkbox';
    node.checked = checked;
    const label = elem('label','lab-check');
    label.append(node,text);
    return {node, label};
  }
  function input(value, limit = 500) {
    const item = elem('input');
    item.value = value ?? '';
    item.maxLength = limit;
    return item;
  }
  function hint(text) { return elem('p','lab-hint',text); }
  async function api(path, options = {}) {
    const timeout = AbortSignal.timeout(18000);
    const response = await fetch('/api/' + path, {
      ...options, signal: options.signal ? AbortSignal.any([options.signal,timeout]) : timeout,
      cache:'no-store'
    });
    const data = await response.json().catch(() => null);
    if (!response.ok || !data) throw new Error(data?.message || '暂时无法读取数据，请稍后重试。');
    return data;
  }
  const json = (payload, signal, method = 'POST') => ({
    method, signal, body: JSON.stringify(payload), headers: {'Content-Type':'application/json'}
  });
  function dialog(title) {
    const box = elem('dialog','lab-dialog');
    box.setAttribute('aria-labelledby','lab-heading');
    const header = elem('header');
    const heading = elem('h2','',title);
    heading.id = 'lab-heading';
    const dismiss = button('×', () => box.close(), 'lab-close');
    dismiss.setAttribute('aria-label','关闭');
    header.append(heading, dismiss);
    const body = elem('div','lab-body');
    const footer = elem('footer','lab-actions');
    const controller = new AbortController();
    box.addEventListener('close', () => { controller.abort(); box.remove(); }, {once:true});
    box.append(header, body, footer);
    document.body.append(box);
    box.showModal();
    return {body, footer, signal:controller.signal, close:() => box.close()};
  }
  let variants;
  function submit(text, alternatives = []) {
    query.value = text.trim();
    closeHints();
    variants = alternatives.filter(value => value && value !== query.value);
    try { form.requestSubmit(); } finally { variants = null; }
  }
  function setValue(key, value) {
    const item = control(key);
    item.value = value;
    item.dispatchEvent(new Event('input', {bubbles:true}));
  }
  function previewIntent(modal, plan, original) {
    const {body, footer, close} = modal;
    const {filters, alternatives, warnings, mode} = plan;
    const updated = input(filters.q ?? original);
    const fields = elem('div','lab-grid');
    const notes = elem('div','lab-notes');
    const names = {rules:'本地规则',model:'模型建议',fallback:'回退建议'};
    body.replaceChildren(hint((names[mode] || '解析结果') + ' · 原问题「' + original + '」'),
      field('检索词', updated), fields, notes);
    const pending = [];
    for (const [key,label,source] of [['type','成果类型','type'],['from','起始年份','fromYear'],['to','结束年份','toYear']]) {
      const current = control(source);
      const candidate = String(filters[key] ?? current.value);
      const editor = current.cloneNode(true);
      if (editor.options) {
        for (const [index,option] of [...editor.options].entries()) {
          const source = current.options[index];
          option.text = window.uiSource?.(source) ?? source.text;
        }
      }
      editor.removeAttribute('form');
      editor.removeAttribute('aria-label');
      editor.name = 'intent-' + key;
      const conflict = current.value && candidate !== current.value;
      editor.value = conflict ? current.value : candidate;
      fields.append(field(label,editor));
      pending.push({editor,source});
      if (conflict) {
        const line = elem('div','lab-compare');
        const display = value => Array.from(editor.options || []).find(opt => opt.value === value)?.text || value;
        line.append(elem('span','',label + '有冲突'),
          button('保留 ' + display(current.value),()=>{editor.value = current.value;}),
          button('改用 ' + display(candidate),()=>{editor.value = candidate;}));
        notes.append(line);
      }
    }
    const selected = new Set(alternatives);
    if (selected.size) {
      const tags = elem('div','lab-actions');
      tags.append(elem('span','','扩展词'));
      for (const value of selected) {
        const remove = button(value + ' ×',()=>{selected.delete(value); remove.remove(); if (!selected.size) tags.remove();},'lab-chip');
        remove.setAttribute('aria-label','移除扩展词 ' + value);
        tags.append(remove);
      }
      notes.append(tags);
      const changed = hint('检索词已修改，本次不使用原扩展词。');
      updated.addEventListener('input',()=>{
        if (updated.value.trim() !== filters.q && tags.isConnected) tags.replaceWith(changed);
        if (updated.value.trim() === filters.q && changed.isConnected) changed.replaceWith(tags);
      });
    }
    for (const warning of warnings) notes.append(elem('p','lab-alert',warning));
    notes.append(hint('已保留其他筛选条件。确认后将按上方条件检索。'));
    const [,from,to] = pending.map(entry => entry.editor);
    const apply = button('确认检索',()=>{
      const warning = '结束年份不能早于起始年份。';
      to.setCustomValidity(from.value && to.value && +from.value > +to.value ? (window.uiText?.(warning) ?? warning) : '');
      if (pending.some(({editor})=>!editor.reportValidity())) return;
      for (const {source,editor} of pending) setValue(source, editor.value);
      close();
      submit(updated.value, updated.value.trim() === filters.q ? [...selected] : []);
    },'lab-button lab-primary');
    footer.append(apply);
  }
  document.querySelector('#search-intent')?.addEventListener('click',() => {
    const modal = dialog('智能解析');
    const {body,footer,signal,close} = modal;
    const original = input(query.value);
    original.placeholder = '找 2023 至 2025 年软件缺陷预测论文，最好有开源代码。';
    original.required = true;
    const ordinary = button('普通检索',()=>{ close(); submit(original.value); });
    async function parse(allowModel = false) {
      if (!original.value.trim()) { original.focus(); original.reportValidity(); return; }
      const q = original.value.trim();
      body.replaceChildren(hint(allowModel ? '正在请求模型…' : '正在提取年份、类型和检索词…'));
      body.setAttribute('aria-busy','true');
      footer.replaceChildren(ordinary);
      try {
        const plan = await api('works/intent', json({q,allowModel}, signal));
        if (signal.aborted) return;
        previewIntent(modal,plan,q);
        if (!allowModel) {
          const config = await api('works/intent',{signal}).catch(()=>null);
          if (config?.modelAvailable && !signal.aborted) {
            const disclosure = elem('details','lab-model');
            disclosure.append(elem('summary','','使用模型重新解析'),
              hint('仅将原问题发送至已配置的模型服务，不发送账号、笔记或历史。服务可能计费，将替换当前建议。'),
              button('同意发送原问题并解析',()=>parse(true)));
            body.append(disclosure);
          }
        }
      } catch {
        if (!signal.aborted) {
          const originalText=hint(q);
          originalText.translate=false;
          body.replaceChildren(elem('p','lab-alert','解析服务暂时不可用，原问题已保留。'), originalText);
        }
      } finally {
        body.removeAttribute('aria-busy');
      }
    }
    if (original.value.trim()) parse();
    else {
      body.append(field('研究问题',original),hint('先在站内提取检索条件，确认后才执行检索。'));
      footer.append(button('提取条件',()=>parse(),'lab-button lab-primary'));
      original.addEventListener('keydown',e=>{if (e.key==='Enter' && !e.isComposing) parse();});
      original.focus();
    }
  });

  document.querySelector('#search-pdf')?.addEventListener('click',()=>{
    const {body,footer,signal,close} = dialog('PDF 找论文');
    const file = elem('input');
    file.type = 'file'; file.accept = '.pdf,application/pdf';
    const consent = check('我有权上传此文件，同意在站内提取首页文字。');
    const status = hint('支持 5 MB 以内的 PDF。文件传至本站解析，不保留原件。也可手动输入。');
    status.setAttribute('role','status');
    const doi = input('',300), title = input('');
    const read = button('提取首页', async ()=>{
      const source = file.files[0];
      if (!source || !consent.node.checked || source.size > 5242880) return;
      read.disabled = true; file.disabled = true;
      status.textContent = '正在读取首页文字…';
      try {
        const result = await api('works/pdf-candidate',{method:'POST',signal,
          headers:{'Content-Type':'application/pdf','X-PDF-Consent':'extract-first-page'},body:source});
        doi.value = result.doi || '';
        title.value = result.title || '';
        status.textContent = result.warning || '请核对候选内容，可改正或手动填写。';
      } catch {status.textContent = '文件读取失败。请确认格式或手动填写。';}
      finally { file.value = ''; file.disabled = false; consent.node.checked = false; }
    });
    function ready() {
      const tooLarge = file.files[0]?.size > 5242880;
      read.disabled = tooLarge || !file.files[0] || !consent.node.checked || file.disabled;
      if (file.files[0]) status.textContent = tooLarge ? '文件超过 5 MB，请手动填写。' : '待确认上传。仅提取首页文字，不保留原件。';
    }
    ready();
    file.addEventListener('change',()=>{
      if (file.files[0]) {
        doi.value = title.value = '';
        consent.node.checked = false;
      }
      ready();
    });
    consent.node.addEventListener('change',ready);
    body.append(field('选择 PDF',file), consent.label, read, status, field('DOI',doi),field('题名',title));
    for (const [editor,caption] of [[title,'按题名检索'],[doi,'按 DOI 检索']]) {
      footer.append(button(caption,()=>{
        if (!editor.value.trim()) {editor.focus();status.textContent = '请先手动填写或提取首页。';return;}
        close(); setValue('type','PAPER'); submit(editor.value);
      },'lab-button' + (editor===doi ? ' lab-primary' : '')));
    }
  });

  // The listbox is outside the clipped search field so it stays usable on narrow screens.
  const hints = elem('div','lab-suggestions');
  hints.id = 'lab-suggestions';
  hints.hidden = true;
  hints.setAttribute('role','listbox');
  hints.setAttribute('aria-label','目录建议');
  query.autocomplete = 'off';
  query.setAttribute('role','combobox');
  query.setAttribute('aria-controls',hints.id);
  query.setAttribute('aria-autocomplete','list');
  query.setAttribute('aria-expanded','false');
  document.body.append(hints);
  const fieldNames = {title:'题名', author:'作者', institution:'历史署名机构', venue:'发表载体', correction:'可能想找',
    from:'起始年份',to:'结束年份',publisher:'出版商',sourceInstitution:'来源机构'};
  let timer, hintRequest, cursor = -1, undo;
  function closeHints() {
    clearTimeout(timer);
    hintRequest?.abort();
    hints.hidden = true;
    hints.replaceChildren();
    cursor = -1;
    query.setAttribute('aria-expanded','false');
    query.removeAttribute('aria-activedescendant');
  }
  function positionHints() {
    if (hints.hidden) return;
    const rect = query.getBoundingClientRect();
    if (!rect.width || rect.bottom < 0 || rect.top > innerHeight) { closeHints(); return; }
    const width = Math.min(innerWidth-20,Math.max(rect.width,360));
    hints.style.left = Math.min(innerWidth-width-10, Math.max(10,rect.left)) + 'px';
    hints.style.width = width + 'px';
    const above = innerHeight - rect.bottom < 160 && rect.top > innerHeight - rect.bottom;
    hints.style.maxHeight = Math.max(80,Math.min(340,(above ? rect.top : innerHeight-rect.bottom)-14)) + 'px';
    hints.style.top = above ? 'auto' : rect.bottom + 8 + 'px';
    hints.style.bottom = above ? (innerHeight-rect.top+8) + 'px' : 'auto';
  }
  function chooseSuggestion({field,value,label}) {
    closeHints();
    undo?.remove();
    const text = query.value;
    const key = ['author','institution','venue'].includes(field) ? field : 'q';
    const previous = control(key).value;
    if (field === 'institution') {
      const select = control(key);
      if (![...select.options].some(opt => opt.value === value)) select.add(new Option(label,value));
      select.disabled = false;
    }
    if (key !== 'q') query.value = '';
    control(key).value = value;
    if (key !== 'q') control(key).dispatchEvent(new Event('input',{bubbles:true}));
    undo = elem('div','lab-undo');
    undo.append(elem('span','',fieldNames[field] + ' · ' + label),button('恢复原词',()=>{
      if (key !== 'q') setValue(key,previous);
      query.value = text;
      undo.remove();
      query.focus();
    },'lab-text-button'));
    document.querySelector('.search-line').after(undo);
    query.focus();
  }
  function requestHints(event) {
    closeHints();
    undo?.remove();
    const q = query.value.trim();
    if (event.isComposing || q.length<2 || q.length>80 || /^(?:https?:|doi:|10\.\d|arxiv:|\d{4}\.)/i.test(q)) return;
    const params = new URLSearchParams({q,dataset:control('dataset').value});
    const state = new URLSearchParams(location.search);
    if (state.has('revision') && (state.get('dataset')||'real')===params.get('dataset')) params.set('revision',state.get('revision'));
    const request = new AbortController();
    hintRequest = request;
    timer = setTimeout(async()=>{
      try {
        const options = await api('works/completions?'+params,{signal:request.signal});
        if (request.signal.aborted || document.activeElement!==query || query.value.trim()!==q) return;
        for (const option of options) {
          if (option.field==='author' && control('author').disabled) continue;
          const row = elem('div','lab-option');
          row.id = 'suggestion-' + hints.children.length;
          row.setAttribute('role','option');
          row.setAttribute('aria-selected','false');
          const suggestion = elem('span','',option.label);
          suggestion.translate = false;
          row.append(elem('span','',fieldNames[option.field] || '建议'),suggestion);
          row.addEventListener('mousedown',e=>e.preventDefault());
          row.addEventListener('click',()=>chooseSuggestion(option));
          hints.append(row);
        }
        if (!hints.childElementCount) return;
        hints.hidden = false;
        query.setAttribute('aria-expanded','true');
        positionHints();
      } catch { /* A completion failure must never block ordinary search. */ }
    }, 280);
  }
  query.addEventListener('input',requestHints);
  query.addEventListener('blur',closeHints);
  form.addEventListener('submit',closeHints);
  control('dataset').addEventListener('change',closeHints);
  addEventListener('scroll',positionHints,{passive:true});
  addEventListener('resize',positionHints,{passive:true});
  query.addEventListener('keydown',event=>{
    if (hints.hidden || event.isComposing) return;
    if (event.key === 'Escape') { event.preventDefault();closeHints();return; }
    if (event.key === 'Enter' && cursor>=0) {
      event.preventDefault();
      hints.children[cursor].click();
      return;
    }
    if (!['ArrowDown','ArrowUp'].includes(event.key)) return;
    event.preventDefault();
    const count = hints.children.length;
    if (cursor>=0) hints.children[cursor].setAttribute('aria-selected','false');
    cursor = event.key === 'ArrowDown' ? (cursor+1)%count : cursor<0 ? count-1 : (cursor-1+count)%count;
    const active = hints.children[cursor];
    active.setAttribute('aria-selected','true');
    active.scrollIntoView({block:'nearest'});
    query.setAttribute('aria-activedescendant',active.id);
  });

  function workLink(item,state) {
    const url = new URL(location.href);
    url.search = state.toString();
    url.searchParams.set('work',item.id);
    url.hash = '';
    const link = elem('a','lab-link',item.title);
    link.translate = false;
    link.href = url.href;
    link.dataset.route = '';
    return link;
  }
  function hybrid(params,state,signal) {
    const modal = dialog('混合检索');
    const {body,footer} = modal;
    signal.addEventListener('abort',modal.close,{once:true,signal:modal.signal});
    const rerank = check('优先题名直接命中');
    const note = hint('在当前筛选范围内按相关度重排，仅展示前 10 项。');
    const list = elem('ol','lab-list');
    const status = hint('');
    status.setAttribute('role','status');
    body.append(note,rerank.label,status,list);
    const run = button('重新计算',load,'lab-button lab-primary');
    footer.append(button('返回普通结果',modal.close),run);
    async function load() {
      run.disabled = true;
      rerank.node.disabled = true;
      list.replaceChildren();
      status.textContent = '正在融合关键词与概念排序…';
      const scope = new URLSearchParams(params);
      if (rerank.node.checked) scope.set('rerank','true');
      try {
        const data = await api('works/hybrid?'+scope,{signal:modal.signal});
        status.textContent = data.note + (data.items.length ? '' : ' 暂无匹配项。');
        for (const {item,keywordRank,conceptRank} of data.items) {
          const line = elem('li');
          const reasons = [item.year,keywordRank && '关键词第 ' + keywordRank + ' 名',conceptRank && '概念第 ' + conceptRank + ' 名'];
          line.append(workLink(item,state),hint(reasons.filter(Boolean).join(' · ')));
          list.append(line);
        }
      } catch { status.textContent = '混合检索暂时不可用，原结果已保留。'; }
      finally { run.disabled = false; rerank.node.disabled = false; }
    }
    load();
  }
  function relax(params,results,signal) {
    const box = elem('div','lab-relax');
    const status = hint('查看单独移除一项筛选后可得到的结果数。');
    const run = button('预览放宽条件',async()=>{
      run.disabled = true;
      status.textContent = '正在计算候选范围…';
      try {
        const out = await api('works/relax?'+params,{signal});
        if (signal.aborted) return;
        run.remove();
        status.textContent = '点击对应选项后移除该条件并重新检索。';
        for (const {remove,total} of out.options) {
          const choice = button('移除' + fieldNames[remove] + ' · ' + total + ' 项',
            ()=>window.AcademicSearchNavigate({[remove]:null,page:null}),'lab-chip');
          box.append(choice);
        }
      } catch { status.textContent = '预览暂不可用，仍可手动调整筛选。'; }
      finally { run.disabled = false; }
    });
    box.append(status,run);
    results.append(box);
  }
  function explain(item,card,q,exact) {
    const matches = [];
    const needle = String(item.expandedMatchQuery || q).toLocaleLowerCase();
    const has = value => value?.toLocaleLowerCase().includes(needle);
    if (has(item.doi)) matches.push('DOI');
    if (has(item.identifier)) matches.push('编号');
    if (has(item.title)) matches.push('题名');
    if (has(item.abstractSnippet)) matches.push('摘要');
    if (has(item.venue)) matches.push('发表载体');
    if (item.contributors?.some(c=>has(c.name))) matches.push('作者');
    const caption = [item.expandedMatchQuery && '扩展词「' + item.expandedMatchQuery + '」',
      matches.length ? matches.join('、')+'命中' : exact ? '精确匹配' : '分词或索引字段命中'];
    const reason = card.querySelector('.result-match') || elem('p','result-match');
    reason.textContent = caption.filter(Boolean).join(' · ');
    if (!reason.parentElement) card.querySelector('.result-meta,.result-title')?.after(reason);
  }
  const normalizeDoi = raw => (raw || '').trim().toLowerCase().replace(/^(?:https?:\/\/(?:dx\.)?doi\.org\/|doi:\s*)/,'');
  const normalizeTitle = raw => (raw || '').toLowerCase().replace(/[^\p{L}\p{N}]/gu,'');
  let latest;
  async function external(data, outside, signal) {
    if (!latest || latest.signal.aborted || !data.items.length) return;
    const {params,state,results,signal:local} = latest;
    const rows = [...outside.children];
    const dois = data.items.map(item=>normalizeDoi(item.doi));
    const titles = data.items.map(item=>item.title).filter(title=>title && title.length<=500 && !/[\u0000-\u001f\u007f-\u009f]/.test(title)).slice(0,24);
    const clean = () => results.querySelectorAll('.lab-external').forEach(item=>item.remove());
    signal.addEventListener('abort',clean,{once:true});
    let matches = {}, titleMatches = [];
    if (dois.some(Boolean) || titles.length) {
      try {
        const body = {dataset:params.get('dataset'),revision:Number(params.get('revision')),dois:dois.filter(Boolean).slice(0,100),titles};
        ({matches,titleMatches=[]} = await api('works/local-matches',json(body,signal)));
      } catch { /* External versions stay visible if the local check failed. */ }
    }
    if (signal.aborted || local.aborted) return;
    let grouped = 0;
    for (const [index,row] of rows.entries()) {
      const match = matches[dois[index]];
      if (match) {
        const card = [...results.querySelectorAll('[data-work-id]')].find(item=>item.dataset.workId===match.id);
        if (card) {
          const shared = elem('details','lab-external');
          shared.append(elem('summary','','相同 DOI · 查看外部来源'),row.querySelector('ul'));
          card.append(shared);
          row.remove();
          grouped++;
        } else {
          const link = workLink(match,state);
          link.textContent = '相同 DOI · 查看站内记录';
          row.append(link);
        }
      } else {
        const title = normalizeTitle(data.items[index].title);
        const possible = title && [...latest.data.items,...titleMatches].find(item=>
          normalizeTitle(item.title)===title && (!dois[index] || !normalizeDoi(item.doi)));
        if (possible) {
          const link = workLink(possible,state);
          link.textContent = '查看同题名站内记录';
          row.append(hint('同题名记录缺少 DOI，保留为疑似重复记录。'),link);
        }
      }
    }
    if (grouped) document.querySelector('#external-search-status').append(' · ' + grouped + ' 项已合并至站内结果');
  }

  const token = () => { try { return sessionStorage.getItem('academic-workspace-session'); } catch { return null; } };
  function feed({state,params,signal}) {
    const rail = document.querySelector('.catalog-rail');
    if (!rail || [...state.keys()].some(key=>!['dataset','revision','view','size'].includes(key))) return;
    const block = elem('details','lab-feed');
    const summary = elem('summary','','最新论文与兴趣推荐');
    const body = elem('div','lab-body');
    block.append(summary,body);
    rail.prepend(block);
    let busy = false;
    const dataset = params.get('dataset');
    const revision = params.get('revision');
    const endpoint = 'me/search-feed?dataset='+dataset;
    async function load(method = 'GET',settings) {
      if (busy || signal.aborted) return;
      const session = token();
      busy = true;
      body.replaceChildren(hint('正在读取…'));
      try {
        let data;
        if (session) {
          const headers = {Authorization:'Bearer '+session,'Content-Type':'application/json'};
          if (method !== 'GET') await api(endpoint,{method,signal,headers,body:settings && JSON.stringify(settings)});
          if (session!==token()) return;
          data = await api(endpoint+'&revision='+revision,{signal,headers});
        } else {
          data = await api('works?'+new URLSearchParams({dataset,revision,type:'PAPER',excludeRetracted:'true',sort:'year',size:6}),{signal});
        }
        if (signal.aborted || session!==token()) return;
        body.replaceChildren();
        const pref = data.preferences;
        if (pref) {
          const toggle = check('根据兴趣和收藏推荐',pref.enabled);
          const interest = input(pref.interest,100);
          interest.placeholder = '如 软件缺陷预测';
          const actions = elem('div','lab-actions');
          actions.append(button('保存偏好',()=>{
            const text = interest.value.trim();
            load('PUT',{enabled:toggle.node.checked,interest:text,muted:pref.muted.filter(term=>term!==text || text===pref.interest)});
          }),button('重置',()=>load('DELETE'),'lab-text-button'));
          body.append(toggle.label,hint('开启后也会参考你关注的学者和公开专题。'),field('兴趣词',interest),actions);
          if (pref.muted.length) body.append(hint('已减少推荐 · '+pref.muted.join('、')));
        } else {
          const account = elem('a','lab-link','登录后按兴趣与收藏推荐');
          account.href = 'account.html' + (dataset === 'demo' ? '?dataset=demo' : '') + '#login';
          body.append(account);
        }
        for (const item of data.items) {
          const entry = elem('div','lab-recommendation');
          const why = hint([item.year,item.reason || '最新发表'].filter(Boolean).join(' · '));
          if (item.topic && pref) why.append(' ',button('减少此类',()=>load('PUT',{...pref,muted:[...pref.muted,item.topic]}),'lab-text-button'));
          entry.append(workLink(item,state),why);
          body.append(entry);
        }
        if (!data.items.length) body.append(hint('当前目录暂无可推荐的论文。'));
      } catch {
        if (!signal.aborted) body.replaceChildren(hint('暂时无法读取推荐，请核对登录状态。'),button('重试',()=>load()));
      } finally { busy = false; }
    }
    block.addEventListener('toggle',()=>{ if (block.open) load(); else body.replaceChildren(); });
    signal.addEventListener('abort',()=>block.remove(),{once:true});
    addEventListener('pagehide',()=>{block.open = false;body.replaceChildren();},{signal});
  }
  document.addEventListener('academic:catalog',({detail})=>{
    const {state,data,results,signal} = detail;
    if (!signal || signal.aborted) return;
    const params = new URLSearchParams(detail.params);
    for (const key of ['quick','preferExact','page','size','sort']) params.delete(key);
    params.set('revision',data.revision);
    latest = {data,state,results,params,signal};
    feed(latest);
    const q = params.get('q');
    if (q) {
      const run = button('混合检索',()=>hybrid(params,state,signal),'page-link');
      (results.querySelector('.search-suggestions') || document.querySelector('#result-summary')).append(' ',run);
      const cards = results.querySelectorAll('[data-work-id]');
      data.items.forEach((item,i)=>{if (cards[i]) explain(item,cards[i],q,data.exactLookup);});
    }
    if (!data.items.length && !data.page && ['from','to','venue','publisher','sourceInstitution','institution'].some(key=>params.has(key)))
      relax(params,results,signal);
  });
  window.AcademicSearchLab = {variantsFor:()=>variants,external};
})();
