"""Add 36 synthetic defect-prediction papers to a disposable, local demo API."""
import argparse
import http.client
import json
import os

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--port',type=int,required=True)
parser.add_argument('--confirm-local-demo',action='store_true')
args=parser.parse_args()
if not args.confirm_local_demo or args.port not in range(18770,18790):
    parser.error('Use an isolated loopback demo port (18770–18789) and --confirm-local-demo.')
connection=http.client.HTTPConnection('127.0.0.1',args.port,timeout=30)

def post(path,payload,token=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    connection.request('POST',path,json.dumps(payload,ensure_ascii=False).encode('utf-8'),headers)
    response=connection.getresponse()
    body=response.read()
    if not 200<=response.status<300:
        raise RuntimeError(f'{path} failed ({response.status}): '+str(json.loads(body).get('message','')))
    return json.loads(body) if body else {}

names=['林知远','林知远','陈思宁','周予安','李文澜','王清和','赵亦舟','刘星遥','孙嘉禾','吴明川','郑时雨','许予墨']
topics=['代码审查','跨项目迁移','特征选择','测试覆盖率','数据漂移','版本演化','图神经网络','类别不平衡','解释性分析','变更记录','文本表示','增量学习']
works=[]
for i in range(36):
    year=str(2023+i//12)
    source='search-acceptance-v1-'+str(i+1)
    people=[{'scholarId':f'S{j+1}','name':names[j],'role':'AUTHOR','institutionId':f'I{j%4+1}','rawAffiliations':[]}
            for j in [i%12,(i+1+i//12)%12]]
    works.append({'type':'PAPER','title':f'软件缺陷预测中的{topics[i%12]} · {year}（课程模拟）',
       'date':year,'doi':f'10.99999/course.defects.{i+1}','venue':'课程模拟软件工程学报',
       'abstractText':f'软件缺陷预测（software defect prediction）与{topics[i%12]}的课程演示记录。仅供验收，非真实研究。',
       'contributors':people,'institutionIds':list(dict.fromkeys(p['institutionId'] for p in people)),
       'fields':['软件工程'],'sourceUrl':'https://example.org/demo/'+source,'sourceKey':source,
       'oaStatus':'UNKNOWN','simulated':True,'details':{'notice':'课程模拟记录，仅用于端到端验收。'}})
login=post('/api/auth/login',{'username':'admin','password':os.getenv('ACADEMIC_ADMIN_PASSWORD','DemoPass2026!')})
try:
    response=post('/api/admin/imports',{'requestKey':'search-acceptance-v1','sourceName':'课程模拟检索验收 v1','works':works},login['token'])
    print(json.dumps({'dataset':'demo','submitted':len(works),'revision':response.get('revision')}))
finally:
    post('/api/auth/logout',{},login['token'])
    connection.close()
