#!/usr/bin/env python3
"""The UDID of an available simulator: SIM_DEVICE on runtime SIM_RUNTIME when set, else the newest iOS's first iPhone."""
import json
import os
import subprocess
import sys

devices = json.loads(subprocess.check_output(["xcrun", "simctl", "list", "devices", "available", "-j"]))["devices"]
runtime = os.environ.get("SIM_RUNTIME")
if runtime:
    # The exact key: a device-specific runtime of the same iOS can sit beside it.
    name = os.environ["SIM_DEVICE"]
    udid = next((d["udid"] for d in devices.get(runtime, []) if d["name"] == name), None)
    wanted = f"{name} on {runtime}"
else:
    ios = sorted((key for key in devices if "iOS" in key), reverse=True)
    udid = next((d["udid"] for key in ios for d in devices[key] if d["name"].startswith("iPhone")), None)
    wanted = "an iPhone"
if udid is None:
    sys.exit(f"No simulator {wanted}. Runtimes: {', '.join(sorted(devices))}")
print(udid)
