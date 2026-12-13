"""Seed a disposable, demo-only academic platform on the local loopback interface."""
import argparse
import contextlib
import http.client
import json
import sys
from urllib.parse import urlencode

TOPIC = '星图溯源'
SOURCE = '课程模拟图谱 v1'
KEY = 'relation-acceptance-v1'
BASE = 'https://example.org/demo/' + KEY + '/'
NOTICE = '仅用于课程演示。题录、引用、审核依据和资源均为虚构，示例网址不提供实际内容。'
NAMES = ['林知远', '林知远', '陈思宁', '周予安', '李文澜', '王清和']
# IDs 4 and 5 intentionally cite each other. ID 6 has no year and no reference metadata.
PAPERS = [
    ('证据链的起点', 2020, [], (1, 2)),
    ('跨库证据对齐（预印本）', 2021, [1], (2, 3)),
    ('跨库证据对齐（正式版）', 2022, [1, 2], (2, 3)),
    ('协作网络的时间切片', 2024, [3, 5], (1, 4)),
    ('图结构与信息回溯', 2024, [3, 4], (3, 5)),
    ('独立样本与缺失年份', None, None, (6,)),
]


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def doi(i):
    return '10.99999/course.graph.v1.' + str(i)


def fixture():
    def work(i, title, year, authors, role, **fields):
        people = [dict(scholarId=f'S{n}', name=NAMES[n-1], role=role,
                       institutionId=f'I{(n-1)%4+1}', rawAffiliations=[]) for n in authors]
        return dict(title=f'{TOPIC} · {title}（课程模拟）', date=str(year) if year else None,
                    sourceKey=f'{KEY}-{i}', sourceUrl=BASE+str(i), simulated=True,
                    abstractText=NOTICE, venue='课程模拟研究档案', oaStatus='UNKNOWN',
                    contributors=people, institutionIds=sorted({p['institutionId'] for p in people}),
                    fields=['知识图谱'], **fields)

    rows = {}
    for i, (title, year, refs, authors) in enumerate(PAPERS, 1):
        details = dict(notice=NOTICE, keywords=['证据链', '图计算', 'Graph' if i % 2 else 'Ｇｒａｐｈ'])
        if refs is not None:
            references = [dict(doi=doi(n), title=PAPERS[n-1][0]) for n in refs]
            if i == 3:
                references.append(dict(citation='未匹配的模拟参考条目，仅用于说明缺失标识'))
            details['paperAccess'] = dict(references=references, referencesSource=SOURCE,
                referencesEvidenceUrl=BASE+f'refs-{i}', referenceTotal=5 if i == 3 else len(refs))
        rows[i] = work(i, title, year, authors, 'AUTHOR', type='PAPER', doi=doi(i), details=details)
    rows[3].update(citationCount=12, citationSource='课程模拟外部计数')
    for i, title, kind, role, field, year in [
        (7, '可核验图谱研究计划', 'PROJECT', 'PI', 'approval_number', 2020),
        (8, '边证据检索方法', 'PATENT', 'INVENTOR', 'application_number', 2023),
        (9, '研究协作团队奖', 'AWARD', 'AWARDEE', 'award_project_number', 2025),
    ]:
        details = dict(notice=NOTICE)
        if i == 8:
            details.update(grantEvidence='模拟授权记录', jurisdiction='DEMO')
        if i == 9:
            details.update(awardName='模拟协作奖', recipientType='PERSON')
        rows[i] = work(i, title, year, (1, i-5), role, type=kind, authority='DEMO-GRAPH',
                       identifier=f'GRAPH-V1-{i}', identifierType=field, details=details)
    return rows


def proposals(ids):
    # Submit explicit, immutable assertions. Never approve anything from the general review queue.
    for src, kind, target, title in [
        (7, 'FUNDS', 3, '项目资助论文'), (7, 'PRODUCES', 4, '项目产出论文'),
        (7, 'PRODUCES', 8, '项目产出专利'), (7, 'SUPPORTS', 9, '项目支撑获奖'),
        (3, 'PREPRINT', 2, '预印本'), (2, 'PUBLISHED', 3, '正式版'),
        (3, 'CODE', None, '证据对齐代码'), (7, 'DATASET', None, '证据链数据集'),
        (7, 'SOFTWARE', None, '可视化工具'),
    ]:
        path = BASE+f'{src}-{kind}-{target or 0}'
        body = dict(workId=ids[src], targetId=ids.get(target), kind=kind, label=TOPIC+' · '+title,
                    evidenceUrl=path, evidence=NOTICE, versionLabel='', versionDate='',
                    resourceUrl='', accessState='', licenseText='')
        if kind in ('PREPRINT', 'PUBLISHED'):
            body.update(versionLabel='v1' if target == 2 else 'v2',
                        versionDate='2021-06-01' if target == 2 else '2022-09-15')
        if target is None:
            body.update(resourceUrl=path+'/fixture', versionLabel='v1.0', licenseText='模拟材料，无实际许可',
                        accessState='OFFLINE' if kind == 'SOFTWARE' else 'UNKNOWN')
        yield body


def seed(port):
    def api(path, payload=None, token=None):
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer '+token
        # No remote host argument, environment proxy, automatic redirects or external evidence requests.
        with contextlib.closing(http.client.HTTPConnection('127.0.0.1', port, timeout=25)) as conn:
            body = json.dumps(payload, ensure_ascii=False).encode('utf-8') if payload is not None else None
            conn.request('POST' if body is not None else 'GET', '/api/'+path, body, headers)
            response = conn.getresponse()
            raw = response.read()
            require(200 <= response.status < 300, f'{path} HTTP {response.status}')
            return json.loads(raw) if raw else {}

    def search(**args):
        result = api('works?'+urlencode(dict(dataset='demo', size=20, **args)))
        require(result['dataset'] == 'demo' and all(w['simulated'] is True for w in result['items']),
                '检索返回非模拟记录，已停止。')
        return result

    def defect_count():
        return search(type='PAPER', q='软件缺陷预测', **{'from': 2023, 'to': 2025})['total']

    def graph(work_id):
        return api('research/works/'+work_id+'?dataset=demo')

    require(api('works?dataset=real&size=1')['total'] == 0, '仅限全模拟临时库。')
    marker = search(q='10.99999/demo.1')
    require(any(w.get('doi') == '10.99999/demo.1' for w in marker['items']), '缺少预置演示标记。')
    before = defect_count()
    rows = fixture()
    existing = search(q=TOPIC)
    require(existing['total'] in (0, len(rows)), '已有不完整或冲突的同名样本，请核对后再试。')
    with contextlib.ExitStack() as stack:
        def login(name, role):
            session = api('auth/login', dict(username=name, password='DemoPass2026!'))
            stack.callback(api, 'auth/logout', {}, session['token'])
            user = session['user']
            require(user['username'] == name and user['role'] == role, '演示账号或角色不符。')
            return session['token']

        reader = login('reader', 'USER')
        admin = login('admin', 'ADMIN')
        if existing['total'] == 0:
            for i in range(1, 7):
                require(search(q=doi(i))['total'] == 0, '专用模拟 DOI 已占用，拒绝合并。')
            api('admin/imports', dict(requestKey=KEY, sourceName=SOURCE, works=list(rows.values())), admin)
        batch = search(q=TOPIC)
        ids = {}
        for key, original in rows.items():
            matches = [w for w in batch['items'] if w['title'] == original['title']
                       and w['type'] == original['type'] and w['primarySourceName'] == SOURCE
                       and w.get('doi') == original.get('doi') and w.get('identifier') == original.get('identifier')
                       and w['lifecycleState'] == 'ACTIVE']
            require(len(matches) == 1, f'无法确认专用样本 {key}，拒绝关联其他记录。')
            ids[key] = matches[0]['id']

        seen = {}
        page = 0
        while True:
            desk = api('research/desk?page='+str(page), token=reader)
            for record in desk['items']:
                if record['mine'] and record['simulated'] and record['workId'] in ids.values():
                    key = record['evidenceUrl']
                    require(key not in seen, '发现重复审核依据，请人工确认。')
                    seen[key] = record
            if not desk['more']:
                break
            page += 1

        decisions = []
        for item in proposals(ids):
            row = seen.get(item['evidenceUrl'])
            if row is None:
                row = api('research/proposals', dict(item, revision=batch['revision']), reader)
            else:
                require(all(row[k] == v for k, v in item.items()), '关联材料已变动，停止自动核验。')
                if row['state'] == 'APPROVED':
                    continue
            require(row['state'] == 'PENDING' and row['version'] == 1, '不覆盖已有审核决定。')
            decisions.append(dict(id=row['id'], version=1, action='APPROVE', reason=NOTICE,
                                  evidenceUrl=item['evidenceUrl']))
        if decisions:
            results = api('research/reviews', dict(items=decisions), admin)['items']
            require(len(results) == len(decisions) and all(r.get('state') == 'APPROVED' for r in results),
                    '部分模拟关联未获批准，请检查演示审核台。')

    center, project = graph(ids[3]), graph(ids[7])
    require(center['referencesState'] == 'PARTIAL' and center['citingTotal'] == 2
            and len(center['references']) == 2 and len(project['records']) == 6, '图谱核验失败。')
    require(defect_count() == before, '原软件缺陷预测命中数发生变化。')
    home = f'http://127.0.0.1:{port}/api/web/relations.html?dataset=demo&'
    print(json.dumps(dict(dataset='demo', revision=center['revision'], inserted=0 if existing['total'] else len(rows),
        reviewed=len(decisions), defectCount=before, paper=home+'id='+ids[3], project=home+'id='+ids[7],
        isolated=home+'id='+ids[6], empty=home+'id='+ids[1], report=home+urlencode(dict(view='report', q=TOPIC))),
        indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, required=True)
    parser.add_argument('--confirm-local-demo', action='store_true')
    args = parser.parse_args()
    if not args.confirm_local_demo or (args.port not in range(18770, 18790) and args.port != 18794):
        parser.error('Use --confirm-local-demo and a loopback demo port (18770–18789 or 18794).')
    try:
        seed(args.port)
    except (ValueError, RuntimeError, KeyError, OSError, http.client.HTTPException) as failure:
        print(str(failure), file=sys.stderr)
        sys.exit(1)
