export const specialTypes = {
  INSTITUTION: '机构注册', PORTAL_NEW: '新建学者门户', INDEX: '论文补采',
  SUPPLEMENT: '非论文成果补录', CORRECTION: '公共题录纠错'
};

const endpoints = {
  INSTITUTION: 'institution-applications', PORTAL_NEW: 'portal-applications',
  INDEX: 'index-applications', SUPPLEMENT: 'outcome-applications', CORRECTION: 'correction-applications'
};
const workTypes = { PATENT: '专利', PROJECT: '项目', AWARD: '获奖' };
const scopeTypes = { PAPER: '单篇论文', ISSUE: '期次', JOURNAL: '期刊', CONFERENCE: '会议' };
const evidence = ['evidence', '申请说明及核验依据', 'textarea', 8000, true];
const dataset = ['dataset', '数据范围', { real: '真实数据', demo: '模拟数据' }];
const source = ['sourceUrl', '公开来源网址', 'url', 2048, true];

function element(tag, text) {
  const node = document.createElement(tag);
  if (text != null) node.textContent = text;
  return node;
}

function fields(parent, definitions, initial = {}) {
  const controls = {};
  for (const [name, title, type = 'text', limit, required = false] of definitions) {
    const label = element('label', title + (required ? ' *' : ''));
    label.className = 'form-field';
    const options = typeof type === 'object';
    const control = element(options ? 'select' : type === 'textarea' ? 'textarea' : 'input');
    if (options) {
      for (const [value, caption] of Object.entries(type)) control.add(new Option(caption, value));
    } else if (type !== 'textarea') {
      control.type = type;
    }
    if (limit) control.maxLength = limit;
    control.name = name;
    control.required = required;
    if (initial[name] != null) control.value = Array.isArray(initial[name]) ? initial[name].join('\n') : initial[name];
    label.append(control);
    parent.append(label);
    controls[name] = control;
  }
  return controls;
}

function values(controls) {
  return Object.fromEntries(Object.entries(controls).map(([key, input]) => [key, input.value.trim()]));
}

const lines = value => value.split('\n').map(line => line.trim()).filter(Boolean);

async function institutionOptions(request, selected = []) {
  const { institutions } = await request('/api/reference');
  const options = { '': '请选择已注册机构' };
  for (const item of institutions) {
    if ((!item.state || item.state === 'ACTIVE') && (!item.canonicalId || item.canonicalId === item.id)) {
      options[item.id] = item.name;
    }
  }
  for (const id of selected.filter(Boolean)) {
    if (!Object.hasOwn(options, id)) options[id] = id + '（原材料机构，请核对）';
  }
  return options;
}

function institutionForm(host, claim) {
  const controls = fields(host, [
    ['name', '机构名称', 'text', 200, true], ['englishName', '英文名称', 'text', 200],
    ['country', '国家或地区', 'text', 100, true], ['website', '机构官网', 'url', 2048, true],
    ['emailDomain', '机构邮箱域名', 'text', 253], ['rorId', 'ROR 标识', 'text', 80],
    ['reason', '申请注册理由与核验依据', 'textarea', 8000, true]
  ], { ...claim?.institution, reason: claim?.evidence });
  return () => values(controls);
}

async function portalForm(host, claim, request) {
  const initial = claim?.portal ?? {};
  const institutions = await institutionOptions(request, [initial.institutionId]);
  const controls = fields(host, [
    ['name', '学者姓名', 'text', 100, true], ['institutionId', '所属机构', institutions, null, true],
    ['bio', '学者简介', 'textarea', 2000], ['orcid', 'ORCID', 'text', 80], source, dataset, evidence
  ], { ...initial, dataset: initial.simulated ? 'demo' : 'real', evidence: claim?.evidence });
  return () => {
    const { dataset, ...details } = values(controls);
    return { ...details, simulated: dataset === 'demo' };
  };
}

function indexForm(host, claim) {
  const scope = claim?.indexRequest?.scope ?? {};
  const controls = fields(host, [
    ['kind', '补采范围', scopeTypes], ['paperTitle', '论文标题（单篇必填）', 'text', 1000],
    ['doi', 'DOI', 'text', 300], ['issn', 'ISSN', 'text', 9], ['containerTitle', '期刊或会议名称（可用 ISSN 代替）', 'text', 300],
    ['year', '出版年度', 'number'], ['volume', '卷', 'text', 40], ['issue', '期', 'text', 40],
    ['publisher', '出版机构', 'text', 300], source, ['maxRecords', '最多核查记录数', 'number', null, true], evidence
  ], { maxRecords: 1000, ...scope, evidence: claim?.evidence });
  controls.year.min = 1000;
  controls.year.max = 2200;
  controls.maxRecords.min = 1;
  controls.maxRecords.max = 10000;
  function updateKind() {
    const single = controls.kind.value === 'PAPER';
    const issue = controls.kind.value === 'ISSUE';
    controls.year.required = controls.volume.required = controls.issue.required = issue;
    controls.volume.disabled = controls.issue.disabled = !issue;
    controls.paperTitle.required = single;
    controls.doi.disabled = controls.paperTitle.disabled = !single;
    controls.containerTitle.required = !single && !controls.issn.value.trim();
  }
  controls.kind.addEventListener('change', updateKind);
  controls.issn.addEventListener('input', updateKind);
  updateKind();
  return () => {
    const { evidence, ...scope } = values(controls);
    for (const name of ['volume', 'issue', 'doi', 'paperTitle']) if (controls[name].disabled) scope[name] = '';
    return { scope: { ...scope, year: scope.year ? Number(scope.year) : null, maxRecords: Number(scope.maxRecords) }, evidence };
  };
}

const extras = {
  PATENT: [['grantEvidence','授权依据','text',2000,true], ['applicants','申请人（每行一个）','textarea',null,true],
    ['applicationDate','申请日','date'], ['publicationNumber','公开号'], ['grantPublicationNumber','授权公告号'],
    ['patentees','权利人（每行一个）','textarea'], ['ipc','IPC 分类（每行一个）','textarea'],
    ['legalStatus','当前法律状态'], ['legalStatusCheckedAt','法律状态核验日期','date']],
  PROJECT: [['projectCategory','项目类别'], ['hostInstitutionName','依托单位原文名称'], ['startDate','计划起始日期','date'], ['endDate','计划结束日期','date']],
  AWARD: [['awardName','奖项名称'], ['level','奖励等级'], ['category','奖励类别'], ['awardingBody','授奖机构'],
    ['awardeeInstitutions','正式公布的完成单位（每行一个）','textarea'], ['nominators','提名者（每行一个）','textarea']]
};
const identifiers = {
  PATENT: {application_number: '专利申请号'},
  PROJECT: {source_number: '来源编号', approval_number: '正式批准号', scientific_department_number: '科学部编号'},
  AWARD: {source_number: '来源编号', award_project_number: '奖励项目编号'}
};
const role = { PAPER: 'AUTHOR', PATENT: 'INVENTOR', PROJECT: 'PI', AWARD: 'AWARDEE' };

function contributors(text, original, type) {
  const remaining = [...(original || [])];
  return lines(text).map(line => {
    const [name, scholarId = '', institutionId = '', ...extra] = line.split('|').map(value => value.trim());
    if (!name || extra.length) throw Error('请按“姓名 | 学者编号 | 机构编号”逐行填写贡献人。');
    const same = remaining.findIndex(person => person.name === name && (person.scholarId || '') === scholarId && (person.institutionId || '') === institutionId);
    const existing = same < 0 ? null : remaining.splice(same,1)[0];
    return {...existing,name,scholarId,institutionId,role:role[type]};
  });
}

async function supplementForm(host, claim, request) {
  const work = claim?.supplement?.work ?? {};
  const institutions = await institutionOptions(request, work.institutionIds ?? []);
  delete institutions[''];
  const controls = fields(host, [
    ['type', '成果类型', workTypes], ['title', '成果名称', 'text', 1000, true],
    ['identifier', '项目、成果或来源编号', 'text', 200, true],
    ['authority', '司法辖区、资助机构或奖励体系', 'text', 200, true],
    ['sourceKey', '来源记录编号或行号', 'text', 300, true], ['sourceUrl', '公开来源网址', 'url', 2000, true],
    ['people', '贡献人（每行填写姓名，可附学者和机构编号，如“姓名 | 学者编号 | 机构编号”）', 'textarea'],
    ['institutionIds', '已确认的成果机构（可多选）', institutions],
    ['abstractText', '摘要或说明', 'textarea', 16000], ['fields', '研究领域（每行一个）', 'textarea'],
    dataset
  ], { ...work, dataset: work.simulated ? 'demo' : 'real',
       people: work.contributors?.map(p => [p.name, p.scholarId ?? '', p.institutionId ?? ''].join(' | ')) });
  controls.institutionIds.multiple = true;
  for (const option of controls.institutionIds.options) option.selected = (work.institutionIds ?? []).includes(option.value);
  const section = element('div');
  host.append(section);
  const drafts = new Map();
  let typeFields, lastType;
  function updateType() {
    // Keep raw input, including line breaks. Only the active controls are serialized on save.
    if (lastType) drafts.set(lastType, Object.fromEntries(
      Object.entries(typeFields).map(([key, input]) => [key, input.value])));
    const kind = controls.type.value;
    const original = kind === work.type ? work : {};
    section.replaceChildren();
    typeFields = fields(section, [
      ['identifierType','编号类型', identifiers[kind]],
      ['date',kind === 'PATENT' ? '授权时间（可填年、年月或日期）' : '资助或奖励年度（四位数）','text',10,kind !== 'PATENT'],
      ...extras[kind]
    ], drafts.get(kind) ?? { ...original.details, identifierType: original.identifierType, date: original.date });
    lastType = kind;
    controls.people.required = kind !== 'AWARD';
    controls.institutionIds.required = kind === 'PROJECT';
  }
  controls.type.addEventListener('change', updateType);
  updateType();
  const note = fields(host, [evidence], {evidence: claim?.evidence});
  return () => {
    const {type, dataset, people, fields, ...common} = values(controls);
    const {identifierType, date, ...detailValues} = values(typeFields);
    const original = type === work.type ? work : {venue: '', oaStatus: 'UNKNOWN'};
    const details = {...original.details};
    for (const [key, value] of Object.entries(detailValues)) {
      if (value) details[key] = typeFields[key].tagName === 'TEXTAREA' ? lines(value) : value;
      else delete details[key];
    }
    return { work: {...original, ...common, type, identifierType, date, details, simulated: dataset === 'demo',
      contributors:contributors(people,original.contributors,type), fields: lines(fields),
      institutionIds: Array.from(controls.institutionIds.selectedOptions, o => o.value)}, ...values(note) };
  };
}

function paperAccessFields(parent, original = {}) {
  const panel = element('details');
  panel.append(element('summary','开放获取证据与参考文献'));
  const controls = fields(panel, [
    ['oaSource','开放状态来源','text',200],['oaEvidenceUrl','开放状态证据网址','url',2048],
    ['oaLandingPage','开放版本页面网址','url',2048],['oaPdfUrl','开放 PDF 网址','url',2048],
    ['referencesSource','参考清单来源','text',200],['referencesEvidenceUrl','参考清单证据网址','url',2048],
    ['references','参考文献（每行：DOI 或 OpenAlex 编号 | 题名 | 引文）','textarea',14000],
    ['referenceTotal','来源报告参考总数','number'],
    ['confirmed','参考清单状态',{'':'来源未提供',yes:'已核验（空清单表示来源确认没有参考文献）'}]
  ], {
    ...original,confirmed:Array.isArray(original.references) ? 'yes' : '',
    references:(original.references || []).map(ref => [ref.doi || ref.openAlexId || '',ref.title || '',ref.citation || ''].join(' | '))
  });
  controls.referenceTotal.min = 0;
  parent.append(panel);
  return () => {
    const {references,referenceTotal,confirmed,...edited} = values(controls);
    const data = Object.fromEntries(Object.entries(edited).filter(([,value]) => value));
    const refs = lines(references).map(line => {
      const first = line.indexOf('|'), second = line.indexOf('|',first+1);
      if (first < 0 || second < 0) throw Error('参考文献须按“编号 | 题名 | 引文”填写。');
      const number = line.slice(0,first).trim(), title = line.slice(first+1,second).trim(), citation = line.slice(second+1).trim();
      const previous = original.references?.find(ref => (ref.doi || ref.openAlexId || '') === number
        && (ref.title || '') === title && (ref.citation || '') === citation);
      return previous || {[/^W[0-9]{1,30}$/.test(number) ? 'openAlexId' : 'doi']:number,title,citation};
    });
    if (confirmed || refs.length) {
      const count = referenceTotal === '' ? refs.length : Number(referenceTotal);
      if (!Number.isInteger(count) || count < refs.length) throw Error('来源参考总数须为不小于清单条数的整数。');
      Object.assign(data,{references:refs,referenceTotal:count});
    }
    return data;
  };
}

export async function correctionForm(host, claim, request, workId, report) {
  const prior = claim?.correction;
  const editor = element('div');
  let composeProposal;

  async function load(id) {
    composeProposal = null;
    editor.replaceChildren();
    const template = await request('/api/works/' + encodeURIComponent(id) + '/correction-template');
    const stale = prior && prior.baseRevision !== template.baseRevision;
    const original = (stale ? null : prior?.proposal) ?? template.work;
    const heading = element('p', original.title + ' · 公开题录版本 ' + template.baseRevision);
    editor.append(heading);
    if (stale) editor.append(element('p', '公开题录已有新版本。请核对下方最新资料，重新填写本次修改。'));
    const controls = fields(editor, [
      ['title', '修订后的成果名称', 'text', 1000, true],
      ['date', '成果时间（沿用目录中的日期精度）', 'text', 10],
      ...(original.type === 'PAPER'
        ? [['doi','DOI','text',300], ['citationCount','引用数','number'], ['citationSource','引用数据来源','text',200],
           ['oaStatus','开放获取状态',{UNKNOWN:'未知', OPEN:'已知开放', NOT_FOUND:'未发现开放版本'}]]
        : [['identifier','成果编号','text',200], ['authority','主管、资助或授奖机构','text',200]]),
      ['venue','发表载体或公告名称','text',300], ['abstractText','摘要或说明','textarea',16000],
      ['people','贡献人（每行：姓名 | 学者编号 | 发生时机构编号）','textarea',16000],
      ['institutionIds','成果机构编号（每行一个）','textarea',2000],
      ['fields','研究领域（每行一个）','textarea']
    ], {...original,people:original.contributors?.map(p => [p.name,p.scholarId || '',p.institutionId || ''].join(' | '))});
    if (controls.citationCount) controls.citationCount.min = 0;
    const editAccess = original.type === 'PAPER' ? paperAccessFields(editor,original.details?.paperAccess) : null;
    const attributes = original.type === 'PAPER' ? {} : fields(editor,extras[original.type].map(([key,label,type,limit]) => [key,label,type,limit]),original.details);
    const note = fields(editor, [['evidenceUrl','纠错核验来源网址','url',2048,true], evidence],
                        {evidenceUrl: prior?.evidenceUrl || original.sourceUrl, evidence: claim?.evidence});
    composeProposal = () => {
      const {people,...edits} = values(controls);
      edits.fields = lines(edits.fields);
      edits.institutionIds = lines(edits.institutionIds);
      edits.contributors = contributors(people,original.contributors,original.type);
      if (controls.citationCount) edits.citationCount = edits.citationCount === '' ? null : Number(edits.citationCount);
      const details = {...original.details};
      for (const [key,value] of Object.entries(values(attributes))) {
        if (value) details[key] = attributes[key].tagName === 'TEXTAREA' ? lines(value) : value;
        else delete details[key];
      }
      if (editAccess) {
        const data = editAccess();
        if (Object.keys(data).length) details.paperAccess = data;
        else delete details.paperAccess;
      }
      return {workId:id,baseRevision:template.baseRevision,proposal:{...original,...edits,details},...values(note)};
    };
  }

  if (!claim && !workId) {
    const finder = element('div');
    const controls = fields(finder, [['query','按标题、DOI 或关键词查找成果','search',300], dataset]);
    const search = element('button', '查找成果');
    search.type = 'button';
    search.className = 'secondary-button';
    const results = element('div');
    finder.append(search, results);
    host.append(finder);
    async function searchWorks() {
      const query = controls.query.value.trim();
      if (!query) {
        report('请输入标题、DOI 或关键词。');
        controls.query.focus();
        return;
      }
      search.disabled = true;
      composeProposal = null;
      editor.replaceChildren();
      results.replaceChildren();
      report('正在查找成果…');
      try {
        const params = new URLSearchParams({q: query, dataset: controls.dataset.value, size: 20});
        const data = await request('/api/works?' + params);
        const choices = { '': '请选择需要纠错的记录' };
        for (const item of data.items) choices[item.id] = item.title + ' · ' + (item.dateValue || item.year || '日期未知') + ' · ' + item.id;
        if (!data.items.length) { report('没有匹配的成果，请调整关键词。'); return; }
        const { selected } = fields(results, [['selected','选择成果',choices,null,true]]);
        report(data.total > data.items.length ? '已列出前 20 条，请缩小关键词以定位其他成果。' : '');
        selected.addEventListener('change', async () => {
          composeProposal = null;
          editor.replaceChildren();
          if (!selected.value) return;
          selected.disabled = search.disabled = true;
          report('正在读取当前题录…');
          try { await load(selected.value); report(''); }
          catch (error) { report(error.message); selected.value = ''; }
          finally { selected.disabled = search.disabled = false; }
        });
      } catch (error) { report(error.message); }
      finally { search.disabled = false; }
    }
    search.addEventListener('click', searchWorks);
    controls.query.addEventListener('keydown', event => {
      if (event.key === 'Enter') { event.preventDefault(); if (!search.disabled) searchWorks(); }
    });
  }
  host.append(editor);
  if (claim || workId) await load(prior?.workId || workId);
  return () => {
    if (!composeProposal) throw Error('请先选择需要纠错的公开成果。');
    return composeProposal();
  };
}

export async function renderSpecialForm(type, container, { request, onCreated, claim, workId }) {
  const form = element('form');
  form.className = 'auth-form claim-form';
  form.onsubmit = event => event.preventDefault();
  const body = element('div');
  body.className = 'form-grid';
  const status = element('p');
  status.setAttribute('role', 'status');
  status.className = 'form-message';
  const report = text => { status.textContent = text; };
  form.append(body, status);
  container.replaceChildren(form);
  report('正在准备申请资料…');
  let read;
  try {
    if (type === 'CORRECTION') read = await correctionForm(body, claim, request, workId, report);
    else if (type === 'PORTAL_NEW') read = await portalForm(body, claim, request);
    else if (type === 'SUPPLEMENT') read = await supplementForm(body, claim, request);
    else if (type === 'INDEX') read = indexForm(body, claim);
    else if (type === 'INSTITUTION') read = institutionForm(body, claim);
    else throw Error('请选择申请类型。');
    report('');
  } catch (error) {
    report(error.message);
    return;
  }
  const save = element('button', claim ? '保存修改' : '保存草稿');
  save.className = 'primary-button';
  save.type = 'submit';
  form.append(save);
  form.onsubmit = async event => {
    event.preventDefault();
    if (save.disabled) return;
    save.disabled = true;
    let saved;
    try {
      const details = read();
      report('正在保存申请…');
      const path = '/api/' + endpoints[type] + (claim ? '/' + encodeURIComponent(claim.id) : '');
      const body = claim ? {version: claim.version, details} : details;
      saved = await request(path, {method: 'POST', body});
    } catch (error) {
      report(error.message);
      save.disabled = false;
      return;
    }
    report('申请已保存，可在“我的申请”中提交审核。');
    try { await onCreated(saved); }
    catch (error) { report('申请已保存。刷新我的申请时遇到问题：' + error.message); }
  };
}
