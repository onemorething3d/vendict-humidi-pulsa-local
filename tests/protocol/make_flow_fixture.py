"""Regenerate fixtures/sample.flow with REAL mitmproxy (fake data only).

    ~/.local/share/uv/tools/mitmproxy/bin/python tests/protocol/make_flow_fixture.py
"""
import gzip
import json
import sys
from pathlib import Path

from mitmproxy import http, io
from mitmproxy.test import tflow

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE.parents[1] / "tools"))
from pulsa_fixture import FIXTURE_CONFIG, FIXTURE_PARAMS  # noqa: E402

API = "f51xcgb0l4.execute-api.ap-northeast-2.amazonaws.com"
params = dict(FIXTURE_PARAMS)
params["Local Control"] = {"POP": "test-pop-0000", "Type": 1}
nodes = {"node_details": [{"id": "FAKE0000NODE", "config": FIXTURE_CONFIG, "params": params,
                           "status": {"connectivity": {"connected": True}}}]}

def flow(method, host, path, status, body, req_body=b"", gz=False, auth=True):
    f = tflow.tflow(resp=True)
    f.request = http.Request.make(method, f"https://{host}{path}", req_body,
                                  {"Authorization": "FAKE.TOKEN.VALUE"} if auth else {})
    headers = {"Content-Type": "application/json"}
    raw = body
    if gz:
        headers["Content-Encoding"] = "gzip"
        raw = gzip.compress(body)
    f.response = http.Response.make(status, b"", headers)
    f.response.raw_content = raw
    return f

flows = [
    flow("POST", "app-api.vendict.co.kr", "/api/v1/auth/login", 200, b'{"ok":true}', b'{"id":"x"}', auth=False),
    flow("GET", API, "/prod/v1/user/nodes?node_details=true", 200, json.dumps(nodes).encode(), gz=True),
    flow("PUT", API, "/prod/v1/user/nodes/params?node_id=FAKE0000NODE", 200, b'{"status":"success"}',
         json.dumps({"Humidifier": {"Power": True}}).encode()),
]
with open(HERE / "fixtures" / "sample.flow", "wb") as fh:
    w = io.FlowWriter(fh)
    for f in flows:
        w.add(f)
print("ok")
