import struct
import unittest
import zlib

from capture_visual_evidence import (
    content_heading, foreground_is_app, node_center, png_dimensions, sidebar_point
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

    def test_foreground_requires_resumed_app_not_activity_history(self):
        self.assertTrue(foreground_is_app("topResumedActivity=ActivityRecord{ com.tabletdiag/.MainActivity }"))
        self.assertFalse(foreground_is_app("ActivityRecord{ com.tabletdiag/.MainActivity }\n"
                                           "topResumedActivity=ActivityRecord{ other.app/.MainActivity }"))


if __name__ == "__main__":
    unittest.main()
