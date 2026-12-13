import { specialTypes, renderSpecialForm } from './special-claims.js';
import { mountCrawl } from './crawl.js';
import { mountMyQuota } from './openalex-quota.js';
import { mountAdmin } from './management.js';
import { mountFeedback } from './feedback.js';
import { mountProfile, mountOutcomes, deskIcon, deskEmpty, loadOverview } from './personal.js';
import { uiText, original, literal, inline, node, disclosure, button as actionButton } from './ui.js';
import { mountLab, mountCompare } from './workspace-lab.js';
import { mountSubscriptions, mountInbox } from './workspace-tools.js';
import { mountResume, mountPrivacy } from './workspace-profile.js';

const kinds = { IDENTITY:'科研人员身份认证', PORTAL:'认领学者门户', OUTCOME:'认领本人贡献', REVOKE:'撤销本人贡献', ...specialTypes };
const states = { DRAFT:'草稿', PENDING_REVIEW:'待审核', UNDER_REVIEW:'审核中', NEED_MORE_INFO:'待补充', APPROVED:'已通过', REJECTED:'已驳回', WITHDRAWN:'已撤回', NO_DATA:'暂无数据' };
const contributions = { PAPER:'AUTHOR', PATENT:'INVENTOR', PROJECT:'PI', AWARD:'AWARDEE' };
const roleNames = { AUTHOR:'作者', INVENTOR:'发明人', PI:'项目负责人', AWARDEE:'获奖人' };
const decisions = { APPROVE:'通过', NEED_MORE_INFO:'要求补充', REJECT:'驳回', NO_DATA:'暂无数据' };
const pageSize = 15;

function button(title, run, primary = false) {
  const item = actionButton(title, run);
  if (primary) item.className = 'primary-button';
  return item;
}
function field(title, input) {
  const label = node('label', title, 'field');
  label.append(input);
  return label;
}
function select(entries, selected) {
  const input = node('select');
  for (const [key, title] of Object.entries(entries)) input.add(new Option(title, key));
  if (selected != null) input.value = selected;
  return input;
}
function memo(value, limit = 10000) {
  const input = node('textarea');
  input.value = value || '';
  input.maxLength = limit;
  return input;
}
function statusTag(state) {
  const tag = node('span', states[state] || state, 'state-tag');
  tag.dataset.state = state;
  return tag;
}
function isNamedTarget(claim) {
  return claim.targetLabel && !['IDENTITY','CORRECTION'].includes(claim.kind);
}
function date(value) {
  return value == null ? '' : new Date(value).toLocaleString('zh-CN', {hour12:false});
}
const labels = {
  name:'名称', englishName:'英文名称', country:'国家或地区', website:'官网', emailDomain:'邮箱域名', rorId:'ROR',
  id:'编号', institutionId:'机构编号', institutionName:'所属机构', orcid:'ORCID', bio:'简介', sourceUrl:'来源网址',
  title:'题名', type:'成果类型', venue:'载体', abstractText:'摘要', identifier:'标识', authority:'主管单位',
  dateValue:'日期', dateKind:'日期类型', datePrecision:'日期精度', details:'专有字段', sourceKey:'来源标识',
  contributors:'贡献者', institutions:'机构', role:'角色', position:'顺序', work:'申报题录', scope:'补采范围',
  kind:'类型', paperTitle:'论文题名', containerTitle:'期刊或会议', year:'年度', volume:'卷', issue:'期', publisher:'出版者',
  maxRecords:'最多核查记录数', proposal:'拟修订内容', current:'当前目录内容', baseRevision:'申请依据版本', currentRevision:'当前版本',
  evidenceUrl:'证据链接', duplicateCandidates:'疑似重复机构', candidates:'已有学者候选', claimed:'已有管理人',
  possibleDuplicates:'疑似重复成果', simulated:'模拟数据', approvedWorkId:'已发布成果编号', publishedRevision:'发布版本',
  approvedScholarId:'已关联学者', approvedInstitutionId:'已登记机构', precheck:'预检结果', processingState:'补采进度',
  tasks:'补采任务', results:'结果成果', resultCount:'结果数', invalidCount:'无效记录数', conflictCount:'冲突数',
  date:'成果日期', identifierType:'编号类型', fields:'研究领域', institutionIds:'机构编号', doi:'DOI', issn:'ISSN',
  oaStatus:'开放获取状态', citationCount:'引用数', citationSource:'引用来源', scholarId:'学者编号',
  rawAffiliations:'原文署名单位', affiliationMatches:'署名匹配', grantEvidence:'授权依据', applicants:'申请人',
  applicationDate:'申请日期', publicationNumber:'公开号', grantPublicationNumber:'授权公告号', ipc:'IPC 分类',
  patentees:'权利人', legalStatus:'法律状态', legalStatusCheckedAt:'状态核验日期', projectCategory:'项目类别',
  hostInstitutionName:'依托单位', startDate:'开始日期', endDate:'结束日期', awardName:'奖项名称', level:'奖励等级',
  category:'奖励类别', awardingBody:'授奖机构', awardeeInstitutions:'获奖单位', nominators:'提名者'
};
const displayValues = {
  type:{PAPER:'论文', PATENT:'专利', PROJECT:'科研项目', AWARD:'获奖成果'}, role:roleNames,
  oaStatus:{OPEN:'已知开放', UNKNOWN:'未知', NOT_FOUND:'未发现'}, claimState:states,
  identifierType:{source_number:'来源编号', application_number:'申请号', approval_number:'正式批准号', scientific_department_number:'科学部编号', award_project_number:'奖励项目编号'}
};
function material(value, key) {
  if (value == null || value === '') return node('span', '—');
  if (typeof value === 'boolean') return node('span', value ? '是' : '否');
  if (typeof value !== 'object') {
    if (key==='申请类型'||key==='贡献角色') return node('span',value);
    return Object.hasOwn(displayValues,key) && Object.hasOwn(displayValues[key],value) ? node('span',displayValues[key][value]) : literal(value);
  }
  if (Array.isArray(value)) {
    if (!value.length) return node('span', '无');
    const list = node('ul');
    for (const entry of value) { const li = node('li'); li.append(material(entry)); list.append(li); }
    return list;
  }
  const list = node('dl', null, 'detail-facts');
  for (const [key, entry] of Object.entries(value)) {
    if (entry == null || entry === '' || key === 'claimId') continue;
    const dd = node('dd');
    dd.append(material(entry,key));
    list.append(node('dt', labels[key] || key), dd);
  }
  return list;
}
function availableKinds(user) {
  if (user.role === 'USER') return ['IDENTITY', 'INSTITUTION'];
  if (user.role !== 'RESEARCHER') return [];
  return [...(user.scholarId ? ['OUTCOME','REVOKE'] : ['PORTAL','PORTAL_NEW']), 'SUPPLEMENT','INDEX','CORRECTION','INSTITUTION'];
}

export function workspaceTools(user) {
  const admin = user.role === 'ADMIN';
  return {
    lab:'私人研读库', compare:'论文比较', subscriptions:'检索订阅', inbox:'消息中心',
    ...(admin ? {crawl:'来源采集', admin:'管理与治理'} : {outcomes:'我的成果与说明', statistics:'本人统计'}),
    feedback:admin ? '公众反馈审核' : '我的反馈',
    profile:'个人资料', resume:'学术名片', privacy:'账号与隐私',
    quota:'我的 OpenAlex 额度'
  };
}

// Each view owns its request signal. Leaving it or logging out retires late responses.
export function mountWorkspace(container, {user, request, refreshUser, route, subview, onHome, clearSession}) {
  let current, page = 0, stateFilter = 'PENDING_REVIEW', kindFilter = '', closed = false;
  function begin() {
    current?.abort();
    current = new AbortController();
    const section = node('section', null, 'desk-panel');
    const message = node('p', '', 'notice');
    message.setAttribute('role', 'status');
    const body = node('div');
    section.append(message, body);
    if (!closed) container.replaceChildren(section);
    const signal = current.signal;
    return { body, message, signal, api:(path, opts = {}) => request(path, { ...opts, signal }) };
  }
  function error(view, err) {
    if (!view.signal.aborted) {
      view.message.dataset.error = 'true';
      view.message.textContent = err.message;
    }
  }
  function backButton() {
    const back = button('返回列表', route === 'workspace' ? () => list(true) : onHome);
    back.prepend(deskIcon('back'));
    return back;
  }
  function heading(view, title, ...actions) {
    const bar = node('div', null, 'desk-heading');
    bar.append(node('h2', title), ...actions);
    view.body.append(bar);
  }
  async function openTool(title, mount) {
    const view = begin();
    heading(view,title,backButton());
    const host = node('div',null,'migration-tools');
    view.body.append(host);
    try {
      await mount(host,{api:view.api,status:view.message,signal:view.signal,user,refreshUser,clearSession,subview});
    } catch (err) { error(view,err); }
  }
  async function personalStatistics(dataset = 'real') {
    const v = begin();
    heading(v, '本人统计', backButton());
    const selection = select({real:'真实数据', demo:'演示数据'}, dataset);
    selection.onchange = () => personalStatistics(selection.value);
    const scope = field('成果数据目录', selection);
    scope.classList.add('personal-scope');
    v.body.append(scope);
    v.message.textContent = '正在读取本人统计…';
    try {
      const data = await v.api('/api/me/statistics?' + new URLSearchParams({dataset}));
      if (v.signal.aborted) return;
      const outcomes = data.outcomes;
      const groups = node('div',null,'personal-totals');
      const confirmed = node('section');
      const applications = node('section');
      confirmed.append(node('h3', '已确认成果'), node('p', '共 ' + outcomes.metrics.total + ' 项'));
      const lines = [
        outcomes.types.map(item => (displayValues.type[item.type] || item.type) + ' ' + item.count),
        outcomes.years.map(item => (item.year ?? '年份未知') + '：' + item.count)
      ];
      for (const line of lines) if (line.length) confirmed.append(node('p', line.join(' · ')));
      applications.append(node('h3', '本人申请'), node('p', '共 ' + data.applicationTotal + ' 项 · 全部目录'));
      const list = node('ul');
      for (const item of data.applications) {
        list.append(node('li', (kinds[item.kind] || item.kind) + ' · ' + (states[item.state] || item.state) + ' · ' + item.count + ' 项'));
      }
      if (list.childElementCount) applications.append(list);
      groups.append(confirmed,applications);
      v.body.append(groups);
      if (data.feedback?.length) {
        const feedback = node('ul');
        for (const row of data.feedback) feedback.append(node('li',row.state + ' · ' + row.count + ' 项'));
        const section = node('section');
        section.append(node('h3','本人反馈'),feedback);
        groups.append(section);
      }
      v.message.textContent = '';
    } catch (err) { error(v, err); }
  }
  async function list(refresh = false, notice = '') {
    const v = begin();
    try {
      if (refresh) await refreshUser();
      if (v.signal.aborted) return;
      const admin = user.role === 'ADMIN';
      const actions = node('div', null, 'action-bar');
      const reload = button('刷新', () => list(true));
      reload.prepend(deskIcon('refresh'));
      actions.append(reload);
      if (!admin) {
        const create = button('新建申请', () => compose(), true);
        create.prepend(deskIcon('plus'));
        actions.append(create);
      }
      loadOverview(v.body.parentNode, v, admin);
      heading(v, admin ? '申请审核' : '我的申请', actions);
      const query = new URLSearchParams({page, size:pageSize});
      if (admin) {
        const filters = node('div', null, 'review-filters');
        const state = select({'':'全部状态', ...states}, stateFilter);
        const kind = select({'':'全部类型', ...kinds}, kindFilter);
        function filter() { stateFilter = state.value; kindFilter = kind.value; page = 0; list(); }
        state.onchange = kind.onchange = filter;
        filters.append(field('审核状态',state), field('申请类型',kind), button('重置', () => {
          state.value = 'PENDING_REVIEW'; kind.value = ''; filter();
        }));
        v.body.append(filters);
        query.set('state', stateFilter);
        query.set('kind', kindFilter);
      }
      v.message.textContent = '正在读取申请…';
      const data = await v.api((admin ? '/api/admin/dashboard/claims?' : '/api/claims?') + query);
      if (v.signal.aborted) return;
      if (page > 0 && !data.items.length) { page = 0; return list(false, notice); }
      v.message.textContent = notice;
      if (!data.items.length) {
        v.body.append(admin ? deskEmpty('没有符合条件的申请','切换审核状态或申请类型，查看其他记录。')
          : deskEmpty('还没有申请', user.role === 'USER' ? '可新建科研人员身份认证或机构登记申请。' : '可新建成果认领、补录或题录纠错申请。'));
        return;
      }
      const rows = node('div', null, 'claim-list');
      for (const c of data.items) {
        const row = button('', () => detail(c.id));
        row.className = 'claim-row';
        const text = node('span', null, 'claim-row-main');
        text.append(isNamedTarget(c) ? original(node('strong', c.targetLabel)) : node('strong', c.targetLabel || kinds[c.kind]),
          inline(node('small'), [kinds[c.kind], c.applicantName && literal(c.applicantName), date(c.updatedAt)]));
        row.append(text, statusTag(c.state), deskIcon('next'));
        rows.append(row);
      }
      const paging = node('div',null,'desk-pagination');
      if (page > 0) paging.append(button('上一页', () => { page--; list(); }));
      paging.append(node('span', '第 ' + (page + 1) + ' / ' + Math.ceil(data.total/pageSize) + ' 页 · ' + data.total + ' 项'));
      if ((page + 1)*pageSize < data.total) paging.append(button('下一页', () => { page++; list(); }));
      v.body.append(rows, paging);
    } catch (err) { error(v, err); }
  }
  function compose(kind, linkedWork) {
    const v = begin();
    const allowed = availableKinds(user);
    if (!allowed.length) return list();
    const chosen = allowed.includes(kind) ? kind : allowed[0];
    heading(v, '新建申请', backButton());
    const picker = select(Object.fromEntries(allowed.map(k => [k,kinds[k]])), chosen);
    picker.onchange = () => compose(picker.value);
    v.body.append(field('申请类型', picker));
    if (kind && chosen !== kind) v.message.textContent = user.role === 'USER' ? '此项业务需要科研人员身份。可先提交身份认证申请。' : '认领贡献需要先绑定本人学者门户。';
    const host = node('div', null, 'desk-form');
    v.body.append(host);
    const saved = c => { if (!v.signal.aborted) return detail(c.id, c.state === 'DRAFT' ? '草稿已保存，核对材料后可提交审核。' : '已有该事项的申请，已打开其办理记录。'); };
    if (Object.hasOwn(specialTypes, chosen)) {
      renderSpecialForm(chosen,host,{user,request:v.api,onCreated:saved,workId:chosen === kind ? linkedWork : null}).catch(err => error(v,err));
    } else simpleForm(v,host,chosen,chosen === kind ? linkedWork : null,saved);
  }
  async function simpleForm(v, host, kind, linkedWork, saved) {
    const form = node('form', null, 'auth-form');
    const evidence = memo('');
    evidence.required = true;
    let targetId = kind === 'IDENTITY' ? user.id : '', contributionRole = '';
    const scholars = kind === 'PORTAL', revoke = kind === 'REVOKE';
    const picked = node('p');
    picked.setAttribute('role','status');
    function choose(item) {
      targetId = item.id;
      contributionRole = revoke ? item.contributionRole : contributions[item.type] || '';
      picked.replaceChildren();
      inline(picked, ['已选择', literal(item.title || item.name), contributionRole && roleNames[contributionRole], item.id]);
    }
    if (kind !== 'IDENTITY') {
      const lookup = node('div',null,'form-grid');
      const query = node('input'); query.type = 'search'; query.maxLength = 300;
      const data = select({real:'真实数据',demo:'演示数据'}, new URL(location.href).searchParams.get('dataset') === 'demo' ? 'demo' : 'real');
      const matches = node('div',null,'claim-list');
      let sequence = 0;
      async function search() {
        const generation = ++sequence;
        try {
          targetId = ''; picked.textContent = ''; matches.textContent = '正在检索…';
          const params = new URLSearchParams({q:query.value.trim(),dataset:data.value,page:0,size:20});
          const found = await v.api(revoke ? '/api/me/outcomes' : (scholars ? '/api/scholars?' : '/api/works?') + params);
          if (v.signal.aborted || sequence !== generation) return;
          const items = revoke ? found.filter(x => (x.title || '').includes(query.value.trim())) : found.items;
          matches.replaceChildren();
          if (!items.length) matches.textContent = '没有匹配的记录。';
          for (const item of items) {
            const label = [item.title || item.name, item.institutionName || item.year, item.id].filter(Boolean).join(' · ');
            const choice = button(label, () => choose(item)); choice.className = 'claim-row'; matches.append(choice);
          }
          if (!revoke && found.total > items.length) matches.append(node('small','显示前 20 项，可缩小关键词范围。'));
        } catch (err) { if (generation === sequence && !v.signal.aborted) matches.textContent = err.message; }
      }
      lookup.append(field(scholars ? '学者姓名' : '成果题名',query));
      if (!revoke) { lookup.append(field('查询目录',data)); data.onchange = search; }
      lookup.append(button(revoke ? '查找本人已确认成果' : '查找候选',search), matches, picked);
      query.onkeydown = e => { if (e.key === 'Enter') {e.preventDefault();search();} };
      form.append(lookup);
      if (linkedWork && kind === 'OUTCOME') {
        try { choose(await v.api('/api/works/' + encodeURIComponent(linkedWork))); } catch (err) { error(v,err); }
      } else if (linkedWork && scholars) {
        try {
          const result = await v.api('/api/scholars/' + encodeURIComponent(linkedWork) + '/portal?' + new URLSearchParams({dataset:data.value,size:1}));
          if (!v.signal.aborted) choose(result.scholar);
        } catch (err) { error(v,err); }
      } else if (revoke) search();
    }
    const save = node('button','保存草稿','primary-button');
    save.type = 'submit';
    form.append(field('申请说明及核验依据',evidence),save);
    host.append(form);
    form.onsubmit = async e => {
      e.preventDefault();
      if (save.disabled) return;
      if (!targetId) { v.message.textContent = '请先查找并选择申请对象。'; return; }
      save.disabled = true;
      try {
        const claim = await v.api('/api/claims',{method:'POST',body:{kind,targetId,contributionRole,evidence:evidence.value.trim()}});
        await saved(claim);
      } catch (err) { error(v,err); } finally { save.disabled = false; }
    };
  }

  async function detail(id, notice = '') {
    const v = begin();
    v.message.textContent = '正在读取申请…';
    try {
      const path = '/api/claims/' + encodeURIComponent(id);
      const c = await v.api(path);
      if (v.signal.aborted) return;
      v.message.textContent = notice;
      const nav = node('div',null,'action-bar');
      nav.append(backButton(),button('刷新详情',() => detail(id)));
      heading(v, c.targetLabel || kinds[c.kind], nav);
      if (isNamedTarget(c)) v.body.querySelector('.desk-heading h2').translate = false;
      v.body.append(statusTag(c.state), material({
        '申请类型':kinds[c.kind], '申请编号':c.id, '申请对象编号':c.targetId !== c.id ? c.targetId : null,
        '贡献角色':roleNames[c.contributionRole], '最近更新':date(c.updatedAt), '处理说明':c.reason
      }));
      v.body.append(node('h3','申请材料'), original(node('p',c.evidence,'material-data')));
      for (const [key,title] of [['institution','机构资料与重复候选'],['portal','学者资料与关联候选'],['supplement','申报成果与近似记录'],['correction','拟修订内容与当前题录'],['indexRequest','补采范围、预检与处理进度']]) {
        if (!c[key]) continue;
        const box = disclosure(title,material(c[key]));
        box.open = true;
        v.body.append(box);
      }
      const history = node('ol',null,'claim-history');
      for (const event of c.events || []) {
        history.append(node('li',[date(event.createdAt),event.actorName,states[event.afterState] || event.afterState,event.reason].filter(Boolean).join(' · ')));
      }
      if (history.children.length) v.body.append(disclosure('办理记录（' + history.children.length + '）',history));
      if (c.materials?.length) {
        const versions = node('div');
        for (const item of c.materials) {
          const content = node('div');
          content.append(node('p',item.evidence,'material-data'),material(item.details));
          versions.append(disclosure('材料 v' + item.materialVersion + ' · ' + date(item.createdAt),content));
        }
        v.body.append(disclosure('历史材料（' + c.materials.length + '）',versions));
      }
      const controls = node('div',null,'desk-form');
      v.body.append(controls);
      let busy = false;
      async function action(name, input = {}) {
        if (busy || v.signal.aborted) return;
        busy = true;
        const buttons = controls.querySelectorAll('button');
        buttons.forEach(b => b.disabled = true);
        v.message.textContent = '正在处理…';
        try {
          await v.api(path + '/actions',{method:'POST',body:{version:c.version,action:name,reason:'',...input}});
          if (!v.signal.aborted) await detail(id,'操作已完成。');
        } catch (err) {
          error(v,err);
          if (err.status === 409 && !v.signal.aborted) v.message.append(' 请刷新详情后核对当前状态。');
        } finally { busy = false; buttons.forEach(b => b.disabled = false); }
      }
      if (c.userId === user.id) {
        const editable = ['DRAFT','NEED_MORE_INFO'].includes(c.state);
        if (editable) {
          if (Object.hasOwn(specialTypes,c.kind)) {
            controls.append(button('编辑结构化材料',() => {
              const edit = begin();
              heading(edit,'编辑' + kinds[c.kind],button('返回详情',() => detail(id)));
              const host = node('div');
              edit.body.append(host);
              renderSpecialForm(c.kind,host,{user,request:edit.api,claim:c,onCreated:() => {
                if (!edit.signal.aborted) return detail(id,'申请材料已保存。');
              }}).catch(err => error(edit,err));
            }));
          }
          const evidence = memo(c.evidence);
          const send = button(c.state === 'DRAFT' ? '提交审核' : '补充并重新提交',() => {
            if (!evidence.value.trim()) { evidence.setCustomValidity(uiText('请填写核验依据。')); evidence.reportValidity(); return; }
            action('SUBMIT',{evidence:evidence.value.trim()});
          },true);
          evidence.oninput = () => evidence.setCustomValidity('');
          controls.append(field(c.state === 'DRAFT' ? '提交说明' : '补充材料说明',evidence),send);
        }
        if (['REJECTED','WITHDRAWN','NO_DATA'].includes(c.state) && availableKinds(user).includes(c.kind)) {
          const target = ['PORTAL','OUTCOME','CORRECTION'].includes(c.kind) ? c.targetId : null;
          controls.append(button('重新申请', () => compose(c.kind,target), true));
        }
        if (!['APPROVED','REJECTED','WITHDRAWN','NO_DATA'].includes(c.state)) {
          controls.append(button('撤回申请',() => { if (window.confirm(uiText('确认撤回本次申请？撤回后需新建申请才能再次申报。'))) action('WITHDRAW'); }));
        }
      }
      if (user.role !== 'ADMIN') return;
      const expired = c.state === 'UNDER_REVIEW' && Number(c.leaseUntil) <= Date.now();
      if (c.state === 'PENDING_REVIEW' || expired) {
        controls.append(button('领取审核',() => action('TAKE'),true));
      } else if (c.state === 'UNDER_REVIEW') {
        controls.append(node('p','审核占用到 ' + date(c.leaseUntil) + '，过期后可刷新并重新领取。'));
        if (c.reviewerId !== user.id) return;
        const form = node('form',null,'auth-form');
        const options = {'':'请选择审核结论',APPROVE:decisions.APPROVE,NEED_MORE_INFO:decisions.NEED_MORE_INFO,REJECT:decisions.REJECT};
        if (c.kind === 'INDEX') options.NO_DATA = decisions.NO_DATA;
        const decision = select(options); decision.required = true;
        const reason = memo('',2000); reason.required = true;
        const extra = node('div');
        let resolution;
        function decisionChanged() {
          resolution = () => null;
          extra.replaceChildren();
          if (decision.value !== 'APPROVE') return;
          if (c.kind === 'PORTAL_NEW') {
            const mode = select({'':'请选择处理方式',CREATE:'建立新学者门户',LINK:'绑定到已有学者'});
            mode.required = true;
            const target = node('input'); target.maxLength = 80;
            const wrap = field('已有学者编号',target); wrap.hidden = true;
            mode.onchange = () => { target.required = mode.value === 'LINK'; wrap.hidden = !target.required; };
            extra.append(field('门户处理方式',mode),wrap);
            resolution = () => mode.value === 'CREATE' ? 'CREATE' : 'LINK:' + target.value.trim();
          } else if (c.supplement?.possibleDuplicates?.length || c.institution?.duplicateCandidates?.length) {
            const check = node('input'); check.type = 'checkbox'; check.required = true;
            extra.append(field('已核对重复候选，确认这是独立记录',check));
            resolution = () => check.checked ? 'DISTINCT' : null;
          }
        }
        decision.onchange = decisionChanged;
        decisionChanged();
        const submit = node('button','提交审核结论','primary-button'); submit.type = 'submit';
        form.append(field('审核结论',decision),extra,field('审核依据或需补充的内容',reason),submit);
        form.onsubmit = e => { e.preventDefault(); action(decision.value,{reason:reason.value.trim(),resolution:resolution()}); };
        controls.append(form,button('释放审核',() => action('RELEASE')));
      }
    } catch (err) { error(v,err); if (!v.signal.aborted) v.body.append(backButton()); }
  }
  const intent = new URL(location.href).searchParams;
  const tools = workspaceTools(user);
  if (route === 'claim' && subview) detail(subview);
  else if (Object.hasOwn(tools, route)) {
    const mount = {
      profile:mountProfile, outcomes:mountOutcomes, feedback:mountFeedback,
      lab:mountLab,compare:mountCompare,subscriptions:mountSubscriptions,inbox:mountInbox,resume:mountResume,privacy:mountPrivacy,
      admin:(host,view) => mountAdmin(host,view,detail,subview),
      quota:(host,view) => mountMyQuota(host,view.api,view.signal)
    };
    if (route === 'crawl') {
      const view = begin();
      mountCrawl(view.body, {request:view.api, signal:view.signal, onBack:onHome});
    } else if (route === 'statistics') personalStatistics();
    else openTool(tools[route],mount[route]);
  } else if (route === 'workspace' && location.hash === '#workspace') {
    list();
  } else if (['OUTCOME','CORRECTION','PORTAL'].includes(intent.get('kind')) && intent.get('work') && user.role !== 'ADMIN') {
    compose(intent.get('kind'),intent.get('work'));
  } else if (intent.get('kind') === 'FEEDBACK' && user.role !== 'ADMIN') {
    openTool('我的反馈',(host,view) => mountFeedback(host,{...view,state:{id:intent.get('work'),kind:intent.get('target')}}));
  } else list();
  return () => { closed = true; current?.abort(); };
}
