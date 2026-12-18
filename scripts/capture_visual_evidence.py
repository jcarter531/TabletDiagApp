#!/usr/bin/env python3
"""Capture actual APK rendering on the named, disposable Android emulator.

Only navigate the eight top-level pages and exercise local display filters.
Do not arm writes, grant permissions, invoke hardware tools, or simulate devices.
Keep failures visible in evidence.
"""
import argparse
import hashlib
import json
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.tabletdiag"
SERIAL = "emulator-5554"
DESTINATIONS = ("Dashboard", "Devices", "Tools", "Workspace", "Activity",
                "Health Center", "Reports", "Settings")
FILTER_GROUPS = {
    "Devices": ("All devices", "USB", "Bluetooth", "Ethernet", "Serial", "ADB/Fastboot"),
    "Tools": ("All Tools", "Diagnostic", "Flash / Firmware", "Communication", "Maintenance"),
}
FILTER_ROUNDTRIPS = {"Devices": ("All devices", "Bluetooth"),
                     "Tools": ("All Tools", "Diagnostic")}
BOUNDS = re.compile(r"^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$")


def png_dimensions(data):
    if (len(data) < 45 or data[:8] != b"\x89PNG\r\n\x1a\n" or
            data[8:16] != b"\x00\x00\x00\x0dIHDR"):
        raise ValueError("Not a valid PNG screenshot header")
    width, height = struct.unpack(">II", data[16:24])
    if not (width > 0 and height > 0 and b"IEND" in data[-12:]):
        raise ValueError("Invalid or incomplete screenshot")
    return width, height


def node_center(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if not match:
        return None
    x1, y1, x2, y2 = map(int, match.groups())
    if x2 <= x1 or y2 <= y1:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


def named_nodes(xml, name):
    root = ET.fromstring(xml)
    return [node for node in root.iter("node")
            if node.get("text") == name or node.get("content-desc") == name]


def immersive_hint_point(xml):
    """Recognize the exact Android full-screen tutorial, never a generic OK dialog."""
    root = ET.fromstring(xml)
    nodes = list(root.iter("node"))
    titles = [n for n in nodes if n.get("package") == "android"
              and n.get("resource-id") == "android:id/immersive_cling_title"
              and n.get("text") == "Viewing full screen"]
    buttons = [n for n in nodes if n.get("package") == "android"
               and n.get("resource-id") == "android:id/ok"
               and n.get("class") == "android.widget.Button"
               and n.get("text") == "Got it"
               and n.get("clickable") == "true" and n.get("enabled") == "true"]
    if len(titles) != 1 or len(buttons) != 1:
        return None
    return node_center(buttons[0])


def app_window_ready(xml):
    """An app can be resumed behind a system dialog. Require the active UI tree."""
    root = ET.fromstring(xml)
    windows = list(root.findall("node"))
    return (len(windows) == 1 and windows[0].get("package") == PACKAGE
            and any(n.get("package") == PACKAGE
                    and (n.get("text") or n.get("content-desc"))
                    and node_center(n) is not None for n in windows[0].iter("node")))


def sidebar_point(xml, name, width, height):
    if name not in DESTINATIONS:
        raise ValueError("Only top-level navigation is permitted")
    candidates = [p for node in named_nodes(xml, name)
                  if node.get("package") == PACKAGE
                  and (p := node_center(node)) is not None
                  and 0 < p[0] < width * 0.25 and 0 < p[1] < height]
    if len(set(candidates)) != 1:
        raise ValueError(f"Expected one visible sidebar destination {name!r}, found {candidates}")
    return candidates[0]


def clickable_named_point(root, name, width, height):
    """Resolve an app-owned, enabled click target, including a Compose text child."""
    parents = {child: parent for parent in root.iter("node") for child in parent.findall("node")}
    candidates = set()
    for node in root.iter("node"):
        if node.get("text") != name and node.get("content-desc") != name:
            continue
        while node is not None and node.get("package") == PACKAGE and node.get("enabled") == "true":
            if node.get("clickable") == "true":
                point = node_center(node)
                if point is not None and 0 < point[0] < width and 0 < point[1] < height:
                    candidates.add(point)
                break
            node = parents.get(node)
    if len(candidates) != 1:
        raise ValueError(f"Expected one enabled application click target for {name!r}")
    return candidates.pop()


def compact_button_point(xml, selected, width, height):
    if selected not in DESTINATIONS or not app_window_ready(xml):
        raise ValueError("Compact navigation requires the active application")
    point = clickable_named_point(ET.fromstring(xml), selected + " ▾", width, height)
    if point[1] >= height * .2:
        raise ValueError("Compact navigation button is outside the header")
    return point


def compact_menu_point(xml, name, width, height):
    if name not in DESTINATIONS or not app_window_ready(xml):
        raise ValueError("Only application workspace menu navigation is permitted")
    root = ET.fromstring(xml)
    parents = {child: parent for parent in root.iter("node") for child in parent.findall("node")}
    searches = [n for n in root.iter("node")
                if n.get("text") == "Navigation search" or n.get("content-desc") == "Navigation search"]
    if len(searches) != 1 or searches[0].get("package") != PACKAGE:
        raise ValueError("Workspace menu search field is not uniquely visible")
    container = searches[0]
    while container is not None and container.get("package") == PACKAGE:
        names = {n.get("text") for n in container.iter("node") if n.get("package") == PACKAGE}
        # At least two destination labels and the search label establish menu context.
        if len(names.intersection(DESTINATIONS)) >= 2:
            return clickable_named_point(container, name, width, height)
        container = parents.get(container)
    raise ValueError("Workspace menu is not visible")


def visible_compact_destinations(xml, width, height):
    """Measure visible, interactable menu items, not enum entries or body headings."""
    visible = []
    for name in DESTINATIONS:
        try:
            compact_menu_point(xml, name, width, height)
        except ValueError:
            continue
        visible.append(name)
    return visible


def content_heading(xml, name, width, height, wide=True):
    # Exclude the sidebar and header, including the top bar's Activity shortcut.
    return any(node.get("package") == PACKAGE and (p := node_center(node)) is not None
               and p[0] >= width * (0.22 if wide else 0)
               and p[1] >= height * (0.08 if wide else 0.18)
               for node in named_nodes(xml, name))


def filter_chip_states(xml, page, width, height):
    """Recognize the actual Compose checkable filter parents, never a hardware action.

    Build #356's real hierarchy exposes a non-clickable TextView child and an
    enabled checkable parent. The selected chip reports checked=true and may
    not be clickable. All labels in the known wide-screen group must be present.
    """
    if page not in FILTER_GROUPS or not app_window_ready(xml) or not content_heading(xml, page, width, height):
        raise ValueError("Expected active workspace filter context")
    root = ET.fromstring(xml)
    parents = {child: parent for parent in root.iter("node") for child in parent.findall("node")}
    result = {}
    for name in FILTER_GROUPS[page]:
        candidates = []
        for n in root.iter("node"):
            if n.get("text") != name or n.get("package") != PACKAGE:
                continue
            p = parents.get(n)
            if (p is None or p.get("package") != PACKAGE or p.get("enabled") != "true"
                    or p.get("checkable") != "true" or p.get("checked") not in ("true", "false")):
                continue
            point = node_center(p)
            if point is None or not (width * .22 <= point[0] < width and height * .08 <= point[1] < height):
                continue
            candidates.append((p.get("checked") == "true", p.get("clickable") == "true", point))
        if len(candidates) != 1:
            raise ValueError(f"Expected exactly one checkable {page} filter {name!r}")
        result[name] = candidates[0]
    if sum(state[0] for state in result.values()) != 1:
        raise ValueError("Filter group must have exactly one selected chip")
    return result


def filter_transition_point(xml, page, selected, destination, width, height):
    if page not in FILTER_ROUNDTRIPS or (selected, destination) not in (
            FILTER_ROUNDTRIPS[page], FILTER_ROUNDTRIPS[page][::-1]):
        raise ValueError("Only the approved local filter roundtrip is permitted")
    states = filter_chip_states(xml, page, width, height)
    if not states[selected][0] or states[destination][0] or not states[destination][1]:
        raise ValueError("Unexpected current filter or unavailable target chip")
    return states[destination][2]


def verify_filter_result(xml, page, selected, width, height):
    states = filter_chip_states(xml, page, width, height)
    if selected not in states or not states[selected][0]:
        raise RuntimeError("Requested filter was not selected")
    labels = {n.get("text") for n in ET.fromstring(xml).iter("node")
              if n.get("package") == PACKAGE and node_center(n) is not None}
    if page == "Devices":
        required, forbidden = {"Device inventory"}, set()
    elif selected == "Diagnostic":
        required, forbidden = {"Hardware Scanner", "USB Tools"}, {"File Explorer", "Firmware Manager"}
    else:
        required, forbidden = {"Hardware Scanner", "File Explorer", "Firmware Manager"}, set()
    if not required.issubset(labels) or forbidden.intersection(labels):
        raise RuntimeError("Selected filter did not produce the expected visible workspace content")


def foreground_is_app(activity_dump):
    return any(PACKAGE + "/" in line
               for line in activity_dump.splitlines()
               if "topResumedActivity" in line or "mResumedActivity" in line)


class Emulator:
    def __init__(self, adb, out):
        self.adb = adb
        self.out = out
        self.system_hint_dismissals = 0

    def run(self, *args, binary=False, timeout=45, check=True):
        result = subprocess.run([self.adb, "-s", SERIAL, *map(str, args)],
                                capture_output=True, timeout=timeout)
        if check and result.returncode:
            raise RuntimeError(f"ADB operation {args[0]} failed: "
                               + (result.stdout + result.stderr).decode(errors="replace"))
        return result.stdout if binary else result.stdout.decode(errors="replace")

    def foreground(self):
        info = self.run("shell", "dumpsys", "activity", "activities")
        if not foreground_is_app(info):
            raise RuntimeError("StudioBox is not the resumed activity")

    def xml(self):
        remote = "/sdcard/studiobox-visual-window.xml"
        self.run("shell", "rm", "-f", remote)
        self.run("shell", "uiautomator", "dump", remote, timeout=30)
        data = self.run("exec-out", "cat", remote, binary=True)
        ET.fromstring(data)
        return data

    def ready_window(self, attempts=8):
        """Wait for StudioBox's actual active tree; only dismiss the known tutorial."""
        tapped = False
        last_problem = "StudioBox window not available"
        for _ in range(attempts):
            self.foreground()
            try:
                xml = self.xml()
            except (RuntimeError, ET.ParseError, subprocess.TimeoutExpired) as exc:
                last_problem = str(exc)
                time.sleep(1)
                continue
            if app_window_ready(xml):
                return xml
            (self.out / "last-blocking-window.xml").write_bytes(xml)
            point = immersive_hint_point(xml)
            if point is not None and not tapped:
                index = self.system_hint_dismissals + 1
                (self.out / f"system-immersive-hint-{index}.xml").write_bytes(xml)
                png, (width, height) = self.screenshot()
                (self.out / f"system-immersive-hint-{index}.png").write_bytes(png)
                x, y = point
                if not (0 < x < width and 0 < y < height):
                    raise RuntimeError("Android full-screen tutorial button is outside display")
                self.run("shell", "input", "tap", x, y)
                self.system_hint_dismissals += 1
                tapped = True
                last_problem = "Android full-screen tutorial did not clear"
            else:
                last_problem = "Active UI is not StudioBox; unknown or persistent system window"
            time.sleep(1)
        raise RuntimeError(last_problem)

    def screenshot(self):
        data = self.run("exec-out", "screencap", "-p", binary=True)
        return data, png_dimensions(data)

    def restart(self):
        self.run("shell", "am", "force-stop", PACKAGE)
        launch = self.run("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
        if "Error:" in launch:
            raise RuntimeError(launch)
        time.sleep(5)
        self.foreground()

    def verify_display(self, width, height, font_scale):
        _, actual_size = self.screenshot()
        actual_scale = self.run("shell", "settings", "get", "system", "font_scale").strip()
        density = self.run("shell", "wm", "density")
        observed_density = re.findall(r"(?:Physical|Override) density:\s*(\d+)", density)
        if actual_size != (width, height) or float(actual_scale) != font_scale or not observed_density or observed_density[-1] != "240":
            raise RuntimeError("Emulator display does not match requested acceptance configuration")
        return {"width": width, "height": height, "font_scale": float(actual_scale), "density_dpi": 240}

    def navigate(self, name):
        xml = self.ready_window()
        _, (width, height) = self.screenshot()
        x, y = sidebar_point(xml, name, width, height)
        self.run("shell", "input", "tap", x, y)
        time.sleep(2)
        self.foreground()

    def navigate_compact(self, selected, destination, require_all=False):
        xml = self.ready_window()
        _, (width, height) = self.screenshot()
        x, y = compact_button_point(xml, selected, width, height)
        self.run("shell", "input", "tap", x, y)
        time.sleep(1)
        self.foreground()
        menu = self.xml()
        # Preserve the actual dropdown even when a selector fails.
        name = "compact-menu-from-" + selected.lower().replace(" ", "-")
        (self.out / (name + ".xml")).write_bytes(menu)
        png, size = self.screenshot()
        (self.out / (name + ".png")).write_bytes(png)
        if size != (width, height):
            raise RuntimeError("Display size changed while opening workspace menu")
        visible = visible_compact_destinations(menu, width, height)
        if require_all and set(visible) != set(DESTINATIONS):
            raise RuntimeError("Not all eight workspace destinations are visible in compact landscape")
        x, y = compact_menu_point(menu, destination, width, height)
        self.run("shell", "input", "tap", x, y)
        time.sleep(2)
        closed = self.ready_window()
        compact_button_point(closed, destination, width, height)
        if named_nodes(closed, "Navigation search"):
            raise RuntimeError("Compact workspace menu did not close after selection")
        return {"from": selected, "to": destination,
                "menu_png": name + ".png",
                "visible_destinations": visible,
                "menu_png_sha256": hashlib.sha256(png).hexdigest()}

    def exercise_filter(self, page, selected, destination):
        xml = self.ready_window()
        _, (width, height) = self.screenshot()
        x, y = filter_transition_point(xml, page, selected, destination, width, height)
        self.run("shell", "input", "tap", x, y)
        time.sleep(1)
        changed = self.ready_window()
        file = "filter-" + page.lower() + "-" + destination.lower().replace(" ", "-")
        (self.out / (file + ".xml")).write_bytes(changed)
        png, size = self.screenshot()
        (self.out / (file + ".png")).write_bytes(png)
        self.foreground()
        if size != (width, height):
            raise RuntimeError("Display changed during local filter verification")
        verify_filter_result(changed, page, destination, width, height)
        return {"page": page, "from": selected, "to": destination, "png": file + ".png",
                "png_sha256": hashlib.sha256(png).hexdigest(), "selection_and_content_verified": True}

    def capture(self, name, heading, wide=True):
        self.ready_window()
        png, (width, height) = self.screenshot()
        (self.out / (name + ".png")).write_bytes(png)
        xml = self.xml()
        (self.out / (name + ".xml")).write_bytes(xml)
        if not app_window_ready(xml):
            raise RuntimeError("StudioBox active UI changed during screenshot")
        self.foreground()
        return {"name": name, "width": width, "height": height,
                "landscape": width > height,
                "heading": heading,
                "heading_observed": content_heading(xml, heading, width, height, wide),
                "png_sha256": hashlib.sha256(png).hexdigest()}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--build-run", required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        raise ValueError("An exact source commit is required")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Emulator(args.adb, args.out)
    evidence = {"commit": args.commit, "build_run": args.build_run,
                "apk_sha256": hashlib.sha256(args.apk.read_bytes()).hexdigest(),
                "device": SERIAL, "screens": [], "compact_navigation": [], "display_configurations": [],
                "local_filter_transitions": [],
                "capture_errors": [], "status": "incomplete"}
    manifest = args.out / "visual-evidence.json"

    def save():
        evidence["system_hint_dismissals"] = device.system_hint_dismissals
        manifest.write_text(json.dumps(evidence, indent=2) + "\n")

    def capture(name, heading, wide=True, expected_size=(1920, 1200)):
        result = device.capture(name, heading, wide)
        evidence["screens"].append(result)
        save()
        if (result["width"], result["height"]) != expected_size:
            evidence["capture_errors"].append(f"Unexpected screenshot dimensions: {name}")
        if not result["landscape"] or not result["heading_observed"]:
            evidence["capture_errors"].append(f"Expected visible landscape heading not found: {name}")
        save()

    def verify_display(width, height, font_scale):
        evidence["display_configurations"].append(device.verify_display(width, height, font_scale))
        save()

    save()
    try:
        if device.run("shell", "getprop", "sys.boot_completed").strip() != "1":
            raise RuntimeError("Visual emulator is not booted")
        abi = device.run("shell", "getprop", "ro.product.cpu.abilist").strip()
        evidence["reported_abis"] = abi
        save()
        install = device.run("install", str(args.apk), timeout=120)
        if "Success" not in install:
            raise RuntimeError("Exact APK did not install: " + install)
        device.run("shell", "wm", "size", "1920x1200")
        device.run("shell", "wm", "density", "240")
        device.run("shell", "settings", "put", "system", "font_scale", "1.0")
        device.restart()
        verify_display(1920, 1200, 1.0)
        capture("01-dashboard", "Dashboard")
        for index, name in enumerate(DESTINATIONS[1:], 2):
            try:
                device.navigate(name)
                capture(f"{index:02d}-" + name.lower().replace(" ", "-"), name)
                if name in FILTER_ROUNDTRIPS:
                    initial, target = FILTER_ROUNDTRIPS[name]
                    for selected, destination in ((initial, target), (target, initial)):
                        evidence["local_filter_transitions"].append(
                            device.exercise_filter(name, selected, destination))
                        save()
            except Exception as exc:
                evidence["capture_errors"].append(f"{name}: {exc}")
                save()
        # A fresh process starts at Dashboard; do not depend on a visible sidebar
        # to switch to the constrained landscape acceptance case.
        device.run("shell", "wm", "size", "960x640")
        device.restart()
        verify_display(960, 640, 1.0)
        capture("09-dashboard-narrow-landscape", "Hardware and session overview", wide=False,
                expected_size=(960, 640))
        for selected, destination, file, heading in (
                ("Dashboard", "Devices", "11-narrow-devices", "Devices"),
                ("Devices", "Settings", "13-narrow-settings", "Settings"),
                ("Settings", "Dashboard", "12-narrow-dashboard-return", "Hardware and session overview")):
            try:
                result = device.navigate_compact(selected, destination, require_all=True)
                evidence["compact_navigation"].append(result)
                save()
                capture(file, heading, wide=False, expected_size=(960, 640))
                if destination == "Devices":
                    xml = (args.out / (file + ".xml")).read_bytes()
                    observed = content_heading(xml, "Observed inventory", 960, 640, wide=False)
                    evidence["narrow_devices_inventory_visible"] = observed
                    save()
                    if not observed:
                        raise RuntimeError("Observed inventory is not visible in compact Devices summary")
            except Exception as exc:
                evidence["capture_errors"].append(f"Compact {selected} to {destination}: {exc}")
                save()
                break
        device.run("shell", "wm", "size", "1920x1200")
        device.run("shell", "settings", "put", "system", "font_scale", "1.3")
        device.restart()
        verify_display(1920, 1200, 1.3)
        capture("10-dashboard-large-text", "Dashboard")
        if evidence["capture_errors"]:
            raise RuntimeError("One or more visual captures require review: "
                               + "; ".join(evidence["capture_errors"]))
        evidence["status"] = "captured"
    except Exception as exc:
        evidence["status"] = "failed"
        evidence["error"] = str(exc)
        raise
    finally:
        save()
        try:
            (args.out / "logcat.txt").write_text(device.run("logcat", "-d", "-t", "1500", check=False))
            (args.out / "activities.txt").write_text(device.run("shell", "dumpsys", "activity", "activities", check=False))
        except Exception as exc:
            (args.out / "diagnostics-error.txt").write_text(str(exc))


if __name__ == "__main__":
    main()
