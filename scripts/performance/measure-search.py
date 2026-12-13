"""Read-only repeatable search benchmark for an isolated 10k demo catalog."""
import argparse, concurrent.futures as cf, csv, http.client, json, math
import pathlib, platform, statistics, threading, time, urllib.parse

CASES = {
    "chinese_hot": {"q":"检索"},
    "english_phrase": {"q":"machine learning"},
    "rare": {"q":"00005"},
    "doi": {"q":"10.99999/demo.5"},
    "author_institution": {"type":"PAPER","author":"林知远","institution":"I1","from":"2019","to":"2024"},
    "boolean": {"booleanQuery":"软件 AND 架构 AND NOT 并发"},
    "deep": {"page":500},
    "empty": {"q":"neverindexed9999999"},
}
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--port", type=int, required=True)
parser.add_argument("--out", type=pathlib.Path, required=True)
parser.add_argument("--repeat", type=int, default=100)
parser.add_argument("--compare", type=pathlib.Path)
parser.add_argument("--plan-probe", action="store_true", help="Run each query once, for PostgreSQL auto_explain capture")
args = parser.parse_args()
if args.port not in range(18770,18774) or args.repeat<1:
    parser.error("Use the isolated QA listener on 18770–18773 with positive repeats.")
args.out.mkdir(parents=True,exist_ok=True)
sessions = threading.local()
revision = None
samples = []
expected = {}

def query(name,case,phase,path="/api/works"):
    options={"dataset":"demo",**case}
    if path=="/api/works":
        options.update(size=10)
        if case.get('q'): options.update(preferExact="true")
    if revision is not None: options.update(revision=revision)
    if not hasattr(sessions,"client"):
        sessions.client=http.client.HTTPConnection("127.0.0.1",args.port,timeout=15)
    client=sessions.client
    route=path+"?"+urllib.parse.urlencode(options)
    start=time.perf_counter_ns()
    code="";rid="";timing="";data={}
    try:
        client.request("GET",route,headers={"Accept":"application/json"})
        reply=client.getresponse()
        code=str(reply.status)
        rid=reply.getheader("X-Search-Request","")
        timing=reply.getheader("Server-Timing","")
        data=json.loads(reply.read())
    except Exception as exc:
        client.close()
        code="timeout" if isinstance(exc,TimeoutError) else type(exc).__name__
    ms=round((time.perf_counter_ns()-start)/1e6,3)
    signature={"revision":data.get("revision"),"total":data.get("total"),"page":data.get("page"),
               "ids":[i["id"] for i in data.get("items",[])]}
    if code=="200" and path=="/api/works":
        if signature["total"] is None or signature["revision"] is None or signature["page"]!=case.get('page',0):
            code="bad-response"
        elif expected.get(name,signature)!=signature:
            code="mismatch"
    return (phase,name,ms,code,rid,timing),signature,route

def summary(rows):
    times=sorted(row[2] for row in rows)
    return {"n":len(rows),"p50_ms":round(statistics.median(times),3),"p95_ms":times[math.ceil(.95*len(rows))-1],
        "errors":sum(row[3]!="200" for row in rows),"timeouts":sum(row[3]=="timeout" for row in rows)}

first,scope,_=query("browse",{},"cold")
if first[3]!="200" or scope["total"]!=10000:
    raise RuntimeError(f"Requires a fresh, isolated demo catalog of exactly 10000 items, found {scope['total']} (status {first[3]})")
revision=scope["revision"]
samples.append(first)
routes={}
for name,case in CASES.items():
    measurement,signature,route=query(name,case,"first")
    print(name,measurement[2:4],signature["total"],flush=True)
    samples.append(measurement)
    expected[name]=signature
    routes[name]=route
    if args.plan_probe: time.sleep(.2)
samples.append(query("statistics",{},"first","/api/statistics")[0])
if not args.plan_probe:
    for clients in (1,20):
        for name,case in CASES.items():
            with cf.ThreadPoolExecutor(max_workers=clients) as pool:
                list(pool.map(lambda _:query(name,case,"warmup"),range(clients)))
                runs=[r[0] for r in pool.map(lambda _:query(name,case,f"warm-{clients}"),range(args.repeat))]
                samples.extend(runs)
                print(clients,name,summary(runs),flush=True)

report={"environment":platform.platform(),"revision":revision,"routes":routes,"results":expected,"metrics":{}}
for phase,name in dict.fromkeys((row[0],row[1]) for row in samples):
    report["metrics"][phase+"/"+name]=summary([row for row in samples if row[:2]==(phase,name)])
if args.compare:
    base=json.loads(args.compare.read_text(encoding="utf-8"))
    report["matchesBaseline"]={name:sig==base["results"].get(name) for name,sig in expected.items()}
with (args.out/"samples.csv").open("w",encoding="utf-8",newline="") as f:
    writer=csv.writer(f);writer.writerow(["phase","case","elapsed_ms","status","request_id","server_timing"]);writer.writerows(samples)
(args.out/"report.json").write_text(json.dumps(report,indent=2,ensure_ascii=False)+"\n",encoding="utf-8")
if any(r[3]!="200" for r in samples) or not all(report.get("matchesBaseline",{}).values()):
    raise SystemExit("Review measured failures or result changes.")
