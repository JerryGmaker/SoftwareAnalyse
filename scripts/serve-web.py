"""Serve the browser client and its API on one loopback origin (Python standard library)."""
import argparse
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import mimetypes
from pathlib import Path
import re
import ssl
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
WEB = ROOT / "frontend/web"
PRODUCTION = "https://1.94.41.142:8080"
CA = ROOT / "frontend/AcademicDesktop/Assets/server-ca.pem"
IDENTIFIER = r"[a-zA-Z0-9_-]+"
PUBLIC = re.compile(
    rf"/api/(?:reference|statistics|trends(?:/search|/download)?|works(?:/{IDENTIFIER}(?:/connections)?)?|papers/(?:resolve|search-expansions|external-search)"
    rf"|scholars(?:/{IDENTIFIER}/(?:portal|fields))?|institutions(?:/{IDENTIFIER})?|fields/tree|graph(?:/path|/evidence)?)"
)
SEARCH_POST = {"/api/works/expansions", "/api/papers/external-search", "/api/trends/search", "/api/trends/download"}
CRAWL_READ = re.compile(rf"/api/admin/crawl/(?:sources|checkpoints|tasks(?:/{IDENTIFIER}(?:/pages/\d+)?)?|paper-documents(?:/{IDENTIFIER}/(?:PDF|HTML))?)")
CRAWL_WRITE = re.compile(rf"/api/admin/crawl/(?:tasks(?:/{IDENTIFIER}/actions)?|sources/{IDENTIFIER}/settings|paper-documents)")
QUOTA_MINE = "/api/me/openalex-quota"
JOURNAL_RANKINGS = re.compile(r"/api/admin/journal-rankings/(?:JCR|CAS)")
QUOTA_ADMIN = "/api/admin/crawl/openalex-quotas"
QUOTA_REFRESH = re.compile(rf"{QUOTA_ADMIN}/{IDENTIFIER}/refresh")
AUTH_COOKIE_ROUTES = {"/api/auth/login", "/api/auth/restore", "/api/auth/logout"}
WORKSPACE = re.compile(
    rf"/api/(?:auth/(?:login|register|logout|me|restore)|claims(?:/{IDENTIFIER}(?:/actions)?)?"
    rf"|me/library(?:/(?:selection|favorite|reading|search|remove|clear|folder))?"
    rf"|admin/dashboard(?:/claims|/index-attention)?|me/profile|me/outcomes(?:/inactive|/{IDENTIFIER}/annotation)?|me/statistics"
    rf"|me/outcome-archives|me/outcome-merge-archives|me/feedback|feedback(?:/challenge|/{IDENTIFIER}(?:/status|/supplement)?)?"
    rf"|admin/feedback(?:/{IDENTIFIER})?|admin/(?:audit|imports|lifecycle|quality(?:/conflicts/{IDENTIFIER})?)"
    rf"|admin/(?:authorizations(?:/{IDENTIFIER})?|matches(?:/(?:sources|candidates|{IDENTIFIER})(?:/refresh)?)?)"
    rf"|admin/statistics(?:/tasks(?:/{IDENTIFIER}(?:/retry)?)?)?|admin/catalog-retention(?:/reclaim)?"
    rf"|admin/works/{IDENTIFIER}/(?:lifecycle|changes|lock|revision)|admin/fields/tree|admin/scholars/{IDENTIFIER}/fields"
    rf"|admin/institution-register|admin/institutions/{IDENTIFIER}/(?:history|edit|state)"
    rf"|admin/(?:institution|work)-merges(?:/preview)?"
    rf"|(?:institution|portal|outcome|correction)-applications(?:/{IDENTIFIER})?"
    rf"|index-applications(?:/{IDENTIFIER}(?:/precheck|/results|/actions)?)?"
    rf"|works/{IDENTIFIER}/correction-template)"
)


class Preview(BaseHTTPRequestHandler):
    def log_message(self, *_):
        # Search terms, user names, private request IDs and tokens need no preview log.
        pass

    def reply(self, status, data, content_type, cookies=()):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", "no-store")
        for cookie in cookies:
            self.send_header("Set-Cookie", cookie)
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def fail(self, status, message):
        self.reply(status, json.dumps({"message": message}, ensure_ascii=False).encode(), "application/json")

    def do_GET(self):
        port = self.server.server_port
        host = self.headers.get("Host", "")
        if host not in {f"127.0.0.1:{port}", f"localhost:{port}"}:
            return self.fail(403, "预览仅允许本机地址")
        origin = self.headers.get("Origin")
        if (origin or self.command != "GET") and origin != "http://" + host:
            return self.fail(403, "请求必须来自当前预览页面")
        try:
            target = urlsplit(self.path)
        except ValueError:
            return self.fail(400, "无效的请求地址")
        if target.scheme or target.netloc or target.fragment or not self.path.startswith("/"):
            return self.fail(400, "无效的请求地址")
        if target.path.startswith("/api/"):
            if self.headers.get("Sec-Fetch-Site") in {"cross-site", "same-site"}:
                return self.fail(403, "请求必须来自当前预览页面")
            return self.forward(target.path)
        if self.command != "GET":
            return self.fail(405, "静态资源仅支持读取")
        relative = unquote(target.path).lstrip("/") or "index.html"
        if not re.fullmatch(r"(?:[\w-]+/)*[\w.-]+", relative):
            return self.fail(404, "资源不存在")
        file = (WEB / relative).resolve()
        if not file.is_relative_to(WEB) or not file.is_file():
            return self.fail(404, "资源不存在")
        return self.reply(200, file.read_bytes(), mimetypes.guess_type(file.name)[0] or "application/octet-stream")

    do_POST = do_GET
    do_PUT = do_GET
    do_DELETE = do_GET

    def forward(self, path):
        quota = (path == QUOTA_MINE and self.command in {"GET", "PUT", "DELETE"}
                 or path == QUOTA_MINE + "/refresh" and self.command == "POST"
                 or path == QUOTA_ADMIN and self.command == "GET"
                 or QUOTA_REFRESH.fullmatch(path) and self.command == "POST")
        ranking = self.command == "PUT" and JOURNAL_RANKINGS.fullmatch(path)
        if self.command in {"PUT", "DELETE"} and not (quota or ranking):
            return self.fail(405, "该预览接口不支持此操作")
        public = PUBLIC.fullmatch(path) is not None
        public_search = path in SEARCH_POST and self.command == "POST" and self.server.workspace_enabled
        crawl = (CRAWL_READ if self.command == "GET" else CRAWL_WRITE).fullmatch(path)
        if not public and not crawl and not quota and not ranking and not WORKSPACE.fullmatch(path):
            return self.fail(404, "预览没有此接口")
        if public and self.command != "GET" and not public_search:
            return self.fail(405, "当前预览仅支持读取此公开接口")
        if path in ("/api/me/outcomes", "/api/me/statistics") and self.command != "GET":
            return self.fail(405, "成果关系仅支持读取")
        if not public and not self.server.workspace_enabled:
            return self.fail(403, "当前为生产只读预览；账号业务可在本机演示服务中体验")
        headers = {"Accept": "application/json"}
        if public and self.headers.get("Prefer") == "respond-async":
            headers["Prefer"] = "respond-async"
        if not public and self.headers.get("Authorization"):
            headers["Authorization"] = self.headers["Authorization"]
        cookie_route = path in AUTH_COOKIE_ROUTES
        if cookie_route and self.headers.get("Cookie"):
            headers["Cookie"] = self.headers["Cookie"]
        body = None
        if self.command != "GET":
            empty_quota_action = quota and self.command in {"POST", "DELETE"}
            length = self.headers.get("Content-Length", "0" if empty_quota_action else "")
            if self.headers.get("Transfer-Encoding") or not length.isdecimal() or int(length) > 1_000_000:
                return self.fail(413, "无效的请求长度")
            if self.headers.get_content_type() != "application/json" and not (empty_quota_action and int(length) == 0):
                return self.fail(415, "请使用 JSON")
            headers["Content-Type"] = "application/json"
            body = self.rfile.read(int(length))
        endpoint = self.server.endpoint
        if endpoint.scheme == "https":
            conn = http.client.HTTPSConnection(endpoint.hostname, endpoint.port, timeout=15, context=self.server.tls)
        else:
            conn = http.client.HTTPConnection(endpoint.hostname, endpoint.port, timeout=15)
        try:
            conn.request(self.command, self.path, body, headers)
            response = conn.getresponse()
            if 300 <= response.status < 400:
                return self.fail(502, "上游 API 返回意外重定向")
            cookies = [value for name, value in response.getheaders()
                       if cookie_route and name.lower() == "set-cookie"]
            if response.status == 204:
                return self.reply(204, b"", "application/json", cookies)
            if response.headers.get_content_type() != "application/json":
                return self.fail(response.status if response.status >= 400 else 502, "上游 API 未返回 JSON")
            return self.reply(response.status, response.read(), "application/json", cookies)
        except (OSError, http.client.HTTPException):
            return self.fail(502, "无法连接上游 API，请检查服务地址及 HTTPS 证书")
        finally:
            conn.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream", default=PRODUCTION, help="the production origin or an explicit local HTTP API")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--allow-production-writes", action="store_true", help="enable production account workflows")
    args = parser.parse_args()
    addr = args.upstream.rstrip("/")
    if addr != PRODUCTION and not re.fullmatch(r"http://(?:127\.0\.0\.1|localhost):[0-9]{1,5}", addr):
        parser.error("select the production origin or a loopback HTTP origin")
    endpoint = urlsplit(addr)
    if not (1 <= args.port <= 65535 and 1 <= endpoint.port <= 65535):
        parser.error("invalid port")
    with ThreadingHTTPServer(("127.0.0.1", args.port), Preview) as server:
        server.endpoint = endpoint
        server.workspace_enabled = addr != PRODUCTION or args.allow_production_writes
        server.tls = ssl.create_default_context(cafile=str(CA)) if addr == PRODUCTION else None
        print(f"Preview http://127.0.0.1:{server.server_port} -> {addr}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
