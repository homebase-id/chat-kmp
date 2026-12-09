#!/usr/bin/env bash
# The iOS simulator suites, for build-check and the oldest-iOS nightly. SIM_RUNTIME and SIM_DEVICE name the simulator;
# without them the Kotlin plugin takes the first one listed, whatever its iOS.
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -n "${SIM_RUNTIME:-}" ]; then
  udid=$(python3 scripts/ci-pick-simulator.py)
  # The plugin's standalone spawn boots the device itself: one left booted by another job would refuse it.
  xcrun simctl shutdown "$udid" 2>/dev/null || true
  export IOS_SIMULATOR_UDID=$udid
fi
./gradlew --continue :homebase-api:iosSimulatorArm64Test :homebase-notifshared:iosSimulatorArm64Test
