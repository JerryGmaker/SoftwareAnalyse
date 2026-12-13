import {original,node, button, form, facts, paging, controls, params} from './ui.js';

export const reasonField = {type:'textarea', required:true, maxLength:2000};
export const evidenceField = {type:'url', required:true, maxLength:2048};

export function json(data) { return node('pre', JSON.stringify(data,null,2)); }

export function open(view, action) {
  return async () => {
    view.status.textContent = '';
    try { await action(); }
    catch (error) { if (!view.signal.aborted) view.status.textContent = error.message; }
  };
}

export function post(view, endpoint, body = {}) {
  return view.api(endpoint,{method:'POST',body});
}

// Keep the same idempotency key when a failed request is retried with unchanged inputs.
export function uniqueRequest() {
  let previous, key;
  return payload => {
    const signature = JSON.stringify(payload);
    if (signature !== previous) {
      previous = signature;
      const bytes = crypto.getRandomValues(new Uint8Array(16));
      key = Array.from(bytes, byte => byte.toString(16).padStart(2,'0')).join('');
    }
    return {...payload,requestKey:key};
  };
}

export function listView(host, view, endpoint, options = {}) {
  const {filters = [], rowLabel = row => row.title || row.name || row.id || row.targetLabel, show, rowsKey = 'items', metrics = []} = options;
  const results = node('div',null,'migration-stack');
  const details = node('div',null,'migration-stack');
  results.classList.add('queue-results');
  let scope = {}, snapshot, generation = 0;
  async function load(page = 0) {
    const ticket = ++generation;
    const data = await view.api(endpoint + (endpoint.includes('?') ? '&' : '?') + params({...scope,page,size:20,snapshot}));
    if (view.signal.aborted || ticket !== generation) return;
    snapshot = data.snapshot;
    const rows = data[rowsKey] || [];
    const list = node('div',null,'queue-rows');
    for (const row of rows) {
      const item = node('article');
      const selected = async () => {
        details.replaceChildren();
        if (show) await show(details,row,load);
        else details.append(json(row));
        if (details.children.length) details.scrollIntoView({block:'nearest'});
      };
      const label = rowLabel(row);
      const choice = button(label || '查看记录',open(view,selected));
      item.append(label && [row.title,row.name,row.targetLabel].includes(label) ? original(choice) : choice);
      if (row.state || row.lifecycleState || row.revision != null) {
        const labels = {ACTIVE:'有效',RETRACTED:'已失效',DELETED:'已删除',OPEN:'待处理',REJECTED:'已驳回',ADOPTED:'已采纳',KEPT:'保留未匹配'};
        const state = row.state || row.lifecycleState;
        item.append(node('p',[labels[state] || state,row.revision != null ? 'R' + row.revision : ''].filter(Boolean).join(' · ')));
      }
      list.append(item);
    }
    results.replaceChildren();
    if (metrics.length) results.append(facts(metrics.map(([label,key]) => [label,data[key]])));
    results.append(rows.length ? list : node('p','暂无记录','queue-empty'));
    if (data.page > 0 || data.total > data.size) results.append(paging(data, page => open(view,() => load(page))()));
  }
  const refresh = button('刷新列表',open(view,() => {
    snapshot = undefined;
    details.replaceChildren();
    return load();
  }));
  if (filters.length) {
    const search = form(filters,'查找',async values => {
      scope = Object.fromEntries(values);
      snapshot = undefined;
      details.replaceChildren();
      await load();
    },view.status);
    search.classList.add('queue-filter');
    search.append(controls(search.querySelector('button[type=submit]'),refresh));
    host.append(search);
  } else host.append(controls(refresh));
  host.append(results,details);
  return load;
}
