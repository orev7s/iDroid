# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests of scripts/build-site.py: a page's languages, and the release notes' halves."""

from __future__ import annotations

import importlib.util
import json
import os
import subprocess
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("build_site", Path(__file__).resolve().parent / "build-site.py")
site = importlib.util.module_from_spec(spec)
spec.loader.exec_module(site)


class Languages(unittest.TestCase):
    def test_only_keeps_one_language(self):
        src = '<p><span class="en">Hi <b>there</b></span><span class="zh">你好</span></p>'
        self.assertEqual(site.only(src, "en"), '<p><span class="en">Hi <b>there</b></span></p>')
        self.assertEqual(site.only(src, "zh"), '<p><span class="zh">你好</span></p>')

    def test_only_counts_nested_elements_of_the_same_name(self):
        src = '<div class="zh"><div>a</div><div>b</div></div><div class="en">c</div>'
        self.assertEqual(site.only(src, "en"), '<div class="en">c</div>')

    def test_only_removes_void_elements_and_leaves_scripts_alone(self):
        src = '<img class="zh" src="/a.png"><script>if (a<b) x("<span class=zh>")</script><br>'
        self.assertEqual(site.only(src, "en"), '<script>if (a<b) x("<span class=zh>")</script><br>')

    def test_only_reads_class_lists(self):
        src = '<ul class="relist zh"><li>x</li></ul><ul class="relist en"><li>y</li></ul>'
        self.assertEqual(site.only(src, "en"), '<ul class="relist en"><li>y</li></ul>')

    def test_chinese_attributes(self):
        src = '<a href="https://a/" data-zh-href="https://a/zh/">x</a>'
        self.assertEqual(site.zh_attributes(src, "en"), '<a href="https://a/">x</a>')
        self.assertEqual(site.zh_attributes(src, "zh"), '<a href="https://a/zh/">x</a>')

    def test_chinese_links_only_to_chinese_pages(self):
        src = ('<a href="/devices/#gpu">a</a><a href="/releases/0.6/">b</a><a href="https://idroid.run/">c</a>'
               '<a href="/devices/?tab=gpu#gpu">d</a>')
        out = site.zh_links(src, {"/", "/devices/"})
        self.assertEqual(out, '<a href="/zh/devices/#gpu">a</a><a href="/releases/0.6/">b</a>'
                              '<a href="https://idroid.run/">c</a>'
                              '<a href="/zh/devices/?tab=gpu#gpu">d</a>')


class Output(unittest.TestCase):
    def test_refuses_a_directory_it_did_not_make(self):
        with tempfile.TemporaryDirectory() as d:
            key = Path(d) / "debug.keystore"
            key.write_text("key")
            with self.assertRaises(SystemExit):
                site.output(d)
            self.assertTrue(key.exists())

    def test_refuses_a_symbolic_link(self):
        with tempfile.TemporaryDirectory() as d:
            os.symlink(d, Path(d) / "link")
            with self.assertRaises(SystemExit):
                site.output(str(Path(d) / "link"))

    def test_clears_what_it_made(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "site"
            site.clear(site.output(str(out)))
            (out / "old.html").write_text("old")
            site.clear(site.output(str(out)))
            self.assertFalse((out / "old.html").exists())

    RELEASE_CACHE = json.dumps([{
        "tag_name": "v1", "published_at": "2026-12-17T10:00:00Z",
        "html_url": "https://github.com/tiann/iDroid/releases/tag/v1",
        "assets": [{"name": "iDroid.apk", "size": 100, "browser_download_url":
                    "https://github.com/tiann/iDroid/releases/download/v1/iDroid.apk",
                    "digest": "sha256:" + "a" * 64}],
    }])

    def test_refuses_release_caches_in_the_output_before_clearing_it(self):
        cases = ("public/releases.json", "alias.json", "public/alias.json",
                 "public/linked-dir/releases.json", "public-alias/linked-dir/releases.json",
                 "chain-alias/releases.json")
        if sys.platform.startswith("linux"):
            cases += ("/public/releases.json",)  # a double leading slash names the same path
        for flag in ("--releases", "--save-releases"):
            for case in cases:
                with self.subTest(flag=flag, case=case), tempfile.TemporaryDirectory() as d:
                    root = Path(d)
                    out = root / "public"
                    site.clear(out)
                    old_page = out / "index.html"
                    old_page.write_text("published page")
                    outside = root / "releases.json"
                    original = self.RELEASE_CACHE + "\n"
                    outside.write_text(original)
                    cache = out / "releases.json"
                    cache.write_text(original)
                    (root / "alias.json").symlink_to(cache)
                    (out / "alias.json").symlink_to(outside)
                    linked = out / "linked-dir"
                    linked.symlink_to(root, target_is_directory=True)
                    (root / "public-alias").symlink_to(out, target_is_directory=True)
                    (root / "chain-alias").symlink_to(linked, target_is_directory=True)
                    path = Path("/" + str(root / case[1:])) if case.startswith("/") else root / case
                    args = [] if flag == "--releases" else ["--releases", str(outside)]
                    run = subprocess.run([sys.executable, site.__file__, "--out", str(out),
                                          *args, flag, str(path)], capture_output=True, text=True)
                    self.assertNotEqual(run.returncode, 0)
                    self.assertIn(f"{flag} {path} must be outside --out", run.stderr)
                    self.assertEqual(path.read_text(), original)
                    self.assertEqual(outside.read_text(), original)
                    self.assertEqual(old_page.read_text(), "published page")

    def test_release_cache_uses_the_filesystems_case_rules(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            out, other = root / "public", root / "PUBLIC"
            site.clear(out)
            other.mkdir(exist_ok=True)
            same_output = other.samefile(out)
            source = root / "input.json"
            source.write_text(self.RELEASE_CACHE)
            cache = other / "releases.json"
            old_page = out / "index.html"
            for flag in ("--releases", "--save-releases"):
                with self.subTest(flag=flag):
                    cache.write_text(self.RELEASE_CACHE + "\n")
                    old_page.write_text("published page")
                    args = [] if flag == "--releases" else ["--releases", str(source)]
                    run = subprocess.run([sys.executable, site.__file__, "--out", str(out),
                                          *args, flag, str(cache)], capture_output=True, text=True)
                    if same_output:
                        self.assertNotEqual(run.returncode, 0)
                        self.assertIn(f"{flag} {cache} must be outside --out", run.stderr)
                        self.assertEqual(cache.read_text(), self.RELEASE_CACHE + "\n")
                        self.assertEqual(old_page.read_text(), "published page")
                    else:
                        self.assertEqual(run.returncode, 0, run.stderr)
                        self.assertEqual(json.loads(cache.read_text()), json.loads(self.RELEASE_CACHE))
                        self.assertTrue((out / "releases/1/index.html").is_file())

    def test_reads_and_saves_release_caches_outside_the_output(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            out = root / "public"
            site.clear(out)
            outside = root / "releases.json"
            outside.write_text(self.RELEASE_CACHE)
            outside_link = root / "external.json"
            outside_link.symlink_to(outside)
            saved = root / "saved.json"
            subprocess.run([sys.executable, site.__file__, "--out", str(out), "--releases", str(outside_link),
                            "--save-releases", str(out / ".." / saved.name)], check=True, capture_output=True)
            self.assertEqual(json.loads(saved.read_text()), json.loads(self.RELEASE_CACHE))
            self.assertTrue((out / "releases/1/index.html").is_file())

    def test_refuses_the_sources(self):
        with self.assertRaises(SystemExit):
            site.output(str(site.SRC / "devices"))


class Notes(unittest.TestCase):
    def test_halves_at_the_rule_before_the_chinese(self):
        en, zh = site.halves("<p>New things for Android</p><hr><p>新功能和修复，适用于安卓手机 iOS</p>")
        self.assertEqual(en, "<p>New things for Android</p>")
        self.assertEqual(zh, "<p>新功能和修复，适用于安卓手机 iOS</p>")

    def test_a_rule_inside_the_english_stays_there(self):
        en, zh = site.halves("<p>One</p><hr><p>Two, thanks to 张三</p><hr><p>新功能和修复说明</p>")
        self.assertEqual(en, "<p>One</p><hr><p>Two, thanks to 张三</p>")
        self.assertEqual(zh, "<p>新功能和修复说明</p>")

    def test_notes_in_english_alone(self):
        self.assertEqual(site.halves("<p>Only English</p>"), ("<p>Only English</p>", None))


class SiteBuild(unittest.TestCase):
    def test_release_without_notes_keeps_its_page(self):
        release_url = "https://github.com/tiann/iDroid/releases"
        apk_url = f"{release_url}/download/v0.10/iDroid.apk"
        releases = [
            {"tag_name": "v0.10", "published_at": "2026-12-17T10:00:00Z",
             "html_url": f"{release_url}/tag/v0.10", "body_html": None,
             "assets": [{"name": "iDroid.apk", "browser_download_url": apk_url,
                         "size": 125_000_000, "digest": "sha256:" + "a" * 64}]},
            {"tag_name": "v0.9", "published_at": "2026-11-17T10:00:00Z",
             "html_url": f"{release_url}/tag/v0.9",
             "body_html": "<p>Faster startup</p><hr><p>启动速度更快</p>"},
        ]
        with tempfile.TemporaryDirectory() as d:
            fixture = Path(d) / "releases.json"
            fixture.write_text(json.dumps(releases), encoding="utf-8")
            out = Path(d) / "site"
            with patch.object(site, "git_date", return_value="2026-12-17"), patch.object(
                sys, "argv", ["build-site.py", "--releases", str(fixture), "--out", str(out)]
            ):
                site.main()

            page = (out / "releases/0.10/index.html").read_text(encoding="utf-8")
            self.assertIn(f'href="{apk_url}"', page)
            self.assertIn(f'href="{release_url}/tag/v0.10"', page)
            self.assertFalse((out / "zh/releases/0.10/index.html").exists())
            for path in ("download", "releases", "zh/download", "zh/releases"):
                page = (out / path / "index.html").read_text(encoding="utf-8")
                self.assertIn('href="/releases/0.10/"', page, path)
            chinese = (out / "zh/releases/0.9/index.html").read_text(encoding="utf-8")
            self.assertIn("启动速度更快", chinese)


if __name__ == "__main__":
    unittest.main()
