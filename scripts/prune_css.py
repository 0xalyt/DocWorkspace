"""Remove CSS rules whose selectors are entirely unused.

A stylesheet that grows over several passes accumulates rules for components
that no longer exist. Deleting those by hand is error-prone: a selector is often
one line inside a comma list that also styles something live, and a media query
can become empty once its inner rules are gone.

This script walks the file, drops rules where *every* selector in the list is
dead, drops only the dead selectors from a mixed list, and removes media queries
that end up empty. It never touches @keyframes, @font-face or @import.

Usage:
    python scripts/prune_css.py <file.css> --classes home-hero,doc-card --dry-run
    python scripts/prune_css.py <file.css> --classes home-hero,doc-card

Exit status is 0 whether or not anything was removed; the summary says what
happened. Run with --dry-run first: the caller decides whether to keep it.
"""

from __future__ import annotations

import argparse
import re
import sys


def split_selectors(selector: str) -> list[str]:
    """Split on top-level commas only, so `:is(a, b)` stays in one piece."""
    parts: list[str] = []
    depth = 0
    current: list[str] = []
    for char in selector:
        if char in '([':
            depth += 1
        elif char in ')]':
            depth -= 1
        if char == ',' and depth == 0:
            parts.append(''.join(current))
            current = []
            continue
        current.append(char)
    if current:
        parts.append(''.join(current))
    return parts


def is_dead(selector: str, dead: set[str]) -> bool:
    """A selector is dead when every class it names is one of `dead`."""
    classes = re.findall(r'\.([A-Za-z_][\w-]*)', selector)
    if not classes:
        return False
    return all(name in dead for name in classes)


def prune(body: str, dead: set[str], stats: dict[str, int]) -> str:
    out: list[str] = []
    index = 0
    length = len(body)

    while index < length:
        open_brace = body.find('{', index)
        close_brace = body.find('}', index)

        # Nothing left to parse.
        if open_brace == -1:
            out.append(body[index:])
            break

        # A declaration block we are not inside: copy through.
        if close_brace != -1 and close_brace < open_brace:
            out.append(body[index:close_brace + 1])
            index = close_brace + 1
            continue

        prelude = body[index:open_brace]

        # Find this block's matching close brace.
        depth = 0
        cursor = open_brace
        while cursor < length:
            if body[cursor] == '{':
                depth += 1
            elif body[cursor] == '}':
                depth -= 1
                if depth == 0:
                    break
            cursor += 1
        inner = body[open_brace + 1:cursor]
        tail = body[cursor + 1:cursor + 2] if cursor + 1 < length else ''

        stripped = prelude.strip()
        at_rule = re.match(r'@(media|supports|container)\b', stripped)

        if at_rule:
            pruned = prune(inner, dead, stats)
            if pruned.strip():
                out.append(prelude + '{' + pruned + '}')
                out.append(tail)
            else:
                stats['at_rules'] += 1
            index = cursor + 1
            continue

        if stripped.startswith('@'):
            # @keyframes, @font-face, @import: keep verbatim.
            out.append(body[index:cursor + 1])
            index = cursor + 1
            continue

        selectors = split_selectors(prelude)
        kept = [s for s in selectors if not is_dead(s, dead)]
        if not kept:
            stats['rules'] += 1
            index = cursor + 1
            continue
        if len(kept) != len(selectors):
            stats['selectors'] += len(selectors) - len(kept)
            out.append(', '.join(s.strip() for s in kept) + ' {' + inner + '}')
        else:
            out.append(body[index:cursor + 1])
        index = cursor + 1

    return ''.join(out)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('path')
    parser.add_argument('--classes', required=True, help='comma-separated class names')
    parser.add_argument('--dry-run', action='store_true')
    args = parser.parse_args()

    dead = {name.strip().lstrip('.') for name in args.classes.split(',') if name.strip()}
    with open(args.path, encoding='utf-8') as handle:
        original = handle.read()

    stats = {'rules': 0, 'selectors': 0, 'at_rules': 0}
    pruned = prune(original, dead, stats)

    # Collapse the blank lines left behind by removed rules.
    pruned = re.sub(r'\n{3,}', '\n\n', pruned)

    before = len(original.splitlines())
    after = len(pruned.splitlines())
    print(
        f'{args.path}: {stats["rules"]} rules, {stats["selectors"]} selectors, '
        f'{stats["at_rules"]} empty at-rules removed; {before} -> {after} lines'
    )
    if not args.dry_run:
        with open(args.path, 'w', encoding='utf-8', newline='\n') as handle:
            handle.write(pruned)
    return 0


if __name__ == '__main__':
    sys.exit(main())
