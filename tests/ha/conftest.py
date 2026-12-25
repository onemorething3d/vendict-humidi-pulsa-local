"""HA test fixtures: a real fake device on 127.0.0.1 (sockets enabled per test)."""

from __future__ import annotations

import pytest
from aiohttp.test_utils import TestServer

from fake_device import FakeDevice


@pytest.fixture(autouse=True)
def auto_enable_custom_integrations(enable_custom_integrations):
    yield


@pytest.fixture
async def fake_pulsa(socket_enabled):
    servers: list[TestServer] = []

    async def start(**kwargs) -> tuple[FakeDevice, int]:
        dev = FakeDevice(**{"sec_ver": 1, "pop": "abcd1234", **kwargs})
        server = TestServer(dev.app(), host="127.0.0.1")
        await server.start_server()
        servers.append(server)
        return dev, server.port

    yield start
    for s in servers:
        await s.close()
