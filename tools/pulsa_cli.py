#!/usr/bin/env python3
"""Standalone esp_local_ctrl CLI for the Vendict Pulsa (verify before Home Assistant).

Settings come from (later wins): --config pulsa.json (from extract_rainmaker.py),
environment VENDICT_POP, then command-line flags. The PoP is never printed.

    pulsa_cli.py discover
    pulsa_cli.py --config pulsa.json info
    pulsa_cli.py --config pulsa.json dump-props
    pulsa_cli.py --config pulsa.json meta
    pulsa_cli.py --config pulsa.json get [--param "Mist Level Left"]
    pulsa_cli.py --config pulsa.json set --param "Mist Level Left" --value 50
    pulsa_cli.py --config pulsa.json watch --interval 5
    pulsa_cli.py --config pulsa.json cloud-get --token-file captures/cloud.token
"""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import os
import sys
import time
from pathlib import Path
from typing import Any

# append, not insert: the integration dir has select.py/sensor.py etc. that would shadow stdlib
sys.path.append(str(Path(__file__).resolve().parents[1] / "custom_components" / "vendict_pulsa"))
from protocomm import (  # noqa: E402
    DEFAULT_PORT,
    MDNS_SERVICE_TYPE,
    LocalCtrlClient,
    NodeMeta,
    ProtocommError,
    RainMakerCloud,
)


# ------------------------------------------------------------------ discovery
async def discover(timeout: float) -> list[dict[str, Any]]:
    from zeroconf import ServiceStateChange
    from zeroconf.asyncio import AsyncServiceBrowser, AsyncServiceInfo, AsyncZeroconf

    found: dict[str, dict[str, Any]] = {}
    names: set[str] = set()

    def on_change(zeroconf, service_type, name, state_change):  # noqa: ANN001
        if state_change in (ServiceStateChange.Added, ServiceStateChange.Updated):
            names.add(name)

    azc = AsyncZeroconf()
    browser = AsyncServiceBrowser(azc.zeroconf, [MDNS_SERVICE_TYPE], handlers=[on_change])
    await asyncio.sleep(timeout)
    for name in sorted(names):
        info = AsyncServiceInfo(MDNS_SERVICE_TYPE, name)
        if await info.async_request(azc.zeroconf, 3000):
            txt = {k.decode(): (v.decode() if v is not None else None) for k, v in info.properties.items()}
            found[name] = {
                "name": name.removesuffix("." + MDNS_SERVICE_TYPE),
                "host": info.parsed_addresses()[0] if info.parsed_addresses() else None,
                "addresses": info.parsed_addresses(),
                "port": info.port,
                "server": info.server,
                "txt": txt,
            }
    await browser.async_cancel()
    await azc.async_close()
    return list(found.values())


# ---------------------------------------------------------------------- setup
def load_settings(args: argparse.Namespace) -> dict[str, Any]:
    s: dict[str, Any] = {"port": DEFAULT_PORT}
    if args.config:
        s.update({k: v for k, v in json.loads(Path(args.config).read_text()).items() if v is not None})
    if os.environ.get("VENDICT_POP"):
        s["pop"] = os.environ["VENDICT_POP"]
    for key in ("host", "port", "pop", "device", "node_id"):
        val = getattr(args, key, None)
        if val is not None:
            s["device_name" if key == "device" else key] = val
    if args.sec is not None and args.sec != "auto":
        s["security_type"] = int(args.sec)
    elif args.sec == "auto":
        s["security_type"] = None
    return s


async def resolve_host(s: dict[str, Any], timeout: float) -> None:
    if s.get("host"):
        return
    print(f"host 없음 → mDNS로 찾는 중 ({timeout:.0f}초)...", file=sys.stderr)
    devices = await discover(timeout)
    if s.get("node_id"):
        devices = [d for d in devices if d["txt"].get("node_id") == s["node_id"]]
    if len(devices) != 1:
        raise SystemExit(
            f"기기를 하나로 정하지 못했어요(찾은 수 {len(devices)}). --host 로 IP를 지정하세요."
        )
    s["host"], s["port"] = devices[0]["host"], devices[0]["port"]
    print(f"찾음: {devices[0]['name']} {s['host']}:{s['port']}", file=sys.stderr)


def make_client(s: dict[str, Any], timeout: float) -> LocalCtrlClient:
    return LocalCtrlClient(
        s["host"],
        int(s.get("port") or DEFAULT_PORT),
        security_type=s.get("security_type"),
        pop=s.get("pop"),
        sec2_username=s.get("sec2_username", "wifiprov"),
        timeout=timeout,
    )


def _pretty(value: bytes) -> str:
    try:
        return json.dumps(json.loads(value.decode()), ensure_ascii=False, indent=2)
    except (ValueError, UnicodeDecodeError):
        return repr(value)


def _redact(params: dict[str, Any]) -> dict[str, Any]:
    out = json.loads(json.dumps(params))
    for svc in out.values():
        if isinstance(svc, dict):
            for k in list(svc):
                if k.upper() == "POP":
                    svc[k] = "***"
    return out


async def pick_device(client: LocalCtrlClient, s: dict[str, Any]) -> tuple[NodeMeta, str]:
    meta = NodeMeta.from_config(await client.get_node_config())
    dev = meta.device(s.get("device_name"))
    return meta, dev.name


# ------------------------------------------------------------------- commands
async def cmd_info(client: LocalCtrlClient, s, args) -> None:
    await client.connect()
    v = client.version
    print(f"version endpoint: {v.raw}")
    print(f"→ ver={v.ver} sec_ver={v.sec_ver} sec_patch_ver={v.sec_patch_ver}")
    print(f"세션 연결 성공 (security {client._sec.sec_ver})")  # noqa: SLF001


async def cmd_dump_props(client: LocalCtrlClient, s, args) -> None:
    count = await client.get_property_count()
    print(f"get_prop_count = {count}")
    for p in await client.get_properties(list(range(count))):
        print(f"\n[{p.index}] name={p.name!r} type={p.type} flags={p.flags} ({'readonly' if p.readonly else 'rw'}) size={len(p.value)}")
        text = _pretty(p.value)
        if p.name == "params":
            try:
                text = json.dumps(_redact(json.loads(p.value)), ensure_ascii=False, indent=2)
            except ValueError:
                pass
        if p.name == "config" and not args.full:
            text = text[:1500] + ("\n... (--full 로 전부)" if len(text) > 1500 else "")
        print(text)


async def cmd_meta(client: LocalCtrlClient, s, args) -> None:
    meta = NodeMeta.from_config(await client.get_node_config())
    print(f"node_id={meta.node_id} info={meta.info}")
    for dev in meta.devices:
        print(f"\ndevice {dev.name!r} type={dev.type} primary={dev.primary}")
        for p in dev.params.values():
            print(f"  {p.name!r:24} {p.data_type:7} {','.join(p.properties):11} "
                  f"bounds={p.min},{p.max},{p.step} valid={p.valid_strs} type={p.type} ui={p.ui_type}")
    lc = meta.local_control()
    print(f"\nlocal control service: {lc}")


async def cmd_get(client: LocalCtrlClient, s, args) -> None:
    params = await client.get_params()
    if args.param:
        _, dev = await pick_device(client, s)
        print(json.dumps((params.get(dev) or {}).get(args.param), ensure_ascii=False))
    else:
        print(json.dumps(_redact(params), ensure_ascii=False, indent=2))


async def cmd_set(client: LocalCtrlClient, s, args) -> None:
    meta, dev = await pick_device(client, s)
    pm = meta.device(dev).params.get(args.param)
    if pm is None:
        raise SystemExit(f"{dev!r}에 {args.param!r} 파라미터가 없어요: {sorted(meta.device(dev).params)}")
    if not pm.writable:
        raise SystemExit(f"{args.param!r}는 읽기 전용이에요")
    value = json.loads(args.value) if args.json else pm.coerce(args.value)
    payload = {dev: {args.param: value}}
    print(f"set {json.dumps(payload, ensure_ascii=False)}")
    await client.set_params(payload)
    await asyncio.sleep(0.3)
    now = (await client.get_params()).get(dev, {}).get(args.param)
    print(f"확인: {args.param} = {now!r}")


async def cmd_watch(client: LocalCtrlClient, s, args) -> None:
    _, dev = await pick_device(client, s)
    last: dict[str, Any] = {}
    while True:
        t0 = time.monotonic()
        try:
            cur = (await client.get_params()).get(dev, {})
            changes = {k: v for k, v in cur.items() if last.get(k) != v}
            stamp = time.strftime("%H:%M:%S")
            print(f"{stamp} ({(time.monotonic() - t0) * 1000:.0f}ms, handshakes={client.handshakes}) "
                  f"{json.dumps(changes, ensure_ascii=False) if changes else '변화 없음'}")
            last = cur
        except ProtocommError as err:
            print(f"{time.strftime('%H:%M:%S')} 오류: {err}")
        await asyncio.sleep(args.interval)


async def cmd_cloud(s, args) -> None:
    token = Path(args.token_file).read_text().strip()
    cloud = RainMakerCloud(token, auth_prefix=args.auth_prefix)
    try:
        if args.command == "cloud-get":
            nodes = await cloud.list_nodes()
            for n in nodes:
                print(n.get("id"), json.dumps(_redact(n.get("params") or {}), ensure_ascii=False, indent=2))
        else:
            node = s.get("node_id") or args.node_id
            meta = NodeMeta.from_config(await cloud.get_node_config(node))
            dev = meta.device(s.get("device_name")).name
            pm = meta.device(dev).params[args.param]
            await cloud.set_params(node, {dev: {args.param: pm.coerce(args.value)}})
            print("ok")
    finally:
        await cloud.close()


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", help="extract_rainmaker.py --pulsa-config 로 만든 JSON")
    ap.add_argument("--host", help="기기 IP (없으면 mDNS)")
    ap.add_argument("--port", type=int, help=f"기본 {DEFAULT_PORT}")
    ap.add_argument("--sec", choices=("auto", "0", "1", "2"), help="security 타입 (기본: 설정값, 없으면 기기 보고값)")
    ap.add_argument("--pop", help="PoP (권장: VENDICT_POP 환경변수나 --config)")
    ap.add_argument("--device", help="RainMaker 기기 이름 (기본: 노드의 첫 기기)")
    ap.add_argument("--node-id", dest="node_id", help="mDNS에서 이 node_id만 고름")
    ap.add_argument("--timeout", type=float, default=5.0, help="요청 타임아웃(초)")
    ap.add_argument("-v", "--verbose", action="store_true", help="디버그 로그")
    sub = ap.add_subparsers(dest="command", required=True)
    d = sub.add_parser("discover", help="mDNS _esp_local_ctrl._tcp 찾기")
    d.add_argument("--wait", type=float, default=5.0)
    sub.add_parser("info", help="version 엔드포인트 + 핸드셰이크만")
    dp = sub.add_parser("dump-props", help="프로퍼티 개수·이름·flags·원본 값")
    dp.add_argument("--full", action="store_true")
    sub.add_parser("meta", help="노드 config의 파라미터 메타 표")
    g = sub.add_parser("get", help="params 읽기")
    g.add_argument("--param")
    st = sub.add_parser("set", help="파라미터 하나 쓰기")
    st.add_argument("--param", required=True)
    st.add_argument("--value", required=True)
    st.add_argument("--json", action="store_true", help="--value를 JSON으로 그대로 보냄 (타입 변환 안 함)")
    w = sub.add_parser("watch", help="주기적으로 읽어 바뀐 값만 출력")
    w.add_argument("--interval", type=float, default=5.0)
    for name in ("cloud-get", "cloud-set"):
        c = sub.add_parser(name, help="클라우드 API로 확인 (폴백 시험용)")
        c.add_argument("--token-file", required=True)
        c.add_argument("--auth-prefix", default="", help='"Bearer " 등')
        if name == "cloud-set":
            c.add_argument("--param", required=True)
            c.add_argument("--value", required=True)
    return ap


async def amain(args: argparse.Namespace) -> int:
    if args.command == "discover":
        devices = await discover(args.wait)
        if not devices:
            print("못 찾았어요. 같은 VLAN인지, mDNS 중계가 켜져 있는지 확인하세요 (맥은 VLAN 10, 가습기는 VLAN 20).")
        for dev in devices:
            print(json.dumps(dev, ensure_ascii=False))
        return 0 if devices else 1
    s = load_settings(args)
    if args.command in ("cloud-get", "cloud-set"):
        await cmd_cloud(s, args)
        return 0
    await resolve_host(s, 5.0)
    client = make_client(s, args.timeout)
    try:
        handler = {
            "info": cmd_info, "dump-props": cmd_dump_props, "meta": cmd_meta,
            "get": cmd_get, "set": cmd_set, "watch": cmd_watch,
        }[args.command]
        await handler(client, s, args)
    except ProtocommError as err:
        print(f"실패: {err.__class__.__name__}: {err}", file=sys.stderr)
        return 2
    except (ValueError, KeyError) as err:
        print(f"값 오류: {err}", file=sys.stderr)
        return 2
    finally:
        await client.close()
    return 0


def main() -> int:
    args = build_parser().parse_args()
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.WARNING, format="%(levelname)s %(name)s: %(message)s")
    try:
        return asyncio.run(amain(args))
    except KeyboardInterrupt:
        return 130


if __name__ == "__main__":
    sys.exit(main())
