# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests of scripts/source-terms.py's comment parsing."""

import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    "source_terms", Path(__file__).resolve().parent / "source-terms.py")
source_terms = importlib.util.module_from_spec(spec)
spec.loader.exec_module(source_terms)


class Terms(unittest.TestCase):
    def test_inline_permission_clause_has_the_same_key_as_a_separate_line(self):
        clause = "Permission is hereby granted to use this file."
        inline = source_terms.terms(f"// Copyright (c) 2024 Example. {clause}\n")
        separate = source_terms.terms(f"// Copyright (c) 2025 Other\n//\n// {clause}\n")
        self.assertIsNotNone(inline)
        self.assertEqual(inline[1], separate[1])
        self.assertIn("Copyright (c) 2024 Example.", inline[0])
        limited = source_terms.terms(f"// Copyright (c) 2024 Example. Research use only. {clause}\n")
        self.assertIn("research use only", limited[1])

    def test_license_in_holder_name_is_not_itself_a_grant(self):
        self.assertIsNone(source_terms.terms("// Copyright (c) 2024 License Research Group\n"))

    def test_differently_worded_terms_need_no_blank_after_the_notice(self):
        for clause in ("Redistribution in binary form is permitted.",
                       "The license grants permission for this use."):
            with self.subTest(clause=clause):
                self.assertEqual(source_terms.terms(f"// Copyright (c) 2024 Example\n"
                                                    f"// {clause}\n")[1], clause.lower())

    def test_notice_followed_by_terms_without_blank_line(self):
        text = (
            "/* Copyright (c) 2024 Example\n"
            " * Permission is hereby granted, free of charge, to any person\n"
            " * obtaining a copy of this software.\n"
            " */\n"
            "int x;\n"
        )
        found = source_terms.terms(text)
        self.assertIsNotNone(found)
        body, key = found
        self.assertIn("Copyright (c) 2024 Example", body)
        self.assertIn("permission is hereby granted", key)

    def test_wrapped_copyright_notice_still_skipped(self):
        text = (
            "// Copyright (c) 2024 Example Authors\n"
            "// and contributors\n"
            "//\n"
            "// Redistribution and use in source and binary forms are permitted.\n"
        )
        found = source_terms.terms(text)
        self.assertIsNotNone(found)
        self.assertNotIn("contributors", found[1])


if __name__ == "__main__":
    unittest.main()
