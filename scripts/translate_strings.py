#!/usr/bin/env python3
"""
VibeDroid localization helper.

Parses the reference English strings (app/src/main/res/values/strings.xml), finds
missing keys in every app/src/main/res/values-*/strings.xml and translates them.
Only the standard library is used, so the script runs anywhere Python 3.9+ is
available and never needs a paid API key.

Supported providers
-------------------
mymemory      Free public MyMemory API (default, no key). Optional e-mail via
              MYMEMORY_EMAIL env var raises the daily quota.
libretranslate  Any LibreTranslate instance: LIBRETRANSLATE_URL (+ LIBRETRANSLATE_API_KEY).
openai        Any OpenAI-compatible /chat/completions endpoint:
              OPENAI_API_KEY, OPENAI_BASE_URL, OPENAI_MODEL.

Usage
-----
    python3 scripts/translate_strings.py                 # fill missing keys in all locales
    python3 scripts/translate_strings.py --langs de,es   # only some locales
    python3 scripts/translate_strings.py --force         # retranslate every key
    python3 scripts/translate_strings.py --check         # verify key/placeholder parity
    python3 scripts/translate_strings.py --dry-run       # print what would be translated
    python3 scripts/translate_strings.py --provider openai --langs ru

Placeholders (%1$s, %2$d, %%, \\n, \\t), XML entities and Android escaping are
preserved. Untouched lines of existing locale files are kept byte-for-byte;
missing keys are inserted right before </resources> in reference order.
"""

from __future__ import annotations

import argparse
import hashlib
import html
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from collections import OrderedDict
from pathlib import Path
from xml.sax.saxutils import escape as xml_escape

ROOT = Path(__file__).resolve().parent.parent
RES_DIR = ROOT / "app" / "src" / "main" / "res"
REFERENCE_FILE = RES_DIR / "values" / "strings.xml"

# values-* directory -> (BCP-47 tag, English name used in AI prompts)
LOCALES: "OrderedDict[str, tuple[str, str]]" = OrderedDict(
    [
        ("ru", ("ru", "Russian")),
        ("uk", ("uk", "Ukrainian")),
        ("zh-rCN", ("zh-CN", "Simplified Chinese")),
        ("es", ("es", "Spanish")),
        ("pt-rBR", ("pt-BR", "Brazilian Portuguese")),
        ("de", ("de", "German")),
    ]
)

CACHE_FILE = Path(__file__).resolve().parent / ".translation_cache.json"

PLACEHOLDER_RE = re.compile(
    r"%(?:\d+\$)?[-+#0,(]*\d*(?:\.\d+)?[sdfuxXeEgGc@]|%%|\\n|\\t"
)
TOKEN_RE = re.compile(r"\{\{\s*PH(\d+)\s*\}\}")
STRING_LINE_RE = r'(<string\s+name="{key}"[^>]*>)(.*?)(</string>)'


class TranslationError(RuntimeError):
    pass


# ---------------------------------------------------------------------------
# Android / XML string helpers
# ---------------------------------------------------------------------------


def parse_strings(path: Path) -> "OrderedDict[str, str]":
    """Return key -> decoded Android string value, preserving file order."""
    if not path.exists():
        return OrderedDict()
    try:
        tree = ET.parse(path)
    except ET.ParseError as exc:
        raise SystemExit(f"XML parse error in {path}: {exc}")
    result: "OrderedDict[str, str]" = OrderedDict()
    for node in tree.getroot().findall("string"):
        name = node.get("name")
        if not name:
            continue
        result[name] = node.text or ""
    return result


def normalize_source(value: str) -> str:
    r"""Turn Android-escaped source text into plain text before translation."""
    return value.replace(r"\'", "'").replace(r"\"", '"').replace(r"\\", "\\")


def android_escape(plain: str) -> str:
    r"""Escape plain text so aapt2 accepts it inside <string>...</string>."""
    out = []
    for ch in plain:
        if ch == "\\":
            out.append("\\\\")
        elif ch == "'":
            out.append("\\'")
        elif ch == '"':
            out.append('\\"')
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\t":
            out.append("\\t")
        else:
            out.append(ch)
    text = "".join(out)
    if text[:1] in ("@", "?"):
        text = "\\" + text
    return text


def to_xml_value(android_value: str) -> str:
    """XML-escape an Android-escaped value for writing into an XML text node."""
    return xml_escape(android_value, {'"': "&quot;"})


def protect(text: str) -> tuple[str, list[str]]:
    """Replace placeholders with {{PHn}} tokens; returns (text, originals)."""
    originals: list[str] = []

    def repl(match: re.Match[str]) -> str:
        originals.append(match.group(0))
        return "{{PH%d}}" % (len(originals) - 1)

    return PLACEHOLDER_RE.sub(repl, text), originals


def restore(text: str, originals: list[str]) -> str:
    def repl(match: re.Match[str]) -> str:
        idx = int(match.group(1))
        if idx >= len(originals):
            return match.group(0)
        return originals[idx]

    return TOKEN_RE.sub(repl, text)


def missing_tokens(translated: str, originals: list[str]) -> list[str]:
    found = [int(m.group(1)) for m in TOKEN_RE.finditer(translated)]
    return [originals[i] for i in range(len(originals)) if i not in found]


def chunk_text(text: str, limit: int = 450) -> list[str]:
    """Split long strings into <= limit character chunks at natural boundaries."""
    if len(text) <= limit:
        return [text]
    pieces: list[str] = []
    remaining = text
    while len(remaining) > limit:
        window = remaining[:limit]
        cut = -1
        for sep in ("\n", ". ", "! ", "? ", "; ", ", ", " "):
            pos = window.rfind(sep)
            if pos > limit // 3:
                cut = pos + len(sep)
                break
        if cut <= 0:
            cut = limit
        pieces.append(remaining[:cut].strip())
        remaining = remaining[cut:].strip()
    if remaining:
        pieces.append(remaining)
    return [p for p in pieces if p]


# ---------------------------------------------------------------------------
# Translation providers
# ---------------------------------------------------------------------------


def http_json(url: str, payload: dict | None = None, headers: dict | None = None, timeout: int = 40):
    data = None
    request_headers = {"User-Agent": "VibeDroid-Translator/1.0"}
    if headers:
        request_headers.update(headers)
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        request_headers.setdefault("Content-Type", "application/json")
    request = urllib.request.Request(url, data=data, headers=request_headers)
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            body = ""
            try:
                body = exc.read().decode("utf-8", "replace")[:300]
            except Exception:
                pass
            if exc.code in (429, 500, 502, 503, 504) and attempt < 3:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise TranslationError(f"HTTP {exc.code} from {url}: {body}") from exc
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, OSError, ValueError) as exc:
            # RemoteDisconnected / ConnectionResetError are HTTPException subclasses
            # of OSError in some Python versions; catch broadly and retry.
            if attempt < 3:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise TranslationError(f"Request to {url} failed: {exc}") from exc
        except Exception as exc:  # http.client.HTTPException and friends
            import http.client

            if isinstance(exc, http.client.HTTPException) and attempt < 3:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise TranslationError(f"Request to {url} failed: {exc}") from exc
    raise TranslationError(f"Request to {url} failed after retries")


class MyMemoryProvider:
    name = "mymemory"

    def __init__(self, sleep_seconds: float = 0.35) -> None:
        self.sleep_seconds = sleep_seconds
        self.email = os.environ.get("MYMEMORY_EMAIL", "").strip()

    def translate(self, text: str, target_tag: str, target_name: str) -> str:
        parts = chunk_text(text)
        translated_parts = []
        for part in parts:
            translated_parts.append(self._translate_chunk(part, target_tag))
            if self.sleep_seconds:
                time.sleep(self.sleep_seconds)
        return " ".join(p.strip() for p in translated_parts if p.strip())

    def _translate_chunk(self, text: str, target_tag: str) -> str:
        params = {"q": text, "langpair": f"en|{target_tag}", "mt": "1"}
        if self.email:
            params["de"] = self.email
        url = "https://api.mymemory.translated.net/get?" + urllib.parse.urlencode(params)
        data = http_json(url)
        status = data.get("responseStatus")
        if status not in (200, "200"):
            raise TranslationError(
                f"MyMemory error {status}: {data.get('responseDetails')!r}. "
                "Daily quota may be exhausted; retry later, set MYMEMORY_EMAIL or use --provider openai."
            )
        translated = (data.get("responseData") or {}).get("translatedText") or ""
        if not translated or "MYMEMORY WARNING" in translated.upper():
            raise TranslationError(f"MyMemory returned no translation: {translated!r}")
        translated = html.unescape(translated)
        # Some engines add wrapping quotes around the whole sentence.
        if len(translated) > 1 and translated[0] == translated[-1] == '"' and '"' not in text:
            translated = translated[1:-1]
        return translated


class LibreTranslateProvider:
    name = "libretranslate"

    def __init__(self, sleep_seconds: float = 0.2) -> None:
        base = os.environ.get("LIBRETRANSLATE_URL", "").strip()
        if not base:
            raise TranslationError("LIBRETRANSLATE_URL is not set")
        self.url = base.rstrip("/") + "/translate"
        self.api_key = os.environ.get("LIBRETRANSLATE_API_KEY", "").strip()
        self.sleep_seconds = sleep_seconds

    def translate(self, text: str, target_tag: str, target_name: str) -> str:
        pieces = chunk_text(text, 1800)
        out = []
        for piece in pieces:
            payload = {
                "q": piece,
                "source": "en",
                "target": target_tag.split("-")[0],
                "format": "text",
            }
            if self.api_key:
                payload["api_key"] = self.api_key
            data = http_json(self.url, payload)
            translated = data.get("translatedText")
            if not translated:
                raise TranslationError(f"LibreTranslate error: {data}")
            out.append(translated)
            if self.sleep_seconds:
                time.sleep(self.sleep_seconds)
        return " ".join(out)


class OpenAICompatibleProvider:
    name = "openai"

    def __init__(self, sleep_seconds: float = 0.0) -> None:
        base = os.environ.get("OPENAI_BASE_URL", "https://api.openai.com/v1").strip().rstrip("/")
        self.url = base + "/chat/completions"
        self.api_key = os.environ.get("OPENAI_API_KEY", "").strip()
        self.model = os.environ.get("OPENAI_MODEL", "gpt-4o-mini").strip()
        if not self.api_key:
            raise TranslationError("OPENAI_API_KEY is not set")
        self.sleep_seconds = sleep_seconds

    def translate(self, text: str, target_tag: str, target_name: str) -> str:
        system = (
            f"You translate Android app UI strings from English into {target_name}. "
            "Keep the meaning short and natural for a mobile UI. "
            "Tokens like {{PH0}} are placeholders: copy them exactly, never translate, remove or reorder them. "
            "Do not add quotes or explanations. Return only the translated text."
        )
        payload = {
            "model": self.model,
            "temperature": 0.2,
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": text},
            ],
        }
        data = http_json(
            self.url,
            payload,
            headers={"Authorization": f"Bearer {self.api_key}"},
            timeout=90,
        )
        try:
            content = data["choices"][0]["message"]["content"]
        except (KeyError, IndexError, TypeError) as exc:
            raise TranslationError(f"Unexpected OpenAI-compatible response: {str(data)[:300]}") from exc
        content = content.strip()
        if len(content) > 1 and content[0] == content[-1] and content[0] in "\"'":
            content = content[1:-1]
        if self.sleep_seconds:
            time.sleep(self.sleep_seconds)
        return content


class CachedTranslator:
    def __init__(self, provider, cache_path: Path, use_cache: bool = True) -> None:
        self.provider = provider
        self.cache_path = cache_path
        self.use_cache = use_cache
        self.cache: dict[str, str] = {}
        if use_cache and cache_path.exists():
            try:
                self.cache = json.loads(cache_path.read_text("utf-8"))
            except Exception:
                self.cache = {}

    def _key(self, text: str, target_tag: str) -> str:
        raw = f"{self.provider.name}|{target_tag}|{text}".encode("utf-8")
        return hashlib.sha256(raw).hexdigest()

    def save(self) -> None:
        if not self.use_cache:
            return
        try:
            self.cache_path.write_text(json.dumps(self.cache, ensure_ascii=False, indent=1), "utf-8")
        except OSError:
            pass

    def translate_value(self, value: str, target_tag: str, target_name: str) -> str:
        """Translate one Android string value (stored form) and return stored form."""
        plain = normalize_source(value)
        protected, originals = protect(plain)
        cache_key = self._key(protected, target_tag)
        translated_protected = self.cache.get(cache_key) if self.use_cache else None
        if translated_protected is None:
            last_error: Exception | None = None
            for attempt in range(2):
                translated_protected = self.provider.translate(protected, target_tag, target_name)
                dropped = missing_tokens(translated_protected, originals)
                if not dropped:
                    break
                # Public engines sometimes drop tokens at the end of a sentence.
                # Append the dropped placeholders so every argument survives.
                missing_idx = [
                    i for i, token in enumerate(originals)
                    if token in dropped and translated_protected.count("{{PH%d}}" % i) == 0
                ]
                if attempt == 0:
                    translated_protected = translated_protected.rstrip() + " " + " ".join(
                        "{{PH%d}}" % i for i in missing_idx
                    )
                    # Tokens duplicated in originals (e.g. two %1$s) need the same count.
                    for i, token in enumerate(originals):
                        need = originals.count(token) - translated_protected.count("{{PH%d}}" % i)
                        if need > 0:
                            translated_protected += " " + " ".join(["{{PH%d}}" % i] * need)
                    break
                last_error = TranslationError(
                    "translator dropped placeholders " + ", ".join(missing_tokens(translated_protected, originals))
                )
            if translated_protected is None or missing_tokens(translated_protected, originals):
                raise last_error or TranslationError("translation failed")
            if self.use_cache:
                self.cache[cache_key] = translated_protected
        # Restore placeholders AFTER escaping everything else.
        escaped = android_escape(translated_protected)
        restored = restore(escaped, originals)
        if restored[:1] in ("@", "?"):
            restored = "\\" + restored
        for token in set(originals):
            if restored.count(token) < originals.count(token):
                raise TranslationError(f"placeholder {token!r} was lost during escaping")
        return restored


def make_provider(name: str, sleep_seconds: float):
    if name == "mymemory":
        return MyMemoryProvider(sleep_seconds)
    if name == "libretranslate":
        return LibreTranslateProvider(sleep_seconds)
    if name == "openai":
        return OpenAICompatibleProvider(sleep_seconds)
    raise SystemExit(f"Unknown provider: {name}")


# ---------------------------------------------------------------------------
# Locale file updating
# ---------------------------------------------------------------------------


def locale_file(directory: str) -> Path:
    return RES_DIR / f"values-{directory}" / "strings.xml"


def update_locale_file(path: Path, updates: "OrderedDict[str, str]", reference: "OrderedDict[str, str]", header_comment: str) -> None:
    """Insert/replace keys in a locale file, leaving other lines untouched."""
    if not path.exists():
        # Only write keys that actually have a translation. Untranslated keys must
        # stay absent so the next run can pick them up again.
        path.parent.mkdir(parents=True, exist_ok=True)
        lines = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>", f"    <!-- {header_comment} -->"]
        for key in reference:
            if key in updates:
                lines.append(f'    <string name="{key}">{to_xml_value(updates[key])}</string>')
        lines.append("</resources>")
        path.write_text("\n".join(lines) + "\n", "utf-8")
        return

    text = path.read_text("utf-8")
    for key, stored_value in updates.items():
        pattern = re.compile(STRING_LINE_RE.format(key=re.escape(key)), re.DOTALL)
        xml_value = to_xml_value(stored_value)
        new_text, count = pattern.subn(lambda m: m.group(1) + xml_value + m.group(3), text, count=1)
        if count:
            text = new_text

    remaining = [(k, v) for k, v in updates.items() if not re.search(
        STRING_LINE_RE.format(key=re.escape(k)), text, re.DOTALL
    )]
    if remaining:
        indent = "    "
        addition = "\n".join(
            f'{indent}<string name="{key}">{to_xml_value(value)}</string>' for key, value in remaining
        )
        close = text.rfind("</resources>")
        if close == -1:
            raise SystemExit(f"{path} has no closing </resources> tag")
        before = text[:close].rstrip()
        # Keep the comment style tidy: insert before the closing tag.
        text = before + "\n" + addition + "\n" + text[close:]

    ET.fromstring(text)  # validate the result before writing
    path.write_text(text, "utf-8")


# ---------------------------------------------------------------------------
# Check mode
# ---------------------------------------------------------------------------


def check_locales() -> int:
    reference = parse_strings(REFERENCE_FILE)
    ref_placeholders = {k: sorted(PLACEHOLDER_RE.findall(v)) for k, v in reference.items()}
    problems = 0
    print(f"Reference: {REFERENCE_FILE.relative_to(ROOT)} ({len(reference)} keys)")
    for directory, (tag, _) in LOCALES.items():
        path = locale_file(directory)
        values = parse_strings(path)
        missing = [k for k in reference if k not in values]
        extra = [k for k in values if k not in reference]
        empty = [k for k in reference if k in values and not values[k].strip()]
        bad_ph = []
        for key in reference:
            if key in values:
                target_ph = sorted(PLACEHOLDER_RE.findall(values[key]))
                if target_ph != ref_placeholders[key]:
                    bad_ph.append(key)
        status = "OK" if not (missing or extra or empty or bad_ph) else "FAIL"
        print(
            f"  values-{directory:<6} [{tag:<5}] {len(values):>3} keys  missing={len(missing)} "
            f"extra={len(extra)} empty={len(empty)} placeholder_mismatch={len(bad_ph)}  {status}"
        )
        for label, items in (("missing", missing), ("extra", extra), ("empty", empty), ("placeholder", bad_ph)):
            if items:
                problems += len(items)
                print(f"      {label}: {', '.join(items[:25])}{' …' if len(items) > 25 else ''}")
    return 1 if problems else 0


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------


def main() -> int:
    parser = argparse.ArgumentParser(description="Translate missing Android string resources in VibeDroid.")
    parser.add_argument("--provider", choices=["mymemory", "libretranslate", "openai"], default="mymemory",
                        help="translation backend (default: mymemory, free, no API key)")
    parser.add_argument("--langs", default="", help="comma separated locale directories from values-* (e.g. de,es,ru)")
    parser.add_argument("--force", action="store_true", help="retranslate every key, not only missing ones")
    parser.add_argument("--check", action="store_true", help="only verify key and placeholder parity")
    parser.add_argument("--dry-run", action="store_true", help="show keys that would be translated")
    parser.add_argument("--no-cache", action="store_true", help="disable scripts/.translation_cache.json")
    parser.add_argument("--sleep", type=float, default=None, help="delay between requests in seconds")
    parser.add_argument("--reference", default=str(REFERENCE_FILE), help="reference strings.xml")
    args = parser.parse_args()

    if args.check:
        return check_locales()

    ref_path = Path(args.reference).resolve()
    if not ref_path.exists():
        print(f"Reference file not found: {ref_path}", file=sys.stderr)
        return 2
    reference = parse_strings(ref_path)

    selected = [d.strip() for d in args.langs.split(",") if d.strip()] or list(LOCALES.keys())
    unknown = [d for d in selected if d not in LOCALES]
    if unknown:
        print(f"Unknown locales: {', '.join(unknown)}. Known: {', '.join(LOCALES)}", file=sys.stderr)
        return 2

    sleep_seconds = args.sleep
    if sleep_seconds is None:
        sleep_seconds = {"mymemory": 0.35, "libretranslate": 0.2, "openai": 0.0}[args.provider]

    provider = make_provider(args.provider, sleep_seconds)
    translator = CachedTranslator(provider, CACHE_FILE, use_cache=not args.no_cache)
    failures = 0

    try:
        for directory in selected:
            tag, name = LOCALES[directory]
            path = locale_file(directory)
            existing = parse_strings(path)
            todo: "OrderedDict[str, str]" = OrderedDict()
            for key, value in reference.items():
                current = existing.get(key)
                if args.force or current is None or not current.strip():
                    todo[key] = value

            if not todo:
                print(f"[{directory}] up to date ({len(existing)} keys)")
                continue

            print(f"[{directory}] {len(todo)} key(s) to translate from English to {name} ({tag})")
            if args.dry_run:
                for key in list(todo)[:30]:
                    print(f"    {key}: {todo[key]}")
                if len(todo) > 30:
                    print(f"    … and {len(todo) - 30} more")
                continue

            # An existing key with an empty value cannot be matched by the regex
            # replacement, so remove its line first and let the append path add it.
            for key in todo:
                if key in existing and not existing[key].strip():
                    text = path.read_text("utf-8")
                    text = re.sub(
                        rf'^\s*<string\s+name="{re.escape(key)}"[^>]*>\s*</string>\s*\n?',
                        "",
                        text,
                        flags=re.MULTILINE,
                    )
                    path.write_text(text, "utf-8")

            updates: "OrderedDict[str, str]" = OrderedDict()
            for index, (key, value) in enumerate(todo.items(), start=1):
                try:
                    # Plain strings without letters (e.g. "OK", "MCP") still need
                    # translating for some languages, so only skip empty values.
                    translated = translator.translate_value(value, tag, name)
                    updates[key] = translated
                    print(f"    [{index}/{len(todo)}] {key} -> {translated[:90]}")
                except TranslationError as exc:
                    failures += 1
                    print(f"    [{index}/{len(todo)}] {key} FAILED: {exc}", file=sys.stderr)
                    if "quota" in str(exc).lower():
                        raise
                if index % 20 == 0:
                    translator.save()
                    if updates:
                        update_locale_file(path, updates, reference, name)
                        updates = OrderedDict()

            translator.save()
            if updates:
                update_locale_file(path, updates, reference, name)
            print(f"[{directory}] written to {path.relative_to(ROOT)}")
    except TranslationError as exc:
        print(f"Fatal: {exc}", file=sys.stderr)
        translator.save()
        return 1

    if failures:
        print(f"Finished with {failures} failed key(s). Re-run the script to retry them.", file=sys.stderr)
        return 1
    print("Done.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
