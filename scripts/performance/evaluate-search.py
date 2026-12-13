"""Build a labelled, synthetic test slice and compare local lexical and hybrid rankings.
For disposable demo instances only. Never imports into the deployed catalog.
"""
import argparse
import http.client
import json
import math
import os
import pathlib
import statistics
import time
from urllib.parse import urlencode

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--port', type=int, required=True)
parser.add_argument('--confirm-local-demo', action='store_true')
parser.add_argument('--out', type=pathlib.Path, required=True)
parser.add_argument('--repeat', type=int, default=100)
args = parser.parse_args()
if (not args.confirm_local_demo or args.port not in range(18770, 18790)
        or args.repeat < 1):
    parser.error('Use an isolated local demo API on 18770–18789 and --confirm-local-demo.')
client = http.client.HTTPConnection('127.0.0.1', args.port, timeout=30)
field = 'SearchEvalFixture2026'
# Gold labels are assigned by topic before ingestion. The ambiguous query means a
# human reviewer checking a source change, not an editorial review of a textbook.
labels = {
    'Chinese': ('回归测试', 'regression'),
    'English': ('query optimization', 'databases'),
    'cross-language': ('知识图谱', 'knowledge'),
    'exact': ('10.99999/eval.knowledge.6', 'identifier'),
    'ambiguous': ('代码审查', 'review'),
}
groups = {
    'regression': '回归测试中的用例选择',
    'databases': 'Query optimization with adaptive cost estimates',
    'knowledge': 'Knowledge graph entity linking',
    'review': '代码审查中的补丁质量分析',
    'editorial': '《代码审查》教材的装帧设计与发行',
}
examples = []
gold = {key: [] for key in groups}
for key, name in groups.items():
    for number in range(1, 11):
        source = f'eval.{key}.{number}'
        doi = '10.99999/' + source
        gold[key].append(doi)
        examples.append({
            'type': 'PAPER', 'title': f'{name} · fixture {number}',
            'date': str(2015 + number), 'doi': doi, 'venue': 'Course evaluation',
            'abstractText': 'Simulated paper for search evaluation only.',
            'contributors': [{'scholarId': 'S1', 'name': '林知远', 'role': 'AUTHOR',
                              'institutionId': 'I1', 'rawAffiliations': []}],
            'institutionIds': ['I1'], 'fields': [field],
            'sourceUrl': 'https://example.org/synthetic/' + source, 'sourceKey': source,
            'oaStatus': 'UNKNOWN', 'simulated': True, 'details': {'synthetic': True},
        })
gold['identifier'] = [labels['exact'][0]]

def call(path, data=None, token=None):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    client.request('GET' if data is None else 'POST', '/api/' + path,
                   json.dumps(data).encode() if data is not None else None, headers)
    result = client.getresponse()
    data = json.loads(result.read() or b'{}')
    if result.status != 200 and result.status != 201:
        raise RuntimeError((path, result.status, data.get('message', '')))
    return data

auth = call('auth/login', {'username': 'admin',
                            'password': os.getenv('ACADEMIC_ADMIN_PASSWORD', 'DemoPass2026!')})
try:
    rev = call('admin/imports', {'requestKey': 'quality-evaluation-fixture-v1',
               'sourceName': 'Search Quality Fixture', 'works': examples}, auth['token'])['revision']
finally:
    call('auth/logout', {}, auth['token'])

def evaluate(q, algorithm):
    path = 'works' if algorithm == 'lexical' else 'works/hybrid'
    params = dict(dataset='demo', field=field, q=q, revision=rev)
    if algorithm == 'lexical':
        params['preferExact'] = 'true'
    start = time.perf_counter_ns()
    result = call(path + '?' + urlencode(params))
    latency = round((time.perf_counter_ns()-start)/1e6, 3)
    dois = [entry.get('item', entry)['doi'] for entry in result['items'][:10]]
    return result.get('mode', 'lexical'), dois, latency

for attempt in range(35):
    if evaluate('知识图谱', 'hybrid')[0] == 'hybrid':
        break
    time.sleep(1)
else:
    raise RuntimeError('Concept worker did not index the fixture in time')
report = {'synthetic': True, 'records': len(examples), 'revision': rev, 'samples': {}}
for key, (q, category) in labels.items():
    sample = {'query': q, 'relevant': gold[category]}
    report['samples'][key] = sample
    for algorithm in ('lexical', 'hybrid'):
        mode, hits, _ = evaluate(q, algorithm)
        if key == 'exact':
            assert hits and hits[0] == q, 'identifier must be first'
        times = []
        for _ in range(args.repeat):
            current, repeat, elapsed = evaluate(q, algorithm)
            assert current == mode and repeat == hits, 'unstable local rank order'
            times.append(elapsed)
        relevant = len(set(hits).intersection(gold[category]))
        sample[algorithm] = {
            'mode': mode, 'top': hits, 'p_at_10': relevant / 10,
            'relevant_fraction_returned': relevant / max(1, len(hits)),
            'empty': not hits, 'p50_ms': round(statistics.median(times), 3),
            'p95_ms': sorted(times)[math.ceil(.95 * len(times))-1],
            'model_calls': 0, 'latencies_ms': times,
        }
        print(key, algorithm, mode, relevant, len(hits), sample[algorithm]['p95_ms'], flush=True)
args.out.parent.mkdir(exist_ok=True, parents=True)
args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf8')
client.close()
