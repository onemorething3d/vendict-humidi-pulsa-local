"""RainMaker node config model (what the ``config`` property / cloud returns).

Shape (ESP RainMaker node config):

    {"node_id": "...", "config_version": "...",
     "info": {"name": ..., "fw_version": ..., "type": ..., "model": ...},
     "devices": [{"name": "...", "type": "esp.device.*", "primary": "...",
                  "params": [{"name", "type", "data_type", "properties",
                              "ui_type", "bounds": {"min","max","step"},
                              "valid_strs": [...]}]}],
     "services": [{"name": "Local Control", "type": "esp.service.local_control",
                   "params": [{"name": "POP", "type": "esp.param.local_control_pop"},
                              {"name": "Type", "type": "esp.param.local_control_type"}]}]}

Nothing here assumes Pulsa-specific names; the integration looks params up by
the names it knows and uses whatever metadata the device reports.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

LOCAL_CONTROL_SERVICE = "esp.service.local_control"
LOCAL_CONTROL_POP = "esp.param.local_control_pop"
LOCAL_CONTROL_TYPE = "esp.param.local_control_type"


@dataclass(slots=True)
class ParamMeta:
    name: str
    type: str | None = None
    data_type: str | None = None  # bool | int | float | string | object | array
    properties: list[str] = field(default_factory=list)
    ui_type: str | None = None
    min: float | None = None
    max: float | None = None
    step: float | None = None
    valid_strs: list[str] | None = None

    @property
    def writable(self) -> bool:
        return not self.properties or "write" in self.properties

    @classmethod
    def from_dict(cls, d: dict[str, Any]) -> ParamMeta:
        bounds = d.get("bounds") or {}
        valid = d.get("valid_strs")
        return cls(
            name=str(d.get("name")),
            type=d.get("type"),
            data_type=d.get("data_type"),
            properties=list(d.get("properties") or []),
            ui_type=d.get("ui_type"),
            min=bounds.get("min"),
            max=bounds.get("max"),
            step=bounds.get("step"),
            valid_strs=[str(v) for v in valid] if isinstance(valid, list) else None,
        )

    def as_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"data_type": self.data_type, "type": self.type, "properties": self.properties}
        if self.ui_type:
            out["ui_type"] = self.ui_type
        if self.min is not None or self.max is not None or self.step is not None:
            out["bounds"] = {k: v for k, v in (("min", self.min), ("max", self.max), ("step", self.step)) if v is not None}
        if self.valid_strs is not None:
            out["valid_strs"] = self.valid_strs
        return out

    def coerce(self, value: Any) -> Any:
        """Convert a CLI/user value to the JSON type the device expects."""
        dt = (self.data_type or "").lower()
        if dt == "bool":
            if isinstance(value, bool):
                return value
            s = str(value).strip().lower()
            if s in ("1", "true", "on", "yes"):
                return True
            if s in ("0", "false", "off", "no"):
                return False
            raise ValueError(f"{self.name}: expected bool, got {value!r}")
        if dt == "int":
            v = int(float(value))
            self._check_bounds(v)
            return v
        if dt == "float":
            v = float(value)
            self._check_bounds(v)
            return v
        if dt == "string":
            s = str(value)
            if self.valid_strs and s not in self.valid_strs:
                raise ValueError(f"{self.name}: {s!r} not in {self.valid_strs}")
            return s
        # unknown / object: pass JSON-ish values through
        return value

    def _check_bounds(self, v: float) -> None:
        if self.min is not None and v < self.min or self.max is not None and v > self.max:
            raise ValueError(f"{self.name}: {v} outside [{self.min}, {self.max}]")


@dataclass(slots=True)
class DeviceMeta:
    name: str
    type: str | None
    primary: str | None
    params: dict[str, ParamMeta]

    @classmethod
    def from_dict(cls, d: dict[str, Any]) -> DeviceMeta:
        params = {p.name: p for p in (ParamMeta.from_dict(x) for x in d.get("params") or [])}
        return cls(name=str(d.get("name")), type=d.get("type"), primary=d.get("primary"), params=params)


@dataclass(slots=True)
class NodeMeta:
    node_id: str | None
    info: dict[str, Any]
    devices: list[DeviceMeta]
    services: list[DeviceMeta]
    raw: dict[str, Any]

    @classmethod
    def from_config(cls, config: dict[str, Any]) -> NodeMeta:
        return cls(
            node_id=config.get("node_id"),
            info=dict(config.get("info") or {}),
            devices=[DeviceMeta.from_dict(d) for d in config.get("devices") or []],
            services=[DeviceMeta.from_dict(d) for d in config.get("services") or []],
            raw=config,
        )

    def device(self, name: str | None = None) -> DeviceMeta:
        """Return the named device, or the only/first device when name is empty."""
        if name:
            for dev in self.devices:
                if dev.name == name:
                    return dev
            raise KeyError(f"device {name!r} not in node config (have: {[d.name for d in self.devices]})")
        if not self.devices:
            raise KeyError("node config has no devices")
        return self.devices[0]

    def local_control(self) -> tuple[str, str | None, str | None] | None:
        """(service name, POP param name, Type param name) if the node has local control."""
        for svc in self.services:
            if svc.type == LOCAL_CONTROL_SERVICE:
                pop = next((p.name for p in svc.params.values() if p.type == LOCAL_CONTROL_POP), None)
                typ = next((p.name for p in svc.params.values() if p.type == LOCAL_CONTROL_TYPE), None)
                return svc.name, pop, typ
        return None

    def local_control_values(self, params: dict[str, Any]) -> dict[str, Any]:
        """Read POP / security type out of a node's current params."""
        lc = self.local_control()
        if not lc:
            return {}
        svc, pop_name, type_name = lc
        values = params.get(svc) or {}
        out: dict[str, Any] = {"service": svc}
        if pop_name and pop_name in values:
            out["pop"] = values[pop_name]
        if type_name and type_name in values:
            out["type"] = values[type_name]
        return out
