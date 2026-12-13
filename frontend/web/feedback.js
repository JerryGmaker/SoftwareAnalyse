import {uiText,node, button, field, form, controls, facts, paging, params, identifier as id} from './ui.js';

const stateLabels = {PENDING:'待受理',UNDER_REVIEW:'审核中',NEED_MORE_INFO:'待补充',RESOLVED:'已处理',REJECTED:'已驳回'};
const issues = {METADATA:'资料错误',IDENTITY:'人物或身份关联问题',DUPLICATE:'疑似重复',BROKEN_LINK:'链接失效',OTHER:'其他'};
const text = (title,name,value) => field(title,name,{value,type:'textarea',required:true,maxLength:4000});
const url = value => field('核验证据网址','evidenceUrl',{value,type:'url',required:true,maxLength:2048});

export async function mountFeedback(host, {api,status,signal,user,state = {},account,icon}) {
  const composer = node('section',null,'directory-surface feedback-composer');
  const queue = node('div');
  const detail = node('section',null,'directory-surface feedback-record');
  const lookup = node('section',null,'directory-surface feedback-lookup');
  const composerStatus = node('p',null,'feedback-status');
  const lookupStatus = node('p',null,'feedback-status');
  const recordStatus = node('p',null,'feedback-status');
  for (const item of [composerStatus,lookupStatus,recordStatus]) item.setAttribute('role','status');
  const admin = user?.role === 'ADMIN';
  const target = '/api/feedback/';
  let page = 0;

  async function compose() {
    let challenge;
    const fields = [
      field('反馈对象', 'targetKind', {value:state.kind,options:{WORK:'成果',PORTAL:'学者门户'}}),
      field('成果或学者编号','targetId',{value:state.id,required:true,maxLength:80}),
      field('问题类型','issueType',{options:issues}),
      text('问题描述','description'),url()
    ];
    fields[1].lastElementChild.placeholder = '在成果详情或学者门户查看';
    fields[3].lastElementChild.placeholder = '请说明有误的位置、当前内容及应如何更正。';
    fields[4].lastElementChild.placeholder = 'https://…';
    const verify = field('正在获取校验题…','answer',{required:true,maxLength:10});
    verify.lastElementChild.inputMode = 'numeric';
    const refresh = button('换一道题',loadQuestion);
    async function loadQuestion() {
      refresh.disabled = true;
      submit.disabled = true;
      composerStatus.textContent = '';
      challenge = undefined;
      verify.lastElementChild.value = '';
      try {
        challenge = await api(target + 'challenge');
        if (signal.aborted) return;
        verify.firstChild.textContent = '校验题 · ' + challenge.question;
        submit.disabled = false;
      } catch (error) {
        if (signal.aborted) return;
        verify.firstChild.textContent = '校验题暂不可用';
        composerStatus.textContent = error.message + ' 请稍后换一道题重试。';
      } finally { refresh.disabled = false; }
    }
    if (!user) fields.push(controls(verify,refresh,node('span','校验题 5 分钟内有效。')));
    const editor = form(fields,'提交反馈',async data => {
      if (!user && !challenge) throw new Error('请先获取校验题。');
      refresh.disabled = true;
      try {
        const receipt = await api(target.slice(0,-1),{method:'POST',body:{...Object.fromEntries(data),challengeId:challenge?.id}});
        if (signal.aborted) return;
        const copied = node('p');
        copied.setAttribute('role','status');
        const copy = button('复制编号与凭据',async () => {
          try {
            await navigator.clipboard.writeText(uiText('受理编号') + ' ' + receipt.id + '\n' + uiText('查询凭据') + ' ' + receipt.receipt);
            copied.textContent = '已复制，请妥善保管。';
          } catch { copied.textContent = '无法访问剪贴板，请手动复制上方的编号和凭据。'; }
        });
        composer.replaceChildren(node('h2','反馈已受理'),node('p','查询凭据仅在本次显示，请妥善保存，不要公开分享。'),
          facts([['受理编号',receipt.id],['查询凭据',receipt.receipt]]),controls(copy,button('新建反馈',compose)),copied);
        if (user) await list(0);
      } finally { refresh.disabled = false; }
    },composerStatus);
    const submit = editor.querySelector('[type="submit"]');
    composerStatus.textContent = '';
    const heading = node('h2','提交数据反馈');
    if (!user) {
      composer.replaceChildren(node('p','正在准备反馈表单…','directory-loading'));
      await loadQuestion();
      if (signal.aborted) return;
    }
    composer.replaceChildren(account ? controls(heading,account) : heading,editor,composerStatus);
  }
  function show(item, receipt = '') {
    const history = node('ul');
    for (const row of item.history || []) history.append(node('li',
      [stateLabels[row.beforeState],stateLabels[row.afterState],row.actorName,row.reason].filter(Boolean).join(' · ')));
    const notes = node('div',null,'migration-stack');
    for (const row of item.materials || []) notes.append(facts([['材料版本',row.version],['问题描述',row.description],['核验证据',row.evidenceUrl]]));
    detail.replaceChildren(node('h2','反馈详情'), facts([
      ['受理编号',item.id],['状态',stateLabels[item.state] || item.state],['反馈对象',item.targetId],
      ['问题描述',item.description],['核验证据',item.evidenceUrl],['处理意见',item.reason],['公开修订编号',item.relatedChangeId]
    ]));
    if (notes.childElementCount) detail.append(node('h3','历史材料'),notes);
    if (history.childElementCount) detail.append(node('h3','状态记录'),history);
    if (admin && !['RESOLVED','REJECTED'].includes(item.state)) {
      const actions = item.state === 'UNDER_REVIEW'
        ? {TAKE:'重新领取过期反馈',RESOLVE:'处理完成',NEED_MORE_INFO:'要求补充',REJECT:'驳回',RELEASE:'释放占用'}
        : {TAKE:'领取'};
      detail.append(form([
        field('操作','action',{options:actions}),
        field('处理依据','reason',{type:'textarea',maxLength:2000}),
        field('相关公开修订编号','relatedChangeId',{maxLength:36})
      ], '提交处理', async data => {
        const input = Object.fromEntries(data);
        if (['RESOLVE','NEED_MORE_INFO','REJECT'].includes(input.action) && !input.reason.trim()) throw new Error('请填写处理依据。');
        const updated = await api('/api/admin/feedback/' + id(item.id),{method:'POST',body:{...input,version:item.version}});
        if (!signal.aborted) { show(updated); await list(page); }
      },recordStatus));
    }
    if (!admin && item.state === 'NEED_MORE_INFO') {
      detail.append(form([text('补充问题描述','description',item.description),url(item.evidenceUrl)],'补充并提交',async data => {
        const updated = await api(target + id(item.id) + '/supplement',{
          method:'POST',body:{...Object.fromEntries(data),version:item.version,receipt}
        });
        if (!signal.aborted) { show(updated,receipt); if (user) await list(page); }
      },recordStatus));
    }
    recordStatus.textContent = '';
    detail.append(recordStatus);
    if (!user) detail.scrollIntoView({block:'nearest'});
  }
  async function list(next) {
    page = next;
    try {
      const data = await api('/api/' + (admin ? 'admin' : 'me') + '/feedback?' + params({page,size:20}));
      if (signal.aborted || next !== page) return;
      queue.replaceChildren(node('h2',admin ? '公众反馈审核' : '我的反馈'), controls(...data.items.map(item => button(
        (stateLabels[item.state] || item.state) + ' · ' + item.targetId,
        async () => {
          try { const record = await api(target + id(item.id)); if (!signal.aborted) show(record); }
          catch (error) { if (!signal.aborted) status.textContent = error.message; }
        }
      ))));
      if (data.items.length) queue.append(paging(data,list));
      else queue.append(node('p',admin ? '暂无待查看的反馈。' : '尚未提交过反馈。'));
    } catch (error) { if (!signal.aborted) status.textContent = error.message; }
  }

  if (!admin) {
    const layout = node('div',null,'feedback-layout');
    const create = button('新建反馈',compose);
    create.className = 'primary-button';
    if (icon) composer.append(icon('feedback'));
    composer.append(node('h2','反馈资料问题'),node('p','发现署名有误、重复记录或链接失效？'),
      node('p','提交成果或学者编号，附上可核验的公开网址。'),create);
    if (account) composer.append(account);
    const progress = form([
      field('受理编号','number',{required:true,maxLength:36}),
      field('查询凭据','receipt',{type:'password',required:true,maxLength:64})
    ], '查询进度',async data => {
      const receipt = data.get('receipt').trim();
      detail.replaceChildren();
      const item = await api(target + id(data.get('number').trim()) + '/status',{method:'POST',body:{receipt}});
      if (!signal.aborted) show(item,receipt);
    },lookupStatus);
    progress.autocomplete = 'off';
    lookup.append(node('h2','凭据查询'),node('p','用提交时获得的编号和凭据查看进度。'),progress,lookupStatus);
    layout.append(composer,lookup);
    host.append(layout);
  }
  host.append(queue,detail);
  if (user) await list(0);
  if (state.id && !admin) await compose();
}
