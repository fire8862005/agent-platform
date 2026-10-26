"""独立的既有系统 HTTP 样例；所有数据均为演示数据。"""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/customers/C1001":
            status, body = 200, {
                "customerId": "C1001", "status": "ACTIVE",
                "name": "李四（远程演示数据）", "source": "legacy-http-sample",
            }
        else:
            status, body = 404, {"error": "演示库仅提供 /customers/C1001"}
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    server = ThreadingHTTPServer(("127.0.0.1", 19090), Handler)
    print("Legacy HTTP sample: http://127.0.0.1:19090/customers/C1001")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
