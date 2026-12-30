#!/usr/bin/env python3
"""Proves the checker goes red on planted bad files and green on a good one: python3 scripts/test_check_translations.py"""
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
CHECK = os.path.join(HERE, "check-translations.py")

SOURCE = r"""<resources>
    <string name="hello">Hello %1$s, you have %2$d messages</string>
    <string name="tap">Tap <b>Allow</b> to continue</string>
    <string name="quote">Don\'t stop</string>
    <string name="retry">Retry</string>
    <string name="places">Places</string>
    <string name="apply">Apply</string>
    <plurals name="items"><item quantity="one">%d item</item><item quantity="other">%d items</item></plurals>
    <string-array name="days"><item>Mon</item><item>Tue</item></string-array>
    <string name="skip" translatable="false">Skip me</string>
</resources>"""

GOOD_RU = """<resources>
    <string name="hello">Привет, %1$s, у вас %2$d сообщений</string>
    <string name="tap">Нажмите <b>Разрешить</b>, чтобы продолжить</string>
    <string name="quote">Не останавливайтесь</string>
    <string name="retry">Повторить</string>
    <string name="places">Места</string>
    <string name="apply">Применить</string>
    <plurals name="items"><item quantity="one">%d элемент</item><item quantity="few">%d элемента</item><item quantity="many">%d элементов</item><item quantity="other">%d элемента</item></plurals>
    <string-array name="days"><item>Пн</item><item>Вт</item></string-array>
</resources>"""


def run(files, allow=None):
    with tempfile.TemporaryDirectory() as tmp:
        res = os.path.join(tmp, "res")
        os.makedirs(os.path.join(res, "values"))
        with open(os.path.join(res, "values", "strings.xml"), "w", encoding="utf-8") as f:
            f.write(SOURCE)
        for folder, text in files.items():
            os.makedirs(os.path.join(res, folder))
            with open(os.path.join(res, folder, "strings.xml"), "w", encoding="utf-8") as f:
                f.write(text)
        cmd = [sys.executable, "-I", CHECK, "--res", res]
        if allow is not None:
            allow_path = os.path.join(tmp, "allowlist.txt")
            with open(allow_path, "w", encoding="utf-8") as f:
                f.write(allow)
            cmd += ["--allowlist", allow_path]
        r = subprocess.run(cmd, capture_output=True, text=True,
                           encoding="utf-8", errors="replace")
        return r.returncode, r.stdout


class Checker(unittest.TestCase):
    def red(self, folder, text, needle):
        code, out = run({folder: text})
        self.assertEqual(code, 1, out)
        self.assertIn(needle, out)

    def test_green(self):
        code, out = run({"values-ru": GOOD_RU})
        self.assertEqual(code, 0, out)

    def test_missing_key(self):
        self.red("values-ru", GOOD_RU.replace('    <string name="tap">Нажмите <b>Разрешить</b>, чтобы продолжить</string>\n', ""), "missing string 'tap'")

    def test_placeholder_dropped(self):
        self.red("values-ru", GOOD_RU.replace("%2$d сообщений", "сообщений"), "placeholders")

    def test_placeholder_type_changed(self):
        self.red("values-ru", GOOD_RU.replace("%2$d", "%2$s"), "placeholders")

    def test_html_lost(self):
        self.red("values-ru", GOOD_RU.replace("<b>Разрешить</b>", "Разрешить"), "HTML tags differ")

    def test_apostrophe(self):
        self.red("values-fr", GOOD_RU.replace("Не останавливайтесь", "N'arrêtez pas").replace("Привет", "Bonjour").replace("Нажмите", "Touchez").replace("Разрешить", "Autoriser").replace("чтобы продолжить", "pour continuer"), "apostrophe")

    def test_plural_categories(self):
        self.red("values-ru", GOOD_RU.replace('<item quantity="few">%d элемента</item>', ""), "plural categories missing")

    def test_japanese_must_be_other_only(self):
        ja = GOOD_RU.replace("Привет", "こんにちは").replace("у вас", "あなたの").replace("сообщений", "件")
        self.red("values-ja", ja, "plural categories")

    def test_english_left(self):
        self.red("values-ru", GOOD_RU.replace("Привет, %1$s, у вас %2$d сообщений", "Hello %1$s, you have %2$d messages"), "identical to English")

    def test_wrong_script(self):
        # Hindi text in a Tamil folder, and Cyrillic in a Latin language
        ta = GOOD_RU.replace("Привет", "नमस्ते").replace("у вас", "உங்களுக்கு").replace("сообщений", "செய்திகள்")
        self.red("values-ta", ta, "wrong script")
        self.red("values-de", GOOD_RU.replace("Привет", "Hallo").replace("у вас", "du hast"), "wrong script")

    def test_english_run_in_non_latin(self):
        self.red("values-ru", GOOD_RU.replace("Не останавливайтесь", "Please do not stop right now"), "English")

    def test_bad_xml(self):
        self.red("values-ru", GOOD_RU.replace("</resources>", ""), "invalid XML")

    def test_array_length(self):
        self.red("values-ru", GOOD_RU.replace("<item>Вт</item>", ""), "items")

    # A one-word value identical to English is a value nobody translated. pt-BR/pt-PT are read
    # here, so they report it at any length; Spanish keeps the three-word floor and stays green.
    PT = """<resources>
    <string name="hello">Olá, %1$s, você tem %2$d mensagens</string>
    <string name="tap">Toque em <b>Permitir</b> para continuar</string>
    <string name="quote">Não pare</string>
    <string name="retry">Retry</string>
    <string name="places">Places</string>
    <string name="apply">Apply</string>
    <plurals name="items"><item quantity="one">%d item</item><item quantity="many">%d itens</item><item quantity="other">%d itens</item></plurals>
    <string-array name="days"><item>Seg</item><item>Ter</item></string-array>
</resources>"""
    ES = """<resources>
    <string name="hello">Hola, %1$s, tienes %2$d mensajes</string>
    <string name="tap">Toca <b>Permitir</b> para continuar</string>
    <string name="quote">No te detengas</string>
    <string name="retry">Retry</string>
    <string name="places">Places</string>
    <string name="apply">Apply</string>
    <plurals name="items"><item quantity="one">%d elemento</item><item quantity="many">%d elementos</item><item quantity="other">%d elementos</item></plurals>
    <string-array name="days"><item>Lun</item><item>Mar</item></string-array>
</resources>"""

    def test_strict_locales_report_a_one_word_english_value(self):
        self.red("values-pt-rBR", self.PT, "identical to English")

    def test_a_one_word_english_value_is_left_alone_outside_the_strict_locales(self):
        code, out = run({"values-es": self.ES})
        self.assertEqual(code, 0, out)

    def test_pt_br_rejects_short_places_label(self):
        # "Places" is one word and must still be translated in the two Portuguese locales.
        pt = self.PT.replace('<string name="retry">Retry</string>', '<string name="retry">Repetir</string>')
        code, out = run({"values-pt-rBR": pt})
        self.assertEqual(code, 1, out)
        self.assertIn("places", out)
        self.assertIn("identical to English", out)

    def test_pt_pt_rejects_short_apply_label(self):
        pt = self.PT.replace('<string name="retry">Retry</string>', '<string name="retry">Repetir</string>') \
            .replace('<string name="places">Places</string>', '<string name="places">Locais</string>')
        code, out = run({"values-pt-rPT": pt})
        self.assertEqual(code, 1, out)
        self.assertIn("apply", out)
        self.assertIn("identical to English", out)

    def test_es_keeps_short_english_labels_above_the_floor(self):
        # One-word values are normal in Spanish (Places/Apply are often the same), so the 3-word floor passes.
        code, out = run({"values-es": self.ES})
        self.assertEqual(code, 0, out)

    def test_es_still_rejects_a_three_word_english_value(self):
        es = self.ES.replace("Toca <b>Permitir</b> para continuar", "Tap <b>Allow</b> to continue")
        self.red("values-es", es, "identical to English")

    # Folder-scoped exemptions: "values-pt-rBR key" only exempts BR, "values-pt-rPT key" only PT,
    # "pt key" exempts both Portuguese folders, and "* key" exempts every folder.
    PT_OK = """<resources>
    <string name="hello">Olá, %1$s, você tem %2$d mensagens</string>
    <string name="tap">Toque em <b>Permitir</b> para continuar</string>
    <string name="quote">Não pare</string>
    <string name="retry">Repetir</string>
    <string name="places">Locais</string>
    <string name="apply">Aplicar</string>
    <plurals name="items"><item quantity="one">%d item</item><item quantity="many">%d itens</item><item quantity="other">%d itens</item></plurals>
    <string-array name="days"><item>Seg</item><item>Ter</item></string-array>
</resources>"""

    def pt_with_places(self):
        return self.PT_OK.replace('<string name="places">Locais</string>', '<string name="places">Places</string>')

    def test_pt_fixture_is_green_without_allowlist(self):
        code, out = run({"values-pt-rBR": self.PT_OK, "values-pt-rPT": self.PT_OK})
        self.assertEqual(code, 0, out)

    def test_br_only_exemption_does_not_exempt_pt(self):
        text = self.pt_with_places()
        code, out = run({"values-pt-rBR": text}, allow="values-pt-rBR places\n")
        self.assertEqual(code, 0, out)
        code, out = run({"values-pt-rPT": text}, allow="values-pt-rBR places\n")
        self.assertEqual(code, 1, out)
        self.assertIn("places", out)
        self.assertIn("identical to English", out)

    def test_pt_only_exemption_does_not_exempt_br(self):
        text = self.pt_with_places()
        code, out = run({"values-pt-rPT": text}, allow="values-pt-rPT places\n")
        self.assertEqual(code, 0, out)
        code, out = run({"values-pt-rBR": text}, allow="values-pt-rPT places\n")
        self.assertEqual(code, 1, out)
        self.assertIn("places", out)
        self.assertIn("identical to English", out)

    def test_language_exemption_covers_both_pt_folders(self):
        text = self.pt_with_places()
        code, out = run({"values-pt-rBR": text, "values-pt-rPT": text}, allow="pt places\n")
        self.assertEqual(code, 0, out)

    def test_wildcard_exemption_is_rejected(self):
        text = self.pt_with_places()
        code, out = run({"values-pt-rBR": text, "values-pt-rPT": text}, allow="* places\n")
        self.assertEqual(code, 1, out)
        self.assertIn("wildcard", out)

    def test_exemption_is_for_the_named_key_only(self):
        text = self.pt_with_places()
        code, out = run({"values-pt-rBR": text}, allow="pt retry\n")
        self.assertEqual(code, 1, out)
        self.assertIn("places", out)
        self.assertIn("identical to English", out)

    def test_strict_one_word_rejections_remain_without_exemption(self):
        # A one-word English value in either Portuguese folder stays red when not allowlisted.
        code, out = run({"values-pt-rBR": self.pt_with_places()})
        self.assertEqual(code, 1, out)
        self.assertIn("identical to English", out)
        code, out = run({"values-pt-rPT": self.pt_with_places()})
        self.assertEqual(code, 1, out)
        self.assertIn("identical to English", out)

    def test_language_alias_token_covers_the_canonical_folder_language(self):
        # values-tl checks as the canonical Filipino language (fil); a `tl key` exemption must reach it.
        text = self.PT_OK.replace('<item quantity="many">%d itens</item>', '').replace(
            '<string name="tap">Toque em <b>Permitir</b> para continuar</string>',
            '<string name="tap">Tap <b>Allow</b> to continue</string>')
        code, out = run({"values-tl": text}, allow="tl tap\n")
        self.assertEqual(code, 0, out)
        code, out = run({"values-tl": text})
        self.assertEqual(code, 1, out)
        self.assertIn("identical to English", out)

    def test_malformed_and_unknown_allowlist_entries_fail_validation(self):
        cases = [
            ("values-pt-rBR places extra\n", "2 tokens"),
            ("values-pt-rBR\n", "expected '<locale> <key>'"),
            ("values-pt_br places\n", "invalid resource folder"),
            ("values-night places\n", "invalid resource folder"),
            ("values-xx places\n", "unknown language"),
            ("values-foo places\n", "unknown language"),
            ("xx places\n", "unknown locale token"),
            ("* places\n", "wildcard"),
        ]
        for line, needle in cases:
            with self.subTest(line=line):
                code, out = run({"values-ru": GOOD_RU}, allow=line)
                self.assertEqual(code, 1, out)
                self.assertIn("allowlist:", out)
                self.assertIn(needle, out)


if __name__ == "__main__":
    unittest.main()
