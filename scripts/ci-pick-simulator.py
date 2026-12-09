#!/usr/bin/env python3
"""The UDID of an available simulator: SIM_DEVICE on runtime SIM_RUNTIME when set, else the newest iOS's first iPhone."""
import json
import os
import subprocess

devices = json.loads(subprocess.check_output(["xcrun", "simctl", "list", "devices", "available", "-j"]))["devices"]
runtime = os.environ.get("SIM_RUNTIME")
if runtime:
    # The exact key: a device-specific runtime of the same iOS can sit beside it.
    print(next(d["udid"] for d in devices.get(runtime, []) if d["name"] == os.environ["SIM_DEVICE"]))
else:
    ios = sorted((key for key in devices if "iOS" in key), reverse=True)
    print(next(d["udid"] for key in ios for d in devices[key] if d["name"].startswith("iPhone")))
