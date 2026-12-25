"""tools/extract_rainmaker.py against a real-mitmproxy .flow fixture and a HAR."""

from __future__ import annotations

import base64
import gzip
import json
from pathlib import Path

import extract_rainmaker as ex
from pulsa_fixture import FIXTURE_CONFIG, FIXTURE_PARAMS

FIX = Path(__file__).parent / "fixtures" / "sample.flow"
API = "https://f51xcgb0l4.execute-api.ap-northeast-2.amazonaws.com/prod/v1"


def _check(result, token):
    assert token == "FAKE.TOKEN.VALUE"
    (node,) = result["nodes"]
    assert node["node_id"] == "FAKE0000NODE"
    assert node["local_control"] == {"service": "Local Control", "type": 1, "pop": "test-pop-0000"}
    dev = node["devices"][0]
    assert dev["name"] == "Humidifier"
    assert dev["params"]["Mist Channel"]["valid_strs"] == ["Both", "Left", "Right", "Alternate"]
    assert dev["params"]["Mist Level Left"]["bounds"] == {"min": 10, "max": 100, "step": 5}
    assert result["api"]["authorization_scheme"] == ["raw"]


def test_flow_fixture_builtin_reader():
    exchanges = list(ex.read_any(FIX))
    assert len(exchanges) == 3
    result, token = ex.analyse(exchanges)
    _check(result, token)
    assert any("auth/login" in e for e in result["api"]["auth_endpoints"])
    assert result["nodes"][0]["writes_seen"] == [{"Humidifier": {"Power": True}}]


def test_har(tmp_path):
    params = dict(FIXTURE_PARAMS)
    params["Local Control"] = {"POP": "test-pop-0000", "Type": 1}
    body = json.dumps({"node_details": [{"id": "FAKE0000NODE", "config": FIXTURE_CONFIG, "params": params}]})
    har = {"log": {"entries": [{
        "request": {"method": "GET", "url": f"{API}/user/nodes?node_details=true",
                    "headers": [{"name": "Authorization", "value": "FAKE.TOKEN.VALUE"}]},
        "response": {"status": 200, "headers": [],
                     "content": {"encoding": "base64", "text": base64.b64encode(body.encode()).decode()}},
    }]}}
    p = tmp_path / "c.har"
    p.write_text(json.dumps(har))
    _check(*ex.analyse(list(ex.read_any(p))))


def test_tnetstring_types():
    data = b"5:hello,3:abc;2:42#4:true!0:~12:1:a,1:b;1:1#]"
    out, pos = ex._tn_parse(data, 0)
    assert out == b"hello"
    assert ex._decode_body(gzip.compress(b"x"), "gzip") == b"x"
