import {node, field, button, form, facts, disclosure, link, params, identifier as id} from './ui.js';
import {listView, open, post, json, uniqueRequest, reasonField, evidenceField} from './admin-list.js';
import {correctionForm} from './special-claims.js';

export function mountGovernance(host, view, showConflicts = false) {
  const lifecycle = node('section');
  const changes = node('section');
  const quality = node('section');
  const merge = node('section');
  host.append(disclosure('成果状态与修订',lifecycle), disclosure('资料质量与冲突裁决',quality),
    disclosure('成果归并',merge),disclosure('按编号修订或查历史',changes));

  const loadQuality = listView(quality,view,'/api/admin/quality',{
    rowsKey:'conflicts',
    rowLabel:row => row.title + ' · ' + row.sourceName,
    metrics:[['待裁决冲突','openConflicts'],['未分类成果','unclassified'],['机构待匹配','institutionUnmatched'],['有来源成果','withSource'],['失败采集','failedCrawls']],
    async show(out,row,reload) {
      const endpoint = '/api/admin/quality/conflicts/' + id(row.id);
      const conflict = await view.api(endpoint);
      out.append(node('h3','冲突双方与核验依据'),json(conflict));
      if (conflict.state !== 'OPEN') return;
      out.append(form([
        field('裁决','action',{options:{'':'请选择',ADOPT:'采纳来源提案',KEEP:'保留当前公开记录',REJECT:'驳回提案'},required:true}),
        field('核验依据','reason',reasonField),
        field('锁定规范题录','locked',{type:'checkbox',value:conflict.locked})
      ],'提交裁决',async data => {
        await post(view,endpoint,{version:conflict.version,baseRevision:conflict.currentRevision,
          action:data.get('action'),reason:data.get('reason'),locked:data.has('locked')});
        out.replaceChildren(node('p','裁决已保存。'));
        await reload();
      },view.status));
    }
  });
  const loadLifecycle = listView(lifecycle,view,'/api/admin/lifecycle',{
    filters:[field('题名或成果编号','q'),field('生命周期','state',{options:{'':'全部',ACTIVE:'有效',RETRACTED:'撤稿或失效',DELETED:'已软删除'}})],
    async show(out,row,reload) {
      out.append(node('h3',row.title),facts([['成果编号',row.id],['状态',row.lifecycleState],['题录修订',row.revision]]));
      if (row.lifecycleState !== 'DELETED') out.append(button('修订与人工锁定',open(view,() => workTools(out,view,row.id))));
      const endpoint = '/api/admin/works/' + id(row.id) + '/lifecycle';
      const history = await view.api(endpoint);
      out.append(disclosure('生命周期历史',json(history)));
      const options = row.lifecycleState === 'DELETED' ? {RESTORE:'恢复软删除成果'}
        : row.lifecycleState === 'RETRACTED' ? {REINSTATE:'解除失效标记',DELETE:'软删除'}
        : {RETRACT:'标记撤稿或失效',DELETE:'软删除'};
      const identify = uniqueRequest();
      out.append(form([
        field('状态操作','action',{options:{'':'请选择',...options},required:true}),field('核验依据','reason',reasonField),
        field('证据网址','evidenceUrl',evidenceField),field('确认变更上述成果状态','confirmed',{type:'checkbox',required:true})
      ],'发布状态变更',async values => {
        const {confirmed,...payload} = Object.fromEntries(values);
        await post(view,endpoint,identify({...payload,baseRevision:row.revision}));
        out.replaceChildren(node('p','成果状态已发布。'));
        await reload();
      },view.status));
    }
  });
  const work = node('div');
  changes.append(form([field('成果编号','id',{required:true,maxLength:80})],'读取规范题录',data => workTools(work,view,data.get('id')),view.status),work);
  mountMerge(merge,view,'work');
  // Fetch large governance queues only when the corresponding panel is opened.
  for (const [section, load] of [[lifecycle,loadLifecycle],[quality,loadQuality]]) {
    section.parentElement.addEventListener('toggle',() => {
      if (section.parentElement.open && !section.dataset.loaded) {
        section.dataset.loaded = 'true';
        open(view,load)();
      }
    });
  }
  if (showConflicts) quality.parentElement.open = true;
}

async function workTools(host, view, workId) {
  const base = '/api/admin/works/' + id(workId);
  const current = await view.api('/api/works/' + id(workId) + '/correction-template');
  const details = node('section',null,'migration-stack');
  details.append(node('h3',current.work.title),facts([['编号',workId],['基准版本',current.baseRevision],['人工锁定',current.locked?'已锁定':'未锁定']]));
  const history = node('div');
  const editor = node('div');
  details.append(button('查看公开修订历史',open(view,async () => history.replaceChildren(json(await view.api(base + '/changes'))))),history);
  details.append(form([field('锁定操作的理由','reason',reasonField)],current.locked?'解除人工锁定':'人工锁定',async values => {
    await post(view,base + '/lock',{baseRevision:current.baseRevision,locked:!current.locked,reason:values.get('reason')});
    await workTools(host,view,workId);
    view.status.textContent = '锁定状态已更新。';
  },view.status));
  const compose = await correctionForm(editor,null,view.api,workId,message => {view.status.textContent = message;});
  const send = form([field('修订后锁定规范题录','locked',{type:'checkbox',value:current.locked})],'发起公开修订',async values => {
    const change = compose();
    await post(view,base + '/revision',{baseRevision:change.baseRevision,work:change.proposal,
      reason:change.evidence,evidenceUrl:change.evidenceUrl,locked:values.has('locked')});
    await workTools(host,view,workId);
    view.status.textContent = '新题录版本已发布。';
  },view.status);
  send.prepend(editor);
  details.append(send);
  if (!view.signal.aborted) {
    const previous = host.querySelector(':scope > [data-work-tools]');
    details.dataset.workTools = '';
    if (previous) previous.replaceWith(details);
    else host.append(details);
  }
}

export function mountMerge(host, view, kind) {
  const institutions = kind === 'institution';
  const endpoint = '/api/admin/' + kind + '-merges';
  const result = node('div',null,'migration-stack');
  const term = institutions ? '机构' : '成果';
  host.append(form([
    field('待归并' + term + '编号','source',{required:true,maxLength:80}),
    field('保留' + term + '编号','target',{required:true,maxLength:80})
  ],'读取双方与影响范围',async (data, previewForm) => {
    result.replaceChildren();
    const original = Object.fromEntries(data);
    const preview = await view.api(endpoint + '/preview?' + params(original));
    if (view.signal.aborted || previewForm.elements.source.value !== original.source || previewForm.elements.target.value !== original.target) return;
    const identify = uniqueRequest();
    const base = institutions ? {sourceId:original.source,targetId:original.target,sourceVersion:preview.source.version,
      targetVersion:preview.target.version,duplicateConfirmed:true}
      : {sourceId:preview.sourceId,targetId:preview.targetId,sourceRevision:preview.sourceRevision,targetRevision:preview.targetRevision};
    result.append(json(preview),form([
      field('归并理由','reason',reasonField),field('证据网址','evidenceUrl',evidenceField),
      field('确认两条记录重复并保留所选目标','confirmed',{type:'checkbox',required:true})
    ],'提交归并',async values => {
      if (previewForm.elements.source.value !== original.source || previewForm.elements.target.value !== original.target)
        throw new Error('编号已改变，请重新读取双方。');
      const {confirmed,...input} = Object.fromEntries(values);
      const data = await post(view,endpoint,identify({...base,...input}));
      result.replaceChildren(node('p','归并已发布。'),json(data));
    },view.status));
  },view.status),result);
}

export function mountAuthorization(host,view) {
  const endpoint = '/api/admin/authorizations';
  const load = listView(host,view,endpoint,{
    filters:[field('账号、姓名或学者编号','q')],rowLabel:row => (row.displayName || row.username) + ' · ' + row.scholarName,
    async show(out,row,reload) {
      const path = endpoint + '/' + id(row.id);
      const result = await view.api(path);
      const portal = result.portal[0];
      out.append(node('h3',row.displayName || row.username),disclosure('授权与变更依据',json(result)));
      if (!portal) return;
      const options = {['portal:' + portal.bindingId]:'撤销门户管理权限 · ' + portal.name};
      for (const outcome of result.outcomes) options['outcome:' + outcome.bindingId] = '撤销成果关联 · ' + outcome.title;
      const identify = uniqueRequest();
      out.append(form([
        field('授权对象','binding',{options:{'':'请选择',...options},required:true}),field('撤销理由','reason',reasonField),
        field('核验证据网址','evidenceUrl',evidenceField),field('确认撤销所选授权','confirmed',{type:'checkbox',required:true})
      ],'撤销授权',async data => {
        const [kind,binding] = data.get('binding').split(':');
        const outcome = result.outcomes.find(item => String(item.bindingId) === binding);
        await post(view,path,identify({
          action:kind === 'portal' ? 'REVOKE_PORTAL' : 'REVOKE_OUTCOME',bindingId:Number(binding),
          annotationVersion:outcome?.annotationVersion ?? null,reason:data.get('reason'),evidenceUrl:data.get('evidenceUrl')
        }));
        out.replaceChildren(node('p','授权已更新。'));
        await reload();
      },view.status));
    }
  });
  return load();
}
