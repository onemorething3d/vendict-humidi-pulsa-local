#!/usr/bin/env python3
"""Extract RainMaker node settings from a mitmproxy capture of the Vendict app.

Input: mitmproxy dump (``mitmdump -w x.flow`` / mitmweb "Save"), a HAR file, or
a raw JSON response body saved from ``/v1/user/nodes?node_details=true``.

Output (stdout or --out): node_id, device names, every param's metadata
(type / data_type / bounds / valid_strs / properties), current values,
local_control_type, PoP, plus a list of auth-related endpoints seen (paths only).

Secrets: the PoP and tokens are never printed to the terminal. ``--out`` and
``--pulsa-config`` files are written with mode 600. ``--token-out`` saves the
last Authorization header value seen (for the optional cloud fallback).

    python tools/extract_rainmaker.py captures/vendict.flow --out captures/nodes.json \
        --pulsa-config pulsa.json
"""

from __future__ import annotations

import argparse
import gzip
import json
import os
import sys
import zlib
from pathlib import Path
from typing import Any, Iterator
from urllib.parse import parse_qs, urlsplit

# append, not insert: the integration dir has select.py/sensor.py etc. that would shadow stdlib
sys.path.append(str(Path(__file__).resolve().parents[1] / "custom_components" / "vendict_pulsa"))
from protocomm.model import NodeMeta  # noqa: E402

NODES_PATH = "/user/nodes"
PARAMS_PATH = "/user/nodes/params"
AUTH_HINTS = ("login", "token", "auth", "refresh", "signin", "sign-in", "session", "oauth", "cognito")


# ----------------------------------------------------------- generic exchanges
class Exchange:
    __slots__ = ("method", "url", "status", "req_headers", "resp_headers", "req_body", "resp_body")

    def __init__(self, method, url, status, req_headers, resp_headers, req_body, resp_body):
        self.method = method
        self.url = url
        self.status = status
        self.req_headers = req_headers  # list[(lower name, value)]
        self.resp_headers = resp_headers
        self.req_body = req_body
        self.resp_body = resp_body

    def header(self, name: str, response: bool = False) -> str | None:
        for k, v in self.resp_headers if response else self.req_headers:
            if k == name:
                return v
        return None


def _decode_body(body: bytes, encoding: str | None) -> bytes:
    enc = (encoding or "").lower().strip()
    if not body or enc in ("", "identity"):
        return body
    try:
        if enc == "gzip":
            return gzip.decompress(body)
        if enc == "deflate":
            try:
                return zlib.decompress(body)
            except zlib.error:
                return zlib.decompress(body, -zlib.MAX_WBITS)
        if enc == "br":
            import brotli  # type: ignore[import-not-found]

            return brotli.decompress(body)
        if enc == "zstd":
            import zstandard  # type: ignore[import-not-found]

            return zstandard.ZstdDecompressor().decompress(body)
    except ImportError:
        print(f"warning: body is {enc}-compressed; pip install {'brotli' if enc == 'br' else 'zstandard'}", file=sys.stderr)
    except Exception as err:  # noqa: BLE001
        print(f"warning: could not decode {enc} body: {err}", file=sys.stderr)
    return body


# ---------------------------------------------------------------- tnetstrings
def _tn_parse(data: bytes, pos: int) -> tuple[Any, int]:
    colon = data.index(b":", pos)
    length = int(data[pos:colon])
    start = colon + 1
    end = start + length
    payload = data[start:end]
    tag = data[end : end + 1]
    nxt = end + 1
    if tag == b",":
        return payload, nxt
    if tag == b";":
        return payload.decode("utf-8", "surrogateescape"), nxt
    if tag == b"#":
        return int(payload), nxt
    if tag == b"^":
        return float(payload), nxt
    if tag == b"!":
        return payload == b"true", nxt
    if tag == b"~":
        return None, nxt
    if tag == b"]":
        out, p = [], 0
        while p < len(payload):
            item, p = _tn_parse(payload, p)
            out.append(item)
        return out, nxt
    if tag == b"}":
        d, p = {}, 0
        while p < len(payload):
            k, p = _tn_parse(payload, p)
            v, p = _tn_parse(payload, p)
            d[k.decode() if isinstance(k, bytes) else k] = v
        return d, nxt
    raise ValueError(f"unknown tnetstring tag {tag!r} at {end}")


def _s(v: Any) -> str:
    return v.decode("utf-8", "replace") if isinstance(v, (bytes, bytearray)) else ("" if v is None else str(v))


def _headers(raw: Any) -> list[tuple[str, str]]:
    out = []
    for item in raw or []:
        if isinstance(item, (list, tuple)) and len(item) == 2:
            out.append((_s(item[0]).lower(), _s(item[1])))
    return out


def read_flow(path: Path) -> Iterator[Exchange]:
    """mitmproxy native dump. Uses mitmproxy.io when installed, else a built-in reader."""
    try:
        from mitmproxy import http as mhttp, io as mio  # type: ignore[import-not-found]

        with path.open("rb") as fh:
            for flow in mio.FlowReader(fh).stream():
                if not isinstance(flow, mhttp.HTTPFlow) or flow.response is None:
                    continue
                r, s = flow.request, flow.response
                yield Exchange(
                    r.method, r.pretty_url, s.status_code,
                    [(k.lower(), v) for k, v in r.headers.items(multi=True)],
                    [(k.lower(), v) for k, v in s.headers.items(multi=True)],
                    r.get_content(strict=False) or b"", s.get_content(strict=False) or b"",
                )
        return
    except ImportError:
        pass
    data = path.read_bytes()
    pos = 0
    while pos < len(data):
        while pos < len(data) and data[pos : pos + 1] in (b"\n", b"\r", b" "):
            pos += 1
        if pos >= len(data):
            break
        state, pos = _tn_parse(data, pos)
        if not isinstance(state, dict) or state.get("type") not in ("http", b"http"):
            continue
        req, resp = state.get("request") or {}, state.get("response")
        if not resp:
            continue
        scheme, host, port = _s(req.get("scheme")) or "https", _s(req.get("host")), req.get("port")
        authority = _s(req.get("authority")) or (f"{host}:{port}" if port and port not in (80, 443) else host)
        url = f"{scheme}://{authority}{_s(req.get('path'))}"
        rq_h, rs_h = _headers(req.get("headers")), _headers(resp.get("headers"))
        rq_body = req.get("content") or b""
        rs_body = resp.get("content") or b""
        rq_enc = next((v for k, v in rq_h if k == "content-encoding"), None)
        rs_enc = next((v for k, v in rs_h if k == "content-encoding"), None)
        yield Exchange(_s(req.get("method")), url, int(resp.get("status_code") or 0), rq_h, rs_h,
                       _decode_body(rq_body, rq_enc), _decode_body(rs_body, rs_enc))


def read_har(path: Path) -> Iterator[Exchange]:
    import base64

    har = json.loads(path.read_text("utf-8"))
    for entry in har.get("log", {}).get("entries", []):
        rq, rs = entry.get("request", {}), entry.get("response", {})
        content = rs.get("content", {}) or {}
        text = content.get("text") or ""
        body = base64.b64decode(text) if content.get("encoding") == "base64" else text.encode("utf-8")
        post = (rq.get("postData") or {}).get("text") or ""
        yield Exchange(
            rq.get("method", ""), rq.get("url", ""), int(rs.get("status") or 0),
            [(h["name"].lower(), h["value"]) for h in rq.get("headers", [])],
            [(h["name"].lower(), h["value"]) for h in rs.get("headers", [])],
            post.encode("utf-8"), body,
        )


def read_any(path: Path) -> Iterator[Exchange]:
    head = path.read_bytes()[:64].lstrip()
    if head.startswith(b"{"):
        doc = json.loads(path.read_text("utf-8"))
        if "log" in doc and "entries" in doc.get("log", {}):
            yield from read_har(path)
        else:  # a raw response body saved by hand
            yield Exchange("GET", "file://raw/user/nodes?node_details=true", 200, [], [], b"", path.read_bytes())
        return
    yield from read_flow(path)


# ------------------------------------------------------------------- analysis
def _json(body: bytes) -> Any:
    try:
        return json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        return None


def find_cloud_login(exchanges: list[Exchange]) -> dict[str, str] | None:
    """RainMaker account the app logs in with (POST /v1/login2 user_name+password, HTTP 200)."""
    creds = None
    for ex in exchanges:
        if ex.method == "POST" and urlsplit(ex.url).path.endswith("/login2") and ex.status == 200:
            body = _json(ex.req_body)
            if isinstance(body, dict) and body.get("user_name") and body.get("password"):
                creds = {"username": body["user_name"], "password": body["password"],
                         "base_url": ex.url.rsplit("/v1/login2", 1)[0]}
    return creds


def analyse(exchanges: list[Exchange]) -> tuple[dict[str, Any], str | None]:
    nodes: dict[str, dict[str, Any]] = {}
    endpoints: dict[str, set[int]] = {}
    auth_endpoints: set[str] = set()
    auth_schemes: set[str] = set()
    token: str | None = None

    for ex in exchanges:
        parts = urlsplit(ex.url)
        key = f"{ex.method} {parts.netloc}{parts.path}"
        endpoints.setdefault(key, set()).add(ex.status)
        if any(h in parts.path.lower() for h in AUTH_HINTS):
            auth_endpoints.add(key)
        auth = ex.header("authorization")
        if auth:
            auth_schemes.add("Bearer" if auth.lower().startswith("bearer ") else "raw")
            if "execute-api" in parts.netloc or NODES_PATH in parts.path:
                token = auth.split(" ", 1)[1] if auth.lower().startswith("bearer ") else auth

        if ex.status != 200:
            continue
        body = _json(ex.resp_body)
        query = parse_qs(parts.query)
        if parts.path.endswith(NODES_PATH) and isinstance(body, dict):
            for nd in body.get("node_details") or []:
                nid = nd.get("id") or (nd.get("config") or {}).get("node_id")
                if not nid:
                    continue
                rec = nodes.setdefault(nid, {})
                if nd.get("config"):
                    rec["config"] = nd["config"]
                if nd.get("params"):
                    rec["params"] = nd["params"]
                if nd.get("status"):
                    rec["status"] = nd["status"]
            for nid in body.get("nodes") or []:
                if isinstance(nid, str):
                    nodes.setdefault(nid, {})
        elif parts.path.endswith(PARAMS_PATH) and ex.method == "GET" and isinstance(body, dict):
            nid = (query.get("node_id") or [None])[0]
            if nid:
                nodes.setdefault(nid, {})["params"] = body
        elif parts.path.endswith(PARAMS_PATH) and ex.method == "PUT":
            nid = (query.get("node_id") or [None])[0]
            sent = _json(ex.req_body)
            if nid and sent is not None:
                nodes.setdefault(nid, {}).setdefault("writes_seen", []).append(sent)

    out_nodes = []
    for nid, rec in nodes.items():
        cfg = rec.get("config") or {}
        params = rec.get("params") or {}
        meta = NodeMeta.from_config(cfg) if cfg else None
        lc = meta.local_control_values(params) if meta else {}
        node = {
            "node_id": nid,
            "info": cfg.get("info"),
            "config_version": cfg.get("config_version"),
            "devices": [
                {
                    "name": d.name, "type": d.type, "primary": d.primary,
                    "params": {p.name: p.as_dict() for p in d.params.values()},
                }
                for d in (meta.devices if meta else [])
            ],
            "services": [
                {"name": s.name, "type": s.type, "params": {p.name: p.as_dict() for p in s.params.values()}}
                for s in (meta.services if meta else [])
            ],
            "current_params": params,
            "local_control": {
                "service": lc.get("service"),
                "type": lc.get("type"),
                "pop": lc.get("pop"),
            } if lc else None,
            "connectivity": (rec.get("status") or {}).get("connectivity"),
            "writes_seen": rec.get("writes_seen", []),
            "config_raw": cfg,
        }
        out_nodes.append(node)

    result = {
        "nodes": out_nodes,
        "api": {
            "authorization_scheme": sorted(auth_schemes),
            "auth_endpoints": sorted(auth_endpoints),
            "endpoints": {k: sorted(v) for k, v in sorted(endpoints.items())},
        },
    }
    return result, token


def _mask(value: Any) -> str:
    if value is None:
        return "(없음)"
    s = str(value)
    return f"{'*' * max(0, len(s) - 2)}{s[-2:]} ({len(s)}자)" if len(s) > 2 else "**"


def _write_secret_file(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as fh:
        fh.write(text)
    os.chmod(path, 0o600)


def summary(result: dict[str, Any]) -> str:
    lines = []
    if not result["nodes"]:
        lines.append("노드를 찾지 못했어요. 앱에서 기기 목록 화면을 열어 /user/nodes?node_details=true 요청이 캡처됐는지 보세요.")
    for n in result["nodes"]:
        info = n.get("info") or {}
        lines.append(f"node_id: {n['node_id']}  ({info.get('name')} / model {info.get('model')} / fw {info.get('fw_version')})")
        for d in n["devices"]:
            lines.append(f"  device: {d['name']!r} type={d['type']} primary={d['primary']}")
            for name, p in d["params"].items():
                extra = []
                if "bounds" in p:
                    extra.append(f"bounds={p['bounds']}")
                if "valid_strs" in p:
                    extra.append(f"valid_strs={p['valid_strs']}")
                cur = (n["current_params"].get(d["name"]) or {}).get(name, "?")
                lines.append(f"    - {name!r}: {p['data_type']} {p.get('properties')} {' '.join(extra)} = {cur!r}")
        lc = n.get("local_control")
        if lc:
            lines.append(f"  local control: service={lc['service']!r} type={lc['type']} pop={_mask(lc['pop'])}")
        else:
            lines.append("  local control: 노드 설정에 esp.service.local_control 이 없어요 (로컬 제어 미지원 펌웨어일 수 있어요)")
    api = result["api"]
    lines.append(f"Authorization 형식: {api['authorization_scheme'] or '(못 봤어요)'}")
    if api["auth_endpoints"]:
        lines.append("인증 관련 요청 (토큰 갱신 흐름 확인용):")
        lines += [f"  {e}" for e in api["auth_endpoints"]]
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("capture", nargs="+", type=Path, help=".flow / .har / .json (여러 개 가능)")
    ap.add_argument("--out", type=Path, help="전체 결과 JSON (PoP 포함, 권한 600)")
    ap.add_argument("--pulsa-config", type=Path, help="pulsa_cli.py / HA 입력용 설정 JSON (권한 600)")
    ap.add_argument("--node", help="노드가 여러 개일 때 고를 node_id")
    ap.add_argument("--token-out", type=Path, help="마지막 Authorization 값 저장 (권한 600, 클라우드 폴백용)")
    ap.add_argument("--cloud-login-out", type=Path, help="앱이 쓰는 RainMaker 계정(user_name/password) 저장 (권한 600)")
    ap.add_argument("--print-json", action="store_true", help="결과 JSON을 stdout에 출력 (PoP는 가림)")
    args = ap.parse_args()

    exchanges: list[Exchange] = []
    for p in args.capture:
        exchanges.extend(read_any(p))
    result, token = analyse(exchanges)
    print(f"읽은 요청 {len(exchanges)}개", file=sys.stderr)
    print(summary(result))

    if args.print_json:
        masked = json.loads(json.dumps(result))
        for n in masked["nodes"]:
            if n.get("local_control") and n["local_control"].get("pop") is not None:
                n["local_control"]["pop"] = "***"
            for svc in n.get("current_params", {}).values():
                if isinstance(svc, dict) and "POP" in svc:
                    svc["POP"] = "***"
            n.pop("config_raw", None)
        print(json.dumps(masked, ensure_ascii=False, indent=2))
    if args.out:
        _write_secret_file(args.out, json.dumps(result, ensure_ascii=False, indent=2))
        print(f"저장: {args.out} (600)", file=sys.stderr)
    if args.pulsa_config:
        nodes = result["nodes"]
        if args.node:
            nodes = [n for n in nodes if n["node_id"] == args.node]
        if len(nodes) != 1:
            print(f"--pulsa-config: 노드가 {len(nodes)}개예요. --node 로 하나를 고르세요.", file=sys.stderr)
            return 2
        n = nodes[0]
        lc = n.get("local_control") or {}
        cfg = {
            "node_id": n["node_id"],
            "device_name": n["devices"][0]["name"] if len(n["devices"]) == 1 else None,
            "devices": [d["name"] for d in n["devices"]],
            "security_type": lc.get("type"),
            "pop": lc.get("pop"),
            "host": None,
            "port": 8080,
        }
        _write_secret_file(args.pulsa_config, json.dumps(cfg, ensure_ascii=False, indent=2))
        print(f"저장: {args.pulsa_config} (600)", file=sys.stderr)
    if args.token_out:
        if token:
            _write_secret_file(args.token_out, token)
            print(f"저장: {args.token_out} (600)", file=sys.stderr)
        else:
            print("Authorization 헤더를 찾지 못했어요", file=sys.stderr)
    if args.cloud_login_out:
        if creds := find_cloud_login(exchanges):
            _write_secret_file(args.cloud_login_out, json.dumps(creds))
            print(f"저장: {args.cloud_login_out} (600) - RainMaker 계정 {_mask(creds['username'])}", file=sys.stderr)
        else:
            print("RainMaker 로그인(/v1/login2)을 찾지 못했어요 - 앱에서 로그아웃 후 다시 로그인하며 캡처하세요", file=sys.stderr)
    return 0 if result["nodes"] else 1


if __name__ == "__main__":
    sys.exit(main())
