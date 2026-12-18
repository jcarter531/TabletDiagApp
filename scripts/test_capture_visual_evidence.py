import struct
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import Mock, patch
import zlib

from capture_visual_evidence import (
    Emulator, app_window_ready, content_heading, foreground_is_app, immersive_hint_point,
    node_center, png_dimensions, sidebar_point, compact_button_point, compact_menu_point,
    clickable_named_point, filter_chip_states, filter_transition_point, verify_filter_result,
    FILTER_GROUPS, visible_compact_destinations, DESTINATIONS
)
import xml.etree.ElementTree as ET


def node(text, bounds, package="com.tabletdiag", desc=""):
    return f'<node text="{text}" bounds="{bounds}" package="{package}" content-desc="{desc}"/>'


def hierarchy(*nodes):
    return "<hierarchy>" + "".join(nodes) + "</hierarchy>"


def chunk(kind, data):
    return (struct.pack(">I", len(data)) + kind + data +
            struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff))


def png(width, height):
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IEND", b"")



def immersive_window():
    # Resource IDs and bounds observed in Build #353's real Android UI hierarchy.
    return b"""<hierarchy><node package="android" bounds="[0,0][1920,1200]">
    <node package="android" resource-id="android:id/immersive_cling_title"
          text="Viewing full screen" bounds="[675,78][1245,187]"/>
    <node package="android" resource-id="android:id/ok" class="android.widget.Button"
          text="Got it" clickable="true" enabled="true" bounds="[1053,266][1185,338]"/>
    </node></hierarchy>"""


def app_window():
    return hierarchy('<node package="com.tabletdiag" bounds="[0,0][1920,1200]">'
                     + node("Dashboard", "[20,100][220,150]") + "</node>").encode()


def enabled_label(label, bounds, package="com.tabletdiag", enabled=True):
    return (f'<node package="{package}" enabled="{str(enabled).lower()}" clickable="true" bounds="{bounds}">'
            f'<node package="{package}" text="{label}" enabled="true" clickable="false" bounds="{bounds}"/>'
            '</node>')


def compact_window(selected="Dashboard"):
    return hierarchy('<node package="com.tabletdiag" bounds="[0,0][960,640]">'
                     + enabled_label(selected + " ▾", "[18,8][230,90]")
                     + node("Hardware and session overview", "[40,200][400,250]")
                     + "</node>").encode()


def compact_menu():
    return hierarchy('<node package="com.tabletdiag" bounds="[0,0][960,640]">'
                     + '<node package="com.tabletdiag" bounds="[20,80][460,500]">'
                     + node("Navigation search", "[30,90][250,130]")
                     + enabled_label("Dashboard", "[30,160][420,232]")
                     + enabled_label("Devices", "[30,232][420,304]")
                     + '</node></node>').encode()

def full_compact_menu():
    rows = []
    for index, label in enumerate(DESTINATIONS):
        col, row = index % 2, index // 2
        x, y = 30 + col * 290, 160 + row * 72
        rows.append(enabled_label(label, f"[{x},{y}][{x+280},{y+72}]"))
    return hierarchy('<node package="com.tabletdiag" bounds="[0,0][960,640]">'
                     + '<node package="com.tabletdiag" bounds="[20,80][620,500]">'
                     + node("Navigation search", "[30,90][250,130]")
                     + ''.join(rows) + '</node></node>').encode()


def filter_window(page, selected, titles=None):
    # Compose FilterChip hierarchy and selected/non-clickable behavior observed in Build #356.
    nodes = [node(page, "[427,300][650,355]")]
    for index, label in enumerate(FILTER_GROUPS[page]):
        x = 427 + index * 220
        checked = str(label == selected).lower()
        clickable = str(label != selected).lower()
        bounds = f"[{x},498][{x+200},570]"
        nodes.append(f'<node package="com.tabletdiag" enabled="true" checkable="true" '
                     f'checked="{checked}" clickable="{clickable}" bounds="{bounds}">'
                     + node(label, bounds) + '</node>')
    if titles is None:
        titles = ("Device inventory",) if page == "Devices" else (
            ("Hardware Scanner", "USB Tools") if selected == "Diagnostic" else
            ("Hardware Scanner", "File Explorer", "Firmware Manager"))
    nodes.extend(node(title, f"[427,{600+i*80}][1000,{655+i*80}]") for i, title in enumerate(titles))
    return hierarchy('<node package="com.tabletdiag" bounds="[0,0][1920,1200]">'
                     + ''.join(nodes) + '</node>').encode()


class VisualEvidenceTests(unittest.TestCase):
    def test_png_header_dimensions(self):
        self.assertEqual((1920, 1200), png_dimensions(png(1920, 1200)))

    def test_png_rejects_nonimage_and_truncation(self):
        with self.assertRaises(ValueError):
            png_dimensions(b"not a screenshot")
        with self.assertRaises(ValueError):
            png_dimensions(png(100, 100)[:-5])

    def test_png_rejects_zero_dimension(self):
        with self.assertRaises(ValueError):
            png_dimensions(png(0, 100))

    def test_node_bounds_center_and_malformed(self):
        self.assertEqual((20, 30), node_center(ET.fromstring(node("Tools", "[10,20][30,40]"))))
        self.assertIsNone(node_center(ET.fromstring(node("Tools", "[30,40][10,20]"))))
        self.assertIsNone(node_center(ET.fromstring(node("Tools", "bad"))))

    def test_sidebar_navigation_excludes_duplicate_content_heading(self):
        xml = hierarchy(node("Tools", "[10,100][100,150]"),
                        node("Tools", "[400,200][600,260]"))
        self.assertEqual((55, 125), sidebar_point(xml, "Tools", 1000, 700))

    def test_sidebar_navigation_rejects_hardware_actions(self):
        with self.assertRaises(ValueError):
            sidebar_point(hierarchy(node("Arm USB target", "[10,100][100,150]")),
                          "Arm USB target", 1000, 700)

    def test_sidebar_navigation_rejects_ambiguous_or_foreign_nodes(self):
        with self.assertRaises(ValueError):
            sidebar_point(hierarchy(node("Devices", "[10,100][100,150]"),
                                    node("Devices", "[10,200][100,250]")),
                          "Devices", 1000, 700)
        with self.assertRaises(ValueError):
            sidebar_point(hierarchy(node("Devices", "[10,100][100,150]", "other.app")),
                          "Devices", 1000, 700)

    def test_content_heading_requires_app_content_not_sidebar_or_header(self):
        xml = hierarchy(node("Activity", "[5,150][100,190]"),
                        node("Activity", "[800,0][900,40]"))
        self.assertFalse(content_heading(xml, "Activity", 1000, 700))
        self.assertTrue(content_heading(hierarchy(node("Activity", "[300,200][500,240]")),
                                        "Activity", 1000, 700))

    def test_narrow_heading_matches_body_not_navigation_chip(self):
        xml = hierarchy(node("Dashboard", "[5,100][100,130]"))
        self.assertFalse(content_heading(xml, "Hardware and session overview", 960, 640, False))
        xml = hierarchy(node("Hardware and session overview", "[40,280][400,320]"))
        self.assertTrue(content_heading(xml, "Hardware and session overview", 960, 640, False))

    def test_compact_button_requires_current_workspace_and_header(self):
        self.assertEqual((124, 49), compact_button_point(compact_window(), "Dashboard", 960, 640))
        for xml in (compact_window("Devices"),
                    compact_window().replace(b"[18,8][230,90]", b"[18,260][230,340]")):
            with self.assertRaises(ValueError):
                compact_button_point(xml, "Dashboard", 960, 640)

    def test_compact_menu_selects_only_enabled_workspace_items(self):
        self.assertEqual((225, 268), compact_menu_point(compact_menu(), "Devices", 960, 640))
        for name in ("Arm USB target", "Bluetooth", "Settings"):
            with self.assertRaises(ValueError):
                compact_menu_point(compact_menu(), name, 960, 640)

    def test_compact_menu_rejects_missing_context_and_foreign_window(self):
        for xml in (compact_window(), compact_menu().replace(b"Navigation search", b"Other search"),
                    compact_menu().replace(b"com.tabletdiag", b"android")):
            with self.assertRaises(ValueError):
                compact_menu_point(xml, "Devices", 960, 640)

    def test_click_target_rejects_disabled_or_ambiguous_items(self):
        for xml in (hierarchy(enabled_label("Devices", "[10,10][90,90]", enabled=False)),
                    hierarchy(enabled_label("Devices", "[10,10][90,90]"),
                              enabled_label("Devices", "[10,100][90,150]"))):
            with self.assertRaises(ValueError):
                clickable_named_point(ET.fromstring(xml), "Devices", 960, 640)

    def test_compact_navigation_requires_new_selection_and_closed_menu(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.ready_window = Mock(side_effect=[compact_window(), compact_window("Devices")])
            device.xml = Mock(return_value=compact_menu())
            device.screenshot = Mock(return_value=(png(960, 640), (960, 640)))
            device.foreground = Mock()
            device.run = Mock()
            with patch("capture_visual_evidence.time.sleep"):
                result = device.navigate_compact("Dashboard", "Devices")
            self.assertEqual("Devices", result["to"])
            self.assertEqual([("shell", "input", "tap", 124, 49),
                              ("shell", "input", "tap", 225, 268)],
                             [call.args for call in device.run.call_args_list])
            self.assertTrue((Path(temp) / "compact-menu-from-dashboard.png").is_file())

    def test_compact_navigation_does_not_tap_unknown_menu(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.ready_window = Mock(return_value=compact_window())
            device.xml = Mock(return_value=immersive_window())
            device.screenshot = Mock(return_value=(png(960, 640), (960, 640)))
            device.foreground = Mock()
            device.run = Mock()
            with patch("capture_visual_evidence.time.sleep"):
                with self.assertRaises(ValueError):
                    device.navigate_compact("Dashboard", "Devices")
            device.run.assert_called_once_with("shell", "input", "tap", 124, 49)

    def test_compact_visible_destinations_distinguish_full_menu_from_clipped_menu(self):
        self.assertEqual(list(DESTINATIONS), visible_compact_destinations(full_compact_menu(), 960, 640))
        self.assertEqual(["Dashboard", "Devices"], visible_compact_destinations(compact_menu(), 960, 640))
        self.assertEqual((460, 412), compact_menu_point(full_compact_menu(), "Settings", 960, 640))

    def test_compact_acceptance_requires_all_items_before_tapping_late_destination(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.ready_window = Mock(return_value=compact_window())
            device.xml = Mock(return_value=compact_menu())
            device.screenshot = Mock(return_value=(png(960, 640), (960, 640)))
            device.foreground = Mock()
            device.run = Mock()
            with patch("capture_visual_evidence.time.sleep"):
                with self.assertRaises(RuntimeError):
                    device.navigate_compact("Dashboard", "Devices", require_all=True)
            device.run.assert_called_once_with("shell", "input", "tap", 124, 49)

    def test_display_verification_requires_exact_size_font_and_density(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.screenshot = Mock(return_value=(png(960, 640), (960, 640)))
            device.run = Mock(side_effect=["1.0\n", "Physical density: 320\nOverride density: 240\n"])
            self.assertEqual({"width": 960, "height": 640, "font_scale": 1.0, "density_dpi": 240},
                             device.verify_display(960, 640, 1.0))
            for scale, density, size in (
                    ("1.3", "Override density: 240", (960, 640)),
                    ("1.0", "Physical density: 320", (960, 640)),
                    ("1.0", "Override density: 240", (1920, 1200))):
                device.screenshot = Mock(return_value=(png(*size), size))
                device.run = Mock(side_effect=[scale, density])
                with self.assertRaises(RuntimeError):
                    device.verify_display(960, 640, 1.0)

    def test_filter_transitions_resolve_only_checkable_local_chips(self):
        for page, selected, destination in (("Devices", "All devices", "Bluetooth"),
                                             ("Tools", "All Tools", "Diagnostic")):
            xml = filter_window(page, selected)
            states = filter_chip_states(xml, page, 1920, 1200)
            self.assertTrue(states[selected][0])
            self.assertFalse(states[selected][1])
            self.assertEqual(states[destination][2],
                             filter_transition_point(xml, page, selected, destination, 1920, 1200))
            with self.assertRaises(ValueError):
                filter_transition_point(xml, page, selected, "Open BLE scan", 1920, 1200)

    def test_filter_rejects_missing_duplicate_and_ambiguous_selection(self):
        xml = filter_window("Devices", "All devices")
        for altered in (xml.replace(b'checkable="true"', b'checkable="false"'),
                        xml.replace(b'text="USB"', b'text="Bluetooth"'),
                        xml.replace(b'checked="false"', b'checked="true"'),
                        xml.replace(b'package="com.tabletdiag"', b'package="android"')):
            with self.assertRaises(ValueError):
                filter_chip_states(altered, "Devices", 1920, 1200)

    def test_filter_result_requires_changed_selection_and_filtered_content(self):
        verify_filter_result(filter_window("Tools", "Diagnostic"), "Tools", "Diagnostic", 1920, 1200)
        for xml in (filter_window("Tools", "All Tools"),
                    filter_window("Tools", "Diagnostic", ("Hardware Scanner",)),
                    filter_window("Tools", "Diagnostic", ("Hardware Scanner", "USB Tools", "File Explorer"))):
            with self.assertRaises(RuntimeError):
                verify_filter_result(xml, "Tools", "Diagnostic", 1920, 1200)

    def test_filter_roundtrip_records_actual_selection_and_never_invokes_hardware(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.ready_window = Mock(side_effect=[filter_window("Devices", "All devices"),
                                                   filter_window("Devices", "Bluetooth")])
            device.screenshot = Mock(return_value=(png(1920, 1200), (1920, 1200)))
            device.foreground = Mock()
            device.run = Mock()
            with patch("capture_visual_evidence.time.sleep"):
                result = device.exercise_filter("Devices", "All devices", "Bluetooth")
            self.assertTrue(result["selection_and_content_verified"])
            self.assertEqual("Bluetooth", result["to"])
            device.run.assert_called_once_with("shell", "input", "tap", 967, 534)
            self.assertTrue((Path(temp) / "filter-devices-bluetooth.png").is_file())

    def test_filter_does_not_tap_if_active_selection_is_unexpected(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.ready_window = Mock(return_value=filter_window("Devices", "USB"))
            device.screenshot = Mock(return_value=(png(1920, 1200), (1920, 1200)))
            device.run = Mock()
            with self.assertRaises(ValueError):
                device.exercise_filter("Devices", "All devices", "Bluetooth")
            device.run.assert_not_called()

    def test_foreground_requires_resumed_app_not_activity_history(self):
        self.assertTrue(foreground_is_app("topResumedActivity=ActivityRecord{ com.tabletdiag/.MainActivity }"))
        self.assertFalse(foreground_is_app("ActivityRecord{ com.tabletdiag/.MainActivity }\n"
                                           "topResumedActivity=ActivityRecord{ other.app/.MainActivity }"))


    def test_fullscreen_tutorial_matches_observed_android_button(self):
        self.assertEqual((1119, 302), immersive_hint_point(immersive_window()))

    def test_generic_ok_and_permission_dialog_are_not_dismissed(self):
        for altered in (
            immersive_window().replace(b"immersive_cling_title", b"permission_message"),
            immersive_window().replace(b"Viewing full screen", b"Allow Bluetooth?"),
            immersive_window().replace(b'package="android"', b'package="com.tabletdiag"'),
            immersive_window().replace(b'clickable="true"', b'clickable="false"'),
            immersive_window().replace(b'android:id/ok', b'android:id/permission_allow_button'),
        ):
            self.assertIsNone(immersive_hint_point(altered))

    def test_ambiguous_tutorial_button_is_rejected(self):
        xml = immersive_window().replace(
            b"</node></hierarchy>",
            b'<node package="android" resource-id="android:id/ok" class="android.widget.Button" '
            b'text="Got it" clickable="true" enabled="true" bounds="[10,10][30,30]"/></node></hierarchy>')
        self.assertIsNone(immersive_hint_point(xml))

    def test_ready_requires_active_studiobox_root_not_resumed_behind_hint(self):
        self.assertTrue(app_window_ready(app_window()))
        self.assertFalse(app_window_ready(immersive_window()))
        self.assertFalse(app_window_ready(hierarchy(node("", "[0,0][100,100]"))))
        self.assertFalse(app_window_ready(
            hierarchy('<node package="android">' + node("Dashboard", "[0,0][100,100]") + "</node>")))

    def test_ready_window_taps_only_verified_hint_then_returns_app_tree(self):
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.foreground = Mock()
            device.xml = Mock(side_effect=[immersive_window(), app_window()])
            device.screenshot = Mock(return_value=(png(1920, 1200), (1920, 1200)))
            device.run = Mock()
            with patch("capture_visual_evidence.time.sleep"):
                self.assertEqual(app_window(), device.ready_window(attempts=2))
            device.run.assert_called_once_with("shell", "input", "tap", 1119, 302)
            self.assertEqual(1, device.system_hint_dismissals)
            self.assertTrue((Path(temp) / "system-immersive-hint-1.png").is_file())

    def test_unknown_window_is_preserved_and_never_tapped(self):
        unknown = immersive_window().replace(b"Viewing full screen", b"Allow access?")
        with TemporaryDirectory() as temp:
            device = Emulator("adb", Path(temp))
            device.foreground = Mock()
            device.xml = Mock(return_value=unknown)
            device.run = Mock()
            device.screenshot = Mock()
            with patch("capture_visual_evidence.time.sleep"):
                with self.assertRaises(RuntimeError):
                    device.ready_window(attempts=2)
            device.run.assert_not_called()
            device.screenshot.assert_not_called()
            self.assertEqual(unknown, (Path(temp) / "last-blocking-window.xml").read_bytes())


if __name__ == "__main__":
    unittest.main()
