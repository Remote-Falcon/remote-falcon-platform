"""Tests for wire-drip-templates.py's content copy and read-back.

Run: python3 -m unittest ops/posthog-workflows/test_wire_drip_templates.py
"""
import importlib.util
import unittest
from pathlib import Path

_PATH = Path(__file__).resolve().parent / "wire-drip-templates.py"
_spec = importlib.util.spec_from_file_location("wire_drip_templates", _PATH)
wire = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(wire)

DESIGN = {"body": {"rows": [{"id": "r_body"}]}, "schemaVersion": 16}


def template(**email):
    return {"id": "t1", "name": "T", "content": {"email": email}}


def flow(live_value, draft_value=None):
    def actions(value):
        return [{"id": "email_a", "config": {"inputs": {"email": {"value": value}}}}]

    out = {"actions": actions(live_value)}
    if draft_value is not None:
        out["draft"] = {"actions": actions(draft_value)}
    return out


WANTED = {"subject": "s", "html": "<p>new</p>", "text": "t", "design": DESIGN}


class TemplateContentTest(unittest.TestCase):
    def test_copies_design_with_html(self):
        got = wire.template_content(template(subject="s", html="h", text="t", design=DESIGN))
        self.assertEqual(got["design"], DESIGN)

    def test_template_without_design_is_still_wired(self):
        got = wire.template_content(template(subject="s", html="h", text="t"))
        self.assertEqual(set(got), {"subject", "html", "text"})

    def test_missing_body_field_refuses(self):
        with self.assertRaises(SystemExit):
            wire.template_content(template(subject="s", html="", text="t", design=DESIGN))


class ContentDiffTest(unittest.TestCase):
    def test_stale_design_is_a_diff(self):
        value = dict(WANTED, design={"body": {"rows": [{"id": "html-wrap-row"}]}})
        self.assertEqual(wire.content_diff(value, WANTED), ["design"])

    def test_node_design_left_alone_when_template_has_none(self):
        wanted = {k: v for k, v in WANTED.items() if k != "design"}
        value = dict(WANTED, design={"anything": True})
        self.assertEqual(wire.content_diff(value, wanted), [])


class WriteStatusTest(unittest.TestCase):
    def test_live(self):
        self.assertEqual(
            wire.write_status(flow(dict(WANTED)), {"email_a": WANTED}),
            {"email_a": ("LIVE", [])},
        )

    def test_staged_as_draft(self):
        old = dict(WANTED, html="<p>old</p>")
        self.assertEqual(
            wire.write_status(flow(old, dict(WANTED)), {"email_a": WANTED}),
            {"email_a": ("DRAFT", [])},
        )

    def test_mismatch_names_live_fields(self):
        rerendered = dict(WANTED, html="<p>rendered from design</p>")
        self.assertEqual(
            wire.write_status(flow(rerendered), {"email_a": WANTED}),
            {"email_a": ("MISMATCH", ["html"])},
        )


if __name__ == "__main__":
    unittest.main()
