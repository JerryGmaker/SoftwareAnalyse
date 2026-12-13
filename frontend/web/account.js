import { literal } from './ui.js';
import { mountWorkspace, workspaceTools } from './claims.js';
import { mountLibrary, deskIcon } from './personal.js';
import { publicCard, mountRecovery } from './workspace-profile.js';

const auth = document.querySelector('#auth-panel');
const workspace = document.querySelector('#workspace-panel');
const content = document.querySelector('#workspace-content');
const loginForm = document.querySelector('#login-form');
const registerForm = document.querySelector('#register-form');
const loginTab = document.querySelector('#login-tab');
const registerTab = document.querySelector('#register-tab');
const authMessage = document.querySelector('#auth-message');
const workspaceMessage = document.querySelector('#workspace-message');
const logout = document.querySelector('#logout');
const sections = new Map([['library','favorites'], ['reading','reading'], ['searches','search']]);
const deskNav = document.querySelector('.desk-nav');
const deskTools = document.querySelector('#desk-tools');
const roleNames = { USER: '普通用户', RESEARCHER: '科研人员', ADMIN: '管理员' };
const intent = new URLSearchParams(location.search);
let oauth = intent.has('state') && (intent.has('code') || intent.has('error')) ? intent : null;
if (oauth) history.replaceState(null,'',location.pathname + '#resume');
const sessionKey = 'academic-workspace-session';
const cookieRoutes = new Set(['/api/auth/login', '/api/auth/restore', '/api/auth/logout']);
const tabStorage = (() => {
  try { return window.sessionStorage; } catch { return null; }
})();
function syncCatalogLinks(resume, dataset) {
  for (const link of document.querySelectorAll('[data-catalog-nav]')) {
    const target = new URL(link.href);
    if (dataset === 'demo') target.searchParams.set('dataset','demo');
    else target.searchParams.delete('dataset');
    link.href = target.href;
  }
  document.querySelector('a.public-link').href = resume?.startsWith('?')
    ? './' + resume : dataset === 'demo' ? './?dataset=demo' : './';
}
const catalogState = tabStorage?.getItem('academic-catalog-resume');
syncCatalogLinks(catalogState, new URLSearchParams(location.search).get('dataset')
  ?? new URLSearchParams(catalogState || '').get('dataset'));
let token = '';
let user = null;
let destroyWorkspace;
let authAttempt;

// One lightweight vector surface stays crisp as the workspace banner resizes.
const wave = document.querySelector('.desk-wave path');
wave.setAttribute('d',Array.from({length:22}, (_,i) =>
  `M0 ${28 + i*3} C130 ${-35 + i*3} 160 ${133 - i*3} 300 ${60 - i} S445 ${-8 + i*5} 640 ${90 - i*3}`
).join(' '));
for (const item of document.querySelectorAll('[data-icon]')) item.prepend(deskIcon(item.dataset.icon));
for (const toggle of document.querySelectorAll('.password-toggle input')) {
  toggle.addEventListener('change', () => {
    toggle.form.elements.password.type = toggle.checked ? 'text' : 'password';
  });
}

function syncHeader(tab) {
  const shelf = sections.has(tab);
  document.querySelector(shelf ? '.workspace-link' : '.library-link').removeAttribute('aria-current');
  document.querySelector(shelf ? '.library-link' : '.workspace-link').setAttribute('aria-current','page');
}

function showAuthForm() {
  if (user) return;
  authAttempt?.abort();
  auth.hidden = false;
  const registration = location.hash === '#register';
  const tab = location.hash.slice(1);
  if (!registration) loginTab.href = sections.has(tab) ? location.hash : '#login';
  syncHeader(loginTab.hash.slice(1));
  document.querySelector('#auth-heading').textContent = registration ? '注册账号' : '登录工作台';
  document.querySelector('#auth-intro').textContent = registration
    ? '建立个人文献库，申请科研身份，认领研究成果。'
    : '整理收藏，跟进阅读，回到上一次检索。';
  loginForm.hidden = registration;
  registerForm.hidden = !registration;
  loginTab.parentElement.hidden = !registration;
  registerTab.parentElement.hidden = registration;
  document.querySelector('.recovery').hidden = registration;
  for (const form of [loginForm, registerForm]) {
    form.elements.password.value = '';
    form.elements.password.type = 'password';
    form.querySelector('.password-toggle input').checked = false;
    form.querySelector('button').disabled = false;
  }
  authMessage.textContent = '';
  delete authMessage.dataset.error;
}

function clearSession(message) {
  tabStorage?.removeItem(sessionKey);
  tabStorage?.removeItem('academic-selection-v1');
  tabStorage?.removeItem('academic-session-owner');
  tabStorage?.removeItem('academic-catalog-resume');
  tabStorage?.removeItem('academic-last-catalog');
  syncCatalogLinks();
  token = '';
  user = null;
  destroyWorkspace?.();
  destroyWorkspace = null;
  content.replaceChildren();
  workspace.hidden = true;
  workspaceMessage.textContent = '';
  document.querySelector('#workspace-user').textContent = '';
  document.querySelector('.workspace-avatar').textContent = '';
  deskTools.replaceChildren();
  history.replaceState(null, '', location.pathname + '#login');
  showAuthForm();
  authMessage.textContent = message;
  if (message.includes('过期')) authMessage.dataset.error = 'true';
  document.querySelector('#login-name').focus();
}

async function request(path, { method = 'GET', body, signal, recovering = false } = {}) {
  const url = new URL(path, location.origin);
  if (url.origin !== location.origin || !url.pathname.startsWith('/api/')) {
    throw new Error('无效的接口地址');
  }
  const sessionToken = token;
  const headers = { Accept: 'application/json' };
  if (sessionToken) headers.Authorization = 'Bearer ' + sessionToken;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  let response;
  try {
    response = await fetch(url, {
      method, headers, signal, body: JSON.stringify(body),
      credentials: cookieRoutes.has(url.pathname) ? 'same-origin' : 'omit',
      redirect: 'error', cache: 'no-store'
    });
  } catch (error) {
    if (error.name === 'AbortError') throw error;
    throw new Error('无法连接服务，请检查网络后重试。');
  }
  const data = await response.json().catch(() => null);
  if (sessionToken && sessionToken !== token) throw new DOMException('会话已结束', 'AbortError');
  if (!response.ok) {
    if (response.status === 401 && sessionToken && !recovering) {
      clearSession('登录已过期，请重新登录。');
      if (url.pathname !== '/api/auth/logout') void restoreSession('登录已过期，请重新登录。');
    }
    const error = new Error(data?.message || '请求未完成（HTTP ' + response.status + '）');
    error.status = response.status;
    error.code = data?.code;
    throw error;
  }
  if (data === null && response.status !== 204) throw new Error('服务返回了无法识别的数据，请稍后重试。');
  return data;
}

function renderIdentity() {
  document.querySelector('#monitor-link').hidden = user.role !== 'ADMIN';
  const name = user.displayName || user.username;
  const role = document.createElement('span');
  role.className = 'workspace-role';
  role.textContent = roleNames[user.role] || user.role;
  document.querySelector('#workspace-user').replaceChildren(literal(name),role);
  document.querySelector('.workspace-avatar').textContent = Array.from(name.trim())[0]?.toUpperCase() || '';
  document.querySelector('#workspace-title').textContent = user.role === 'ADMIN' ? '管理工作台' : '个人工作台';
  document.querySelector('.desk-section-label').textContent = user.role === 'ADMIN' ? '平台管理' : '研究与账号';
  deskTools.replaceChildren();
  for (const [key,label] of Object.entries(workspaceTools(user))) {
    const item = document.createElement('button');
    item.type = 'button';
    item.dataset.desk = key;
    item.append(deskIcon(key),label);
    if (location.hash.split('/')[0] === '#' + key) item.setAttribute('aria-current','page');
    deskTools.append(item);
  }
}

async function refreshUser() {
  const profile = await request('/api/auth/me');
  Object.assign(user, profile);
  renderIdentity();
  return user;
}

function enterWorkspace(result) {
  if (!result?.token || !result.user?.id) throw new Error('登录响应缺少账号信息，请重试。');
  token = result.token;
  if (tabStorage?.getItem('academic-session-owner') !== result.user.id) {
    tabStorage?.removeItem('academic-selection-v1');
    try { tabStorage?.setItem('academic-session-owner',result.user.id); } catch { /* This tab still has its in-memory session. */ }
  }
  try { tabStorage?.setItem(sessionKey, token); } catch { /* Keep the current page session if storage is full. */ }
  user = result.user;
  const intent = new URL(location.href).searchParams;
  const hub = intent.get('returnHub') || '';
  if (tabStorage?.getItem(sessionKey) && /^(lists|community|study)\.html(?:\?[^#\\\s]*)?$/.test(hub)) {
    const target = new URL(hub,location.href);
    if (target.origin === location.origin && ![...target.searchParams.keys()].some(key => /token|authorization|password/i.test(key))) {
      location.replace(target.href);
      return;
    }
  }
  if (tabStorage?.getItem(sessionKey) && /^[a-zA-Z0-9_-]{1,36}$/.test(intent.get('returnWork') || '')) {
    const dataset = intent.get('dataset') === 'demo' ? 'demo' : 'real';
    location.replace('./?' + new URLSearchParams({work:intent.get('returnWork'), dataset}));
    return;
  }
  auth.hidden = true;
  workspace.hidden = false;
  renderIdentity();
  displayDesk();
  if (oauth) {
    const returned = new URLSearchParams(oauth);
    oauth = false;
    const state=returned.get('state'),code=returned.get('code');
    if (code) request('/api/me/orcid/finish',{method:'POST',body:{state,code}})
      .then(() => { workspaceMessage.textContent='ORCID 已完成授权。';displayDesk(); })
      .catch(error => { if (user) workspaceMessage.textContent=error.message; });
    else workspaceMessage.textContent='已取消 ORCID 授权，可重新发起。';
  }
  document.querySelector('#workspace-title').focus();
}

function displayDesk() {
  destroyWorkspace?.();
  content.replaceChildren();
  const [tab,subview] = location.hash.slice(1).split('/');
  const section = sections.get(tab);
  syncHeader(tab);
  const route = section || Object.hasOwn(workspaceTools(user),tab) || tab === 'claim' ? tab : 'workspace';
  for (const item of deskNav.querySelectorAll('[data-desk]')) {
    if (item.dataset.desk === route) item.setAttribute('aria-current', 'page');
    else item.removeAttribute('aria-current');
  }
  const onHome = () => { location.hash = 'workspace'; };
  destroyWorkspace = section ? mountLibrary(content, {request, section})
    : mountWorkspace(content, { user, request, refreshUser, route, subview, onHome, clearSession });
}

async function restoreSession(expiredMessage = '') {
  if (location.hash === '#register' && !tabStorage?.getItem(sessionKey)) {
    showAuthForm();
    return;
  }
  token = tabStorage?.getItem(sessionKey) || '';
  auth.hidden = true;
  try {
    if (token) {
      try {
        const profile = await request('/api/auth/me', { recovering:true });
        enterWorkspace({ token, user:profile });
        return;
      } catch (error) {
        if (error.status !== 401) throw error;
        tabStorage?.removeItem(sessionKey);
        token = '';
        expiredMessage = '登录已过期，请重新登录。';
      }
    }
    const restored = await request('/api/auth/restore', { method:'POST', body:{}, recovering:true });
    if (restored) {
      enterWorkspace(restored);
      return;
    }
  } catch (error) {
    token = '';
    expiredMessage = error.message;
  }
  showAuthForm();
  authMessage.textContent = expiredMessage;
  if (expiredMessage) authMessage.dataset.error = 'true';
}

async function submit(event) {
  event.preventDefault();
  const form = event.currentTarget;
  const registration = form === registerForm;
  const body = { username: form.elements.username.value.trim(), password: form.elements.password.value };
  if (registration) body.displayName = form.elements.displayName.value.trim();
  else body.remember = form.elements.remember.checked;
  authAttempt?.abort();
  const attempt = new AbortController();
  authAttempt = attempt;
  form.querySelector('button').disabled = true;
  delete authMessage.dataset.error;
  authMessage.textContent = registration ? '正在注册…' : '正在登录…';
  try {
    const result = await request(registration ? '/api/auth/register' : '/api/auth/login', {
      method: 'POST', body, signal: attempt.signal
    });
    if (attempt.signal.aborted) return;
    form.reset();
    if (registration) {
      history.replaceState(null, '', loginTab.hash);
      showAuthForm();
      loginForm.elements.username.value = body.username;
      authMessage.textContent = '注册成功，请使用刚设置的密码登录。';
      loginForm.elements.password.focus();
    } else {
      enterWorkspace(result);
    }
  } catch (error) {
    if (!attempt.signal.aborted) {
      authMessage.textContent = error.message;
      authMessage.dataset.error = 'true';
    }
  } finally {
    if (attempt === authAttempt) form.querySelector('button').disabled = false;
  }
}

logout.addEventListener('click', async () => {
  logout.disabled = true;
  workspaceMessage.textContent = '正在退出…';
  try {
    await request('/api/auth/logout', { method: 'POST', body: {} });
    clearSession('已退出登录。');
  } catch (error) {
    if (user) workspaceMessage.textContent = error.message;
  } finally {
    logout.disabled = false;
  }
});

loginForm.addEventListener('submit', submit);
registerForm.addEventListener('submit', submit);
deskNav.addEventListener('click', event => {
  const item = event.target.closest('[data-desk]');
  if (!item) return;
  if (item.dataset.desk === 'workspace' && location.hash === '#workspace') displayDesk();
  else if (!item.hasAttribute('aria-current') || item.dataset.desk === 'workspace') location.hash = item.dataset.desk;
});
window.addEventListener('hashchange', () => {
  if (location.hash === '#card' || !document.querySelector('#research-card').hidden) { location.reload();return; }
  if (location.hash === '#account-main') return;
  if (user) {
    displayDesk();
    if (content.getBoundingClientRect().top < 0) content.scrollIntoView({block:'start'});
  } else showAuthForm();
});
window.addEventListener('pageshow', event => {
  if (event.persisted) location.reload();
});
mountRecovery(document.querySelector('.recovery'),request);
if (location.hash === '#card') {
  const card = document.querySelector('#research-card');
  card.hidden = false;
  publicCard(card,request,intent.get('scholar'));
} else restoreSession();
