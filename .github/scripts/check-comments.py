#!/usr/bin/env python3
"""Refuses comments in this fork's own code that tell history, excuse a problem, divide a file, keep
old code or repeat the line below them.

    python3 .github/scripts/check-comments.py    one line for each bad comment; exit 1 if any

Only comments the fork added or changed since UPSTREAM are read, never FUTO's own. After merging
upstream, set UPSTREAM to the FUTO commit that was merged.
"""
import re
import subprocess
import sys

UPSTREAM = "7d61ab4132cfcbb7aa713190d934f0125dc38b03"
KINDS = {
    "//": ("kt", "java", "gradle", "cpp", "c", "h"),
    "#": ("py", "yml", "txt", "sh"),
    "<!--": ("xml",),
}
# Third-party code, whose comments come with it.
VENDORED = ":(exclude)native/jni/src/ggml"

HISTORY = re.compile(
    r"\b(?:previously|formerly|originally|no longer needed|as before|as requested|"
    r"(?:was|were|has been|have been) (?:added|renamed|rewritten|removed|moved|replaced|changed|refactored)|"
    r"moved (?:here )?from|the old (?:code|version|way|behaviou?r)|"
    r"(?:which|that|it|they|this|there|code|app|build|test) used to|"
    r"(?:live|personal)-\d+|builds? \d+)\b", re.I)
EXCUSE = re.compile(
    r"\b(?:TODO|FIXME|HACK|XXX)\b|"
    r"(?i:\b(?:work-?arounds?|for now|temporar(?:y|ily)|quick fix|hacky|kludge|band-?aid|not ideal|ideally|"
    r"not sure why|for some reason|just in case|better than (?:a crash|nothing))\b)")
DIVIDER = re.compile(r"([-=*~#_])\1{3,}|[─═]{2,}")
CODE = re.compile(
    r"^(?:(?:val|var|private|fun|import|return|final|static)\b.*(?:[=;{(]|\)$)|(?:if|for|while) ?\(.*\) ?\{?$|"
    r"[\w.]+(?:\(.*\)| [+-]?= .+);$|</?[a-z][^>]*>$)")
DIRECTIVE = re.compile(r"noinspection|noqa|shellcheck |^cost:")
LINK = re.compile(r"https?://\w")
STOP = set("a an and as at be by each for from in into is it its of on or that the their them then this to we when "
           "where which with will you your every all".split())

ADVICE = {
    "history": "tells what the code was, which git keeps: say what holds now, or delete it",
    "excuse": "excuses the code under it: fix what makes it necessary, or link the outside cause",
    "divider": "divides the file: give the section its own function or file",
    "dead code": "is code switched off: delete it, git keeps it",
    "restates": "says what the next line says: delete it",
}


def git(*args):
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True, errors="replace").stdout


def own_lines(mark):
    """{path: the line numbers the fork added or changed}"""
    specs = [f"*.{end}" for end in KINDS[mark]]
    diff = git("-c", "core.quotePath=false", "diff", "-U0", "--no-ext-diff", "--no-color", "--ignore-submodules",
               "--src-prefix=a/", "--dst-prefix=b/", UPSTREAM, "--", *specs, VENDORED)
    own, path = {}, None
    for line in diff.splitlines():
        if line.startswith("+++ "):
            path = line[6:] if line.startswith("+++ b/") else None
        elif path and (m := re.match(r"@@ -\S+ \+(\d+)(?:,(\d+))? @@", line)):
            first, count = int(m[1]), int(m[2] or 1)
            own.setdefault(path, set()).update(range(first, first + count))
    return own


def trailing(line, mark):
    """The comment after code on its line. A mark inside a quoted string is no comment."""
    for m in re.finditer(r"\s" + mark + r"\s", line):
        if line[:m.start()].count('"') % 2 == 0:
            return line[m.end():]
    return None


def comments(text, mark):
    """Each comment as (its first line number, its lines, the code line after it or None)."""
    opening = {"//": ("/*", "*/"), "<!--": ("<!--", "-->")}.get(mark)
    block, start, closing = [], 0, None
    for i, line in enumerate([*text.split("\n"), ""], 1):
        s, is_comment = line.strip(), False
        if closing:
            is_comment = True
            if closing in s:
                closing = None
        elif opening and s.startswith(opening[0]):
            is_comment = True
            if opening[1] not in s:
                closing = opening[1]
        elif mark != "<!--" and s.startswith(mark) and not s.startswith("#!"):
            is_comment = True
        if is_comment:
            start = start if block else i
            block.append(re.sub(r"^(?:/\*+|\*+/|\*|//+|#(?!#)|<!--)\s?|\s*(?:\*+/|-->)$", "", s).strip())
            continue
        if block:
            yield start, block, s or None
            block = []
        if mark != "<!--" and (after := trailing(line, mark)):
            yield i, [after.strip()], None


def words(text):
    parts = re.findall(r"[a-z]+", re.sub(r"([a-z])([A-Z])", r"\1 \2", text).lower())
    return {re.sub(r"(?:ing|ed|es|s|e)$", "", w) for w in parts if len(w) > 1 and w not in STOP}


def faults(block, code):
    """Each fault as (line within the comment, its name, the words it was found in)."""
    said = " ".join(block)
    if DIRECTIVE.search(said):
        return
    for name, pattern in (("history", HISTORY), ("excuse", EXCUSE), ("divider", DIVIDER)):
        if name == "excuse" and LINK.search(said):
            continue
        if m := pattern.search(said):
            yield "\n".join(block)[:m.start()].count("\n"), name, m.group()
    for n, line in enumerate(block):
        if CODE.match(line):
            yield n, "dead code", line
    if code and len(block) == 1 and 2 <= len(words(said)) and words(said) <= words(code):
        yield 0, "restates", said


def main():
    if subprocess.run(["git", "cat-file", "-e", UPSTREAM + "^{commit}"], capture_output=True).returncode:
        git("fetch", "--quiet", "--depth=1", "origin", UPSTREAM)
    read = found = 0
    for mark in KINDS:
        for path, own in own_lines(mark).items():
            with open(path, errors="replace") as f:
                text = f.read()
            for start, block, code in comments(text, mark):
                if own.isdisjoint(range(start, start + len(block))):
                    continue
                read += 1
                for n, name, at in faults(block, code):
                    if start + n not in own:
                        continue
                    found += 1
                    print(f'{path}:{start + n}: {name} ("{at}"): the comment {ADVICE[name]}')
    print(f"{found} bad of {read} comments in the fork's own code")
    return 1 if found or not read else 0


if __name__ == "__main__":
    sys.exit(main())
