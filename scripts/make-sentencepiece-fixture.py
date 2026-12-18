#!/usr/bin/env python3
"""Regenerate the SentencePiece unit-test fixture: a small unigram vocabulary with the same settings as
Firefox Translations vocabularies (nmt_nfkc normalization, byte fallback, `</s>` = 0, `<unk>` = 1, a
user-defined symbol), and the ids and decoded text the reference `sentencepiece` gives for tricky inputs.

usage: make-sentencepiece-fixture.py    (needs the `sentencepiece` package)
"""
import io
from pathlib import Path

import sentencepiece as spm

OUT = Path(__file__).resolve().parents[1] / "app/src/test/resources/translation"
TRAINING = """\
Translate the text on this screen and keep it where it was.
The quick brown fox jumps over the lazy dog near the river bank.
Open settings to choose which languages are installed on the phone.
Your bookmarks, passwords and history stay on this device.
Die Übersetzung läuft vollständig auf dem Telefon, ohne Netzwerk.
Bitte wählen Sie eine Sprache aus der Liste unten aus.
Straßen, Brücken und Plätze werden in der Stadt erneuert.
Eine kurze Nachricht: Das Update wird heute Abend installiert.
Перевод выполняется прямо на телефоне, без отправки текста.
Выберите язык и нажмите кнопку, чтобы продолжить.
Закладки, пароли и история остаются на этом устройстве.
この画面のテキストを翻訳します。
設定から言語を選んでください。
Les signets et les mots de passe restent sur cet appareil.
El texto se traduce en el teléfono sin conexión a la red.
Numbers like 2026, 3.14 and 1,000 appear in many interfaces.
Click OK to continue, or Cancel to go back to the previous page.
"""
CASES = [
    "Translate the text on this screen.",
    "  Leading, trailing   and   repeated spaces  ",
    "Tabs\tand no-break spaces",
    "Ｆｕｌｌｗｉｄｔｈ ＡＢＣ １２３ and ｶﾀｶﾅ",
    "Ligatures ﬁ ﬀ, fractions ½, circled ① and ™",
    "Combining é versus é",
    "Übersetzung läuft auf dem Telefon.",
    "Перевод на телефоне.",
    "この画面を翻訳します。",
    "Unseen scripts: 한국어 العربية ไทย Ελληνικά",
    "Emoji 😀 and 👍🏽 fall back to bytes",
    "__source__ marks the source",
    "zero​width‍joiner",
    "x",
    " ",
    "",
]


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    model = io.BytesIO()
    spm.SentencePieceTrainer.train(
        sentence_iterator=iter(TRAINING.splitlines() * 4), model_writer=model, model_type="unigram",
        vocab_size=400, character_coverage=0.98, normalization_rule_name="nmt_nfkc", byte_fallback=True,
        user_defined_symbols=["__source__"], eos_id=0, unk_id=1, bos_id=-1, pad_id=-1,
        hard_vocab_limit=False, minloglevel=2, num_threads=1, seed_sentencepiece_size=1000,
    )
    (OUT / "test-vocab.spm").write_bytes(model.getvalue())
    sp = spm.SentencePieceProcessor(model_proto=model.getvalue())
    lines = ["# hex(UTF-8 input)\tids\tdecoded, as hex(UTF-8)"]
    for case in CASES:
        ids = sp.encode(case)
        lines.append("\t".join([case.encode().hex(), " ".join(map(str, ids)), sp.decode(ids).encode().hex()]))
    (OUT / "test-vocab-goldens.tsv").write_text("\n".join(lines) + "\n")
    print(f"{len(model.getvalue())} bytes, {sp.get_piece_size()} pieces, {len(CASES)} cases")


if __name__ == "__main__":
    main()
