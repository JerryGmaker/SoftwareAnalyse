"""Compare raw and rule-assisted questions on the isolated seed-search-demo fixture."""
import argparse
import http.client
import json
import math
import time
from urllib.parse import urlencode


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--port', type=int, required=True, choices=range(18770, 18790))
parser.add_argument('--repeat', type=int, default=100)
args = parser.parse_args()
if not 1 <= args.repeat <= 1000:
    parser.error('repeat must be in 1..1000')
api = http.client.HTTPConnection('127.0.0.1', args.port, timeout=10)


def request(path, data=None):
    body = json.dumps(data).encode() if data else None
    api.request('POST' if data else 'GET', '/api/works' + path, body,
                {'Content-Type': 'application/json'})
    response = api.getresponse()
    payload = json.loads(response.read())
    if response.status != 200:
        raise RuntimeError(f'{path} failed with {response.status}')
    return payload


fixture = request('?' + urlencode({'dataset': 'demo', 'q': '软件缺陷预测'}))
if fixture['total'] != 36:
    raise RuntimeError('Requires isolated demo API preloaded by seed-search-demo.py')
scope = {'dataset': 'demo', 'revision': fixture['revision'], 'size': 10}
results = []
for question, target in [('找 2023 至 2025 年软件缺陷预测论文，最好有开源代码。', range(1, 37)),
                         ('Find papers about software defect prediction in 2024', range(13, 25))]:
    expected = {f'10.99999/course.defects.{i}' for i in target}
    for method in ['raw', 'rules']:
        elapsed = []
        first = None
        for i in range(args.repeat + 1):
            start = time.perf_counter()
            params = {**scope, 'q': question}
            if method == 'rules':
                plan = request('/intent', {'q': question, 'allowModel': False})
                assert plan['mode'] == 'rules'
                params.update(plan['filters'], variant=plan['alternatives'])
            page = request('?' + urlencode(params, doseq=True))
            elapsed.append((time.perf_counter() - start) * 1000)
            ids = [item.get('doi') for item in page['items']]
            if i == 0:
                first = ids
            elif ids != first:
                raise RuntimeError('First page changed during measurement')
        results.append({'question': question, 'method': method, 'hits': page['total'],
                        'precisionAt10': len(expected.intersection(first)) / 10,
                        'firstMs': round(elapsed[0], 2),
                        'warmP95Ms': round(sorted(elapsed[1:])[math.ceil(.95 * args.repeat) - 1], 2)})
api.close()
print(json.dumps({'scope': scope, 'warmRequestsPerCase': args.repeat, 'modelCalls': 0,
                  'results': results}, ensure_ascii=False, indent=2))
