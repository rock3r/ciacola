#!/usr/bin/env python3
"""Tests that import small, made-up Keynote exports from start to end."""

from __future__ import annotations

import json
import math
import sys
import tempfile
import unittest
from pathlib import Path
from typing import Any, Dict, List, Optional
from unittest.mock import patch

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import kpf_to_deck_json  # noqa: E402
from kpf_converter.canonical import canonical_dumps, validate_deck_document  # noqa: E402
from kpf_converter.converter import _node_present_at_beat0, convert_kpf_to_deck_doc  # noqa: E402
from kpf_converter.effects import NodeAnimState, attach_event_effects, map_single_effect  # noqa: E402


def _page(**parts: Any) -> Dict[str, Any]:
    return {"textRuns": [], "shapes": [], "images": [], "gradients": [], "drawOrder": [], **parts}


def _run(text: str, x: float, baseline: float = 60.0) -> Dict[str, Any]:
    return {
        "text": text, "font": "Inter-Regular", "fontSize": 40.0, "colorHex": "#FFFFFF",
        "x": x, "baselineY": baseline, "tracking": 0.0,
    }


def _image(obj_num: int, x: float, y: float, w: float, h: float) -> Dict[str, Any]:
    return {"objNum": obj_num, "nativeWidth": 400, "nativeHeight": 300, "x": x, "y": y, "width": w, "height": h}


def _object(oid: str, texture: str, x: float, y: float, w: float, h: float) -> Dict[str, Any]:
    """One object of the slide, with its top left corner at ([x], [y])."""
    return {
        "layers": [
            {
                "objectID": oid,
                "texture": texture,
                "initialState": {"width": w, "height": h, "position": {"pointX": x + w / 2, "pointY": y + h / 2}},
            }
        ]
    }


def _slide(objects: List[Dict[str, Any]], builds: Optional[List[Dict[str, Any]]] = None) -> Dict[str, Any]:
    """A slide whose texture `t<n>` is page n of its PDF. Page 0 is the background."""
    background = {
        "layers": [
            {
                "texture": "t0",
                "initialState": {"width": 1920, "height": 1080, "position": {"pointX": 960, "pointY": 540}},
            }
        ]
    }
    assets = {"t0": {"type": "texture", "index": 0, "width": 1920, "height": 1080}}
    for n, obj in enumerate(objects, start=1):
        size = obj["layers"][0]["initialState"]
        assets[f"t{n}"] = {"type": "texture", "index": n, "width": size["width"], "height": size["height"]}
    events = [{"effects": [effect]} for effect in builds or []] or [{"effects": []}]
    events[0]["baseLayer"] = {"layers": [background, *objects]}
    return {"assets": assets, "events": events}


class ImportTestCase(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def write_export(self, slides: Dict[str, Dict[str, Any]], with_pdf: bool = True) -> Path:
        kpf = self.root / "kpf"
        kpf.mkdir()
        header = {"slideWidth": 1920, "slideHeight": 1080, "slideList": list(slides)}
        (kpf / "header.json").write_text(json.dumps(header), encoding="utf-8")
        for uid, slide in slides.items():
            (kpf / uid / "assets").mkdir(parents=True)
            (kpf / uid / f"{uid}.json").write_text(json.dumps(slide), encoding="utf-8")
            if with_pdf:
                (kpf / uid / "assets" / f"{uid}.pdf").write_bytes(b"replaced by a fake")
        return kpf

    def convert(self, kpf: Path) -> Dict[str, Any]:
        return convert_kpf_to_deck_doc(
            kpf_assets_dir=kpf,
            deck_id="sample",
            title="Sample",
            talk_id="generic",
            assets_out_dir=self.root / "assets",
        )

    def import_slides(self, slides: Dict[str, Dict[str, Any]], pages: Dict[str, List[Dict[str, Any]]]) -> Dict[str, Any]:
        class FakeAtlas:
            def __init__(self, pdf_path: str):
                self.pages = pages[Path(pdf_path).stem]
                self.page_obj_nums = list(range(len(self.pages)))

            def parse_page(self, index: int) -> Dict[str, Any]:
                return self.pages[index]

            def inspect_image_obj(self, obj_num: int) -> Dict[str, Any]:
                return {"isSolidBlackMask": False}

            def export_image_obj(self, obj_num: int, out_dir: Path, stem: str) -> str:
                out_dir.mkdir(parents=True, exist_ok=True)
                (out_dir / f"{stem}.png").write_bytes(f"picture {obj_num}".encode())
                return f"{stem}.png"

        with patch("kpf_converter.converter.KeynotePdfAtlas", FakeAtlas):
            doc = self.convert(self.write_export(slides))
        errors, _ = validate_deck_document(doc, assets_dir=self.root / "assets")
        self.assertEqual(errors, [])
        return doc


class SplitTextTests(ImportTestCase):
    def test_both_parts_of_a_text_with_a_wide_gap_play_its_builds(self) -> None:
        move = {
            "type": "actionBuild", "name": "apple:action-motion-path", "objectID": "text", "duration": 1.0,
            "baseLayer": {"animations": [{
                "property": "position",
                "from": {"pointX": 0, "pointY": 0},
                "to": {"pointX": 0, "pointY": 300},
            }]},
        }
        enter = {"type": "buildIn", "name": "apple:dissolve", "objectID": "text", "duration": 0.5}
        doc = self.import_slides(
            {"A": _slide([_object("text", "t1", 200, 100, 900, 80)], builds=[enter, move])},
            {"A": [_page(), _page(textRuns=[_run("Speed", 0), _run("10x", 700)])]},
        )
        speed, value = doc["slides"][0]["nodes"]
        self.assertEqual([speed["text"]["value"], value["text"]["value"]], ["Speed", "10x"])
        for node in (speed, value):
            self.assertEqual([b["kind"] for b in node["builds"]], ["enter", "change"])
            end = node["builds"][1]["set"]["frame"]
            self.assertAlmostEqual(end["x"], node["frame"]["x"], delta=0.05)
            self.assertAlmostEqual(end["y"], node["frame"]["y"] + 300, delta=0.05)


class MagicMovePictureTests(ImportTestCase):
    def test_the_same_picture_on_two_slides_is_paired(self) -> None:
        magic_move = {"type": "transition", "name": "apple:magic-move-implied-motion-path", "duration": 1.0}
        doc = self.import_slides(
            {
                "A": _slide([_object("photo", "t1", 100, 100, 400, 300)], builds=[magic_move]),
                "B": _slide([_object("photo", "t1", 1200, 600, 400, 300)]),
            },
            {uid: [_page(), _page(images=[_image(7, 0, 0, 400, 300)])] for uid in ("A", "B")},
        )
        [before], [after] = (slide["nodes"] for slide in doc["slides"])
        self.assertEqual(before["image"]["src"], after["image"]["src"])
        self.assertEqual(before["id"], after["id"])
        self.assertEqual(len(list((self.root / "assets").iterdir())), 1)


class DamagedExportTests(ImportTestCase):
    def test_a_slide_without_its_pdf_stops_the_import(self) -> None:
        kpf = self.write_export({"A": _slide([_object("text", "t1", 0, 0, 400, 80)])}, with_pdf=False)
        with self.assertRaisesRegex(ValueError, "incomplete"):
            self.convert(kpf)

    def test_a_slide_with_a_damaged_pdf_stops_the_import(self) -> None:
        kpf = self.write_export({"A": _slide([_object("text", "t1", 0, 0, 400, 80)])})
        with self.assertRaisesRegex(ValueError, "incomplete"):
            self.convert(kpf)


class ActionEffectTests(unittest.TestCase):
    def test_other_actions_keep_the_object_on_the_slide(self) -> None:
        for name, effect in (
            ("apple:action-bounce", "bounce"),
            ("apple:action-flip", "flip"),
            ("apple:action-pop", "pulse"),
            ("apple:action-from-a-newer-keynote", "pulse"),
        ):
            state = NodeAnimState(x=0, y=0, w=200, h=100)
            build = map_single_effect({"type": "actionBuild", "name": name, "duration": 0.5}, "text", state, beat=1)
            self.assertEqual((build["kind"], build["effect"]), ("emphasis", effect), name)
            self.assertTrue(_node_present_at_beat0({"builds": [build]}), name)

    def test_a_move_merged_into_another_action_still_turns_with_its_path(self) -> None:
        angles = [i * math.pi / 2 / 12 for i in range(13)]
        curve = [{"pointX": 100 * math.sin(a), "pointY": 100 - 100 * math.cos(a)} for a in angles]
        fade = {
            "type": "actionBuild", "name": "apple:action-opacity", "objectID": "A", "duration": 1.0,
            "baseLayer": {"animations": [{"property": "opacity", "from": {"scalar": 1.0}, "to": {"scalar": 0.5}}]},
        }
        move = {
            "type": "actionBuild", "name": "apple:action-motion-path", "objectID": "A", "duration": 1.0,
            "baseLayer": {"animations": [{"property": "position", "rotationMode": "auto", "values": curve}]},
        }
        node: Dict[str, Any] = {"id": "a", "frame": {"x": 0, "y": 0, "w": 80, "h": 40}, "shape": {}}
        attach_event_effects(
            {"effects": [fade, move]}, 1, {"A": node}, {"A": "shape"}, {"A": NodeAnimState(x=0, y=0, w=80, h=40)}, {},
        )
        [build] = node["builds"]
        self.assertIn("path", build)
        self.assertEqual(build["set"]["opacity"], 0.5)
        self.assertTrue(build.get("alignToPath"))


class CommandLineTests(ImportTestCase):
    def deck_with_picture(self) -> Dict[str, Any]:
        doc = self.import_slides(
            {"A": _slide([_object("photo", "t1", 100, 100, 400, 300)])},
            {"A": [_page(), _page(images=[_image(7, 0, 0, 400, 300)])]},
        )
        return doc

    def test_a_notes_file_that_does_not_exist_stops_the_import(self) -> None:
        with (
            patch.object(kpf_to_deck_json, "convert_kpf_to_deck_doc") as convert,
            self.assertRaises(FileNotFoundError),
        ):
            kpf_to_deck_json.run_single(
                kpf_dir=self.root / "unused",
                deck_id="sample",
                title="Sample",
                talk_id="generic",
                out_json=self.root / "sample.deck.json",
                assets_dir=self.root / "sample.assets",
                notes_json=self.root / "mistyped.json",
            )
        convert.assert_not_called()

    def test_validate_only_finds_the_assets_folder_named_after_the_deck_id(self) -> None:
        doc = self.deck_with_picture()
        (self.root / "assets").rename(self.root / "sample.assets")
        deck = self.root / "talk.deck.json"
        deck.write_text(canonical_dumps(doc), encoding="utf-8")
        self.assertEqual(kpf_to_deck_json.main(["--validate-only", str(deck)]), 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
