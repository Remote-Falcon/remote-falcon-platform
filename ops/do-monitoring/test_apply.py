"""Tests for apply.py's name -> ID resolution. Run: python3 ops/do-monitoring/test_apply.py"""
from __future__ import annotations

import sys
import types
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
# apply.py exits without PyYAML; resolve_ids doesn't need it.
sys.modules.setdefault("yaml", types.ModuleType("yaml"))
import apply  # noqa: E402

CLUSTERS = {"kubernetes_clusters": [{"id": "c-other", "name": "other"}, {"id": "c-1", "name": "remote-falcon"}]}
DATABASES = {"databases": [{"id": "d-1", "name": "remote-falcon-mongo"}]}


def fake_request(method, url, *, token, body=None):
    if "/kubernetes/clusters" in url:
        return CLUSTERS
    if "/databases" in url:
        return DATABASES
    raise AssertionError(url)


class ResolveIdsTest(unittest.TestCase):
    def test_names_resolve_to_tag_and_database_id(self):
        out = apply.resolve_ids(
            {"cluster_name": "remote-falcon", "database_name": "remote-falcon-mongo"}, "t", request=fake_request
        )
        self.assertEqual(out["doks_node_tag"], "k8s:c-1")
        self.assertEqual(out["database_id"], "d-1")

    def test_explicit_ids_win_and_skip_the_api(self):
        def boom(*a, **k):
            raise AssertionError("no API call expected")

        cfg = {"cluster_name": "x", "database_name": "y", "doks_node_tag": "k8s:z", "database_id": "w"}
        self.assertEqual(apply.resolve_ids(cfg, "t", request=boom), cfg)

    def test_unknown_name_exits(self):
        with self.assertRaises(SystemExit):
            apply.resolve_ids({"cluster_name": "missing"}, "t", request=fake_request)


if __name__ == "__main__":
    unittest.main()
