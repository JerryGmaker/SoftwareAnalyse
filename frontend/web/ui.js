export function node(tag, text, className) {
  const element = document.createElement(tag);
  if (text != null) element.textContent = text;
  if (className) element.className = className;
  return element;
}

// Keep values supplied by people and data sources out of the interface dictionary.
export function original(element) {
  element.translate = false;
  return element;
}

export function literal(value) {
  return original(node('span', value));
}

// Separate data and labels so that changing language never changes a title, name or saved query.
export function inline(element, parts, separator = ' · ') {
  const values = parts.filter(value => value !== null && value !== undefined && value !== false && value !== '');
  values.forEach((value, index) => {
    if (index) element.append(separator);
    element.append(value);
  });
  return element;
}

export function uiText(source) {
  return window.uiText?.(source) ?? source;
}

export function button(text, run) {
  const element = node('button', text, 'secondary-button');
  element.type = 'button';
  element.addEventListener('click', run);
  return element;
}

export function link(text, href) {
  const element = node('a', text, 'page-link');
  element.href = href;
  return element;
}

export function field(title, name, {value, type = 'text', options, required = false, maxLength} = {}) {
  const label = node('label', title, 'field');
  const control = node(options ? 'select' : type === 'textarea' ? 'textarea' : 'input');
  control.name = name;
  if (options) {
    for (const [key, text] of Object.entries(options)) control.add(new Option(text, key));
  } else if (control.tagName === 'INPUT') {
    control.type = type;
  }
  if (type === 'checkbox') control.checked = Boolean(value);
  else if (value != null) control.value = value;
  control.required = required;
  if (maxLength) control.maxLength = maxLength;
  label.append(control);
  return label;
}

export function controls(...items) {
  const bar = node('div', null, 'action-bar');
  bar.append(...items);
  return bar;
}

export function paging({page, size, total}, change) {
  const previous = button('上一页', () => change(page - 1));
  previous.disabled = page === 0;
  const next = button('下一页', () => change(page + 1));
  next.disabled = (page + 1) * size >= total;
  return controls(previous, node('span', '第 ' + (page + 1) + ' / ' + Math.max(1, Math.ceil(total / size)) + ' 页 · 共 ' + total + ' 条'), next);
}

export function facts(pairs) {
  const list = node('dl', null, 'migration-facts');
  for (const [label, value] of pairs) {
    list.append(node('dt', label), node('dd', Array.isArray(value) ? value.join('、') || '—' : value ?? '—'));
  }
  return list;
}

export function disclosure(title, child) {
  const item = node('details');
  item.append(node('summary', title), child);
  return item;
}

export const identifier = encodeURIComponent;

export function params(values = {}) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(values)) {
    if (value != null && value !== '') for (const entry of Array.isArray(value) ? value : [value]) query.append(key, entry);
  }
  return query.toString();
}

export async function publicRequest(path, {method = 'GET', body, signal} = {}) {
  const headers = {Accept: 'application/json'};
  if (body != null) headers['Content-Type'] = 'application/json';
  const response = await fetch(path, {method, headers, body: JSON.stringify(body), signal, redirect: 'error', cache: 'no-store'});
  const data = await response.json().catch(() => null);
  if (!response.ok) throw Object.assign(new Error(data?.message || '请求失败（HTTP ' + response.status + '）'), {status: response.status, code: data?.code});
  return data;
}

export function form(fields, label, action, status) {
  const operation = node('form', null, 'desk-form migration-form');
  const submit = node('button', label, 'primary-button');
  submit.type = 'submit';
  operation.append(...fields, submit);
  operation.addEventListener('submit', async event => {
    event.preventDefault();
    submit.disabled = true;
    status.textContent = '';
    try { await action(new FormData(operation), operation); }
    catch (error) { if (error.name !== 'AbortError') status.textContent = error.message; }
    finally { submit.disabled = false; }
  });
  return operation;
}
