#!/usr/bin/env python3
"""DDL coverage of the SQLancer YDB provider, measured against the YQL grammar.

Reads the ANTLR4 grammar of YQL (SQLv1Antlr4.g.in), lists the statements of `sql_stmt_core` and the constructs
inside the schema statements, and joins them with the hand-maintained mapping ddl-coverage.tsv, which says what the
provider generates. With --diff it also compares the constructs with ddl-grammar-snapshot.txt, so that a change of
the dialect is noticed. See docs/testing-ydb.md, "DDL coverage".

How constructs are derived (nothing below names a statement or an action of the grammar):
  * every alternative of `sql_stmt_core` is a construct `sql_stmt_core :: <statement rule>`;
  * the mapping marks the statements that are not schema statements `out-of-scope`; a rule is tracked if it is
    reachable from a statement in scope and not from an out-of-scope one (so `expr`, `select_stmt`, identifiers
    and the like are left out);
  * in a tracked rule with several alternatives every alternative is a construct; in a rule with one alternative
    the constructs are its optional parts `[...]` and the branches of its `( a | b )` groups.

Exit code: 0 fine, 1 the grammar differs from the snapshot (--diff) or a construct has no line in the mapping,
2 the grammar, the mapping or the snapshot could not be read or parsed.
"""

import argparse
import difflib
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
GRAMMAR_FILE = "yql/essentials/sql/v1/SQLv1Antlr4.g.in"
GRAMMAR_URL = "https://raw.githubusercontent.com/ydb-platform/ydb/{ref}/" + GRAMMAR_FILE
ROOT = "sql_stmt_core"
SEP = " :: "
STATUSES = ("covered", "partial", "not-generated", "out-of-scope")
GENERATED = ("covered", "partial")
# an optional one of these alone (a trailing comma) is not a construct
PUNCTUATION = {"COMMA", "SEMICOLON", "LPAREN", "RPAREN"}

TOKEN = re.compile(
    r"""(?P<skip>\s+|//[^\n]*|/\*.*?\*/)
      | (?P<tok>'(?:\\.|[^'\\])*'      # literal
              | \[(?:\\.|[^\]\\])*\]   # character set (lexer rules)
              | @\w+@                  # placeholder of the .g.in template (lexer rules)
              | ->|\.\.|[A-Za-z_]\w*|[:;|()?*+~.{}=,])""",
    re.S | re.X,
)


class GrammarError(Exception):
    pass


def tokenize(text):
    tokens, pos = [], 0
    while pos < len(text):
        m = TOKEN.match(text, pos)
        if not m:
            raise GrammarError("line %d: cannot tokenize %r" % (text.count("\n", 0, pos) + 1, text[pos:pos + 20]))
        if m.group("tok"):
            tokens.append(m.group("tok"))
        pos = m.end()
    return tokens


def is_rule(token):
    return token[0].islower()


def parse_rules(text):
    """Parser rules of the grammar: name -> alternatives.

    An alternative is a list of (atom, suffix); an atom is a token or, for a parenthesised group, a list of
    alternatives; the suffix is '', '?', '*' or '+'. Lexer rules, `grammar` and `options` are skipped.
    """
    rules, chunk, depth = {}, [], 0
    for token in tokenize(text):
        if token in "{}":
            depth += 1 if token == "{" else -1
            chunk = []  # `options { ... }` has no closing semicolon
        elif depth == 0 and token == ";":
            if len(chunk) > 2 and chunk[1] == ":" and is_rule(chunk[0]) and chunk[0] != "fragment":
                try:
                    rules[chunk[0]], rest = _alternatives(chunk, 2)
                except IndexError:
                    rest = None
                if rest != len(chunk):
                    raise GrammarError("rule %s: unsupported syntax" % chunk[0])
            chunk = []
        elif depth == 0:
            chunk.append(token)
    if ROOT not in rules:
        raise GrammarError("no rule %s in the grammar" % ROOT)
    return rules


def _alternatives(tokens, i):
    alts, seq = [], []
    while i < len(tokens) and tokens[i] != ")":
        token = tokens[i]
        if token == "|":
            alts.append(seq)
            seq = []
            i += 1
            continue
        if token == "(":
            atom, i = _alternatives(tokens, i + 1)
            if tokens[i] != ")":
                raise IndexError
        elif re.match(r"\w|'", token):
            atom = token
        else:
            # labels, actions, predicates, `~`, `.`: not used by the parser rules of this grammar
            raise GrammarError("unsupported token %r in a parser rule (%s ...)" % (token, " ".join(tokens[:3])))
        i += 1
        suffix = ""
        if i < len(tokens) and tokens[i] in ("?", "*", "+"):
            suffix = tokens[i]
            i += 1
        seq.append((atom, suffix))
    alts.append(seq)
    return alts, i


def render(alts):
    return " | ".join(" ".join(_render_atom(a) + s for a, s in seq) for seq in alts)


def _render_atom(atom):
    return atom if isinstance(atom, str) else "(" + render(atom) + ")"


def refs(alts):
    """Names of the rules mentioned anywhere in the alternatives."""
    found = set()
    for seq in alts:
        for atom, _ in seq:
            if isinstance(atom, str):
                if is_rule(atom):
                    found.add(atom)
            else:
                found |= refs(atom)
    return found


def features(alts):
    """Constructs of a rule body: ({name: rules the construct leads to}, rules that are always present)."""
    feats, required = {}, set()

    def add(name, where):
        feats.setdefault(name, set()).update(where)

    if len(alts) > 1:
        for seq in alts:
            add(render([seq]), refs([seq]))
        return feats, required
    for atom, suffix in alts[0]:
        if isinstance(atom, str):
            if suffix == "?" and atom not in PUNCTUATION:
                add("[%s]" % atom, refs([[(atom, "")]]))
            elif is_rule(atom):
                required.add(atom)
        elif len(atom) > 1:
            for seq in atom:
                add(("[%s]" if suffix == "?" else "%s") % render([seq]), refs([seq]))
        elif suffix == "?":
            if not all(isinstance(a, str) and a in PUNCTUATION for a, _ in atom[0]):
                add("[%s]" % render(atom), refs(atom))
        else:
            sub, sub_required = features(atom)
            for name, where in sub.items():
                add(name, where)
            required |= sub_required
    return feats, required


def extract(rules, out_of_scope):
    """Tracked rules in a stable order: name -> (body text, features, required rules).

    out_of_scope: names of the constructs of ROOT that are not schema statements.
    """
    def reach(start):
        seen, todo = set(), list(start)
        while todo:
            name = todo.pop()
            # the statement list itself is the boundary: blocks (DO, IF, FOR) contain any statement
            if name in seen or name == ROOT or name not in rules:
                continue
            seen.add(name)
            todo.extend(refs(rules[name]))
        return seen

    statements, _ = features(rules[ROOT])
    inside = [n for s, where in statements.items() if s not in out_of_scope for n in sorted(where)]
    outside = [n for s, where in statements.items() if s in out_of_scope for n in where]
    tracked = reach(inside) - reach(outside)
    return {name: (render(rules[name]),) + features(rules[name]) for name in [ROOT] + sorted(tracked)}


def snapshot_lines(model):
    lines = []
    for name, (body, feats, _) in model.items():
        lines.append(name + "\t" + body)
        lines.extend(name + SEP + feat for feat in feats)
    return lines


def diff(old_lines, new_lines):
    """-> (added constructs, removed constructs, changed rules as (name, old body, new body))."""
    def split(lines):
        bodies, constructs = {}, []
        for line in lines:
            if line.strip() and not line.startswith("#"):
                if "\t" in line:
                    name, body = line.split("\t", 1)
                    bodies[name] = body
                else:
                    constructs.append(line)
        return bodies, constructs

    old_bodies, old_constructs = split(old_lines)
    new_bodies, new_constructs = split(new_lines)
    added = [c for c in new_constructs if c not in set(old_constructs)]
    removed = [c for c in old_constructs if c not in set(new_constructs)]
    added += ["rule " + n for n in new_bodies if n not in old_bodies]
    removed += ["rule " + n for n in old_bodies if n not in new_bodies]
    changed = [(n, old_bodies[n], b) for n, b in new_bodies.items() if n in old_bodies and old_bodies[n] != b]
    return added, removed, changed


def read_mapping(path):
    """construct -> (status, generator, note) from the tab-separated mapping."""
    mapping = {}
    for nr, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        fields = [f.strip() for f in line.split("\t")] + ["", "", ""]
        if fields[1] not in STATUSES:
            raise SystemExit("%s:%d: status must be one of %s" % (path, nr, ", ".join(STATUSES)))
        if fields[0] in mapping:
            raise SystemExit("%s:%d: duplicate construct %s" % (path, nr, fields[0]))
        mapping[fields[0]] = tuple(fields[1:4])
    return mapping


def out_of_scope_statements(mapping):
    return {c[len(ROOT + SEP):] for c, e in mapping.items() if c.startswith(ROOT + SEP) and e[0] == "out-of-scope"}


def coverage(model, mapping):
    """-> (rows of live constructs, inherited constructs, missing from the mapping, stale mapping lines).

    A rule is live when it is reached from ROOT through constructs mapped as covered or partial: its constructs
    need a line in the mapping. The constructs of the other rules sit under something that is not generated at
    all and inherit that.
    """
    rows, missing, live, todo = [], [], set(), [ROOT]
    while todo:
        name = todo.pop(0)
        if name in live or name not in model:
            continue
        live.add(name)
        _, feats, required = model[name]
        todo.extend(sorted(required))
        for feat, where in feats.items():
            construct = name + SEP + feat
            entry = mapping.get(construct)
            if entry is None:
                missing.append(construct)
                entry = ("MISSING", "", "no line in the mapping")
            elif entry[0] in GENERATED:
                todo.extend(sorted(where))
            rows.append((construct,) + entry)
    inherited = [n + SEP + f for n, (_, feats, _) in model.items() if n not in live for f in feats]
    known = {n + SEP + f for n, (_, feats, _) in model.items() for f in feats}
    stale = [c for c in mapping if c not in known]
    return rows, inherited, missing, stale


def report(model, mapping, source):
    rows, inherited, _, _ = coverage(model, mapping)

    def table(selected):
        out = ["| construct | status | generator | note |", "|---|---|---|---|"]
        for construct, status, generator, note in selected:
            out.append("| `%s` | %s | %s | %s |" % (construct.replace("|", "\\|"), status, generator, note))
        return out

    def counts(selected):
        return ", ".join("%s %d" % (s, sum(1 for r in selected if r[1] == s))
                         for s in ("covered", "partial", "not-generated", "MISSING") if any(r[1] == s for r in selected))

    statements = [r for r in rows if r[0].startswith(ROOT + SEP) and r[1] != "out-of-scope"]
    skipped = [r[0][len(ROOT + SEP):] for r in rows if r[1] == "out-of-scope"]
    inner = [r for r in rows if not r[0].startswith(ROOT + SEP)]
    out = ["# DDL coverage of the SQLancer YDB provider", "", "Grammar: %s." % source, ""]
    out += ["## Counts", ""]
    out += ["- Schema statements (%d): %s." % (len(statements), counts(statements))]
    out += ["- Constructs inside the generated statements (%d): %s." % (len(inner), counts(inner))]
    out += ["- Constructs under statements and clauses that are not generated: %d (listed in the snapshot)."
            % len(inherited)]
    out += ["- Statements out of scope (%d): %s." % (len(skipped), ", ".join(skipped)), ""]
    out += ["## Statements", ""] + table(statements) + [""]
    out += ["## Constructs inside the generated statements", ""] + table(inner) + [""]
    return "\n".join(out)


def load_grammar(args):
    """-> (text, description of the source)."""
    try:
        if args.repo:
            spec = "%s:%s" % (args.ref, GRAMMAR_FILE)
            text = subprocess.run(["git", "-C", args.repo, "show", spec], check=True, capture_output=True).stdout
            return text.decode("utf-8"), "`%s` at `%s` of a local clone" % (GRAMMAR_FILE, args.ref)
        location = args.grammar or GRAMMAR_URL.format(ref=args.ref)
        if re.match(r"https?://", location):
            with urllib.request.urlopen(location, timeout=60) as response:
                return response.read().decode("utf-8"), location
        return Path(location).read_text(encoding="utf-8"), "`%s`" % Path(location).name
    except (OSError, subprocess.CalledProcessError) as e:
        detail = e.stderr.decode().strip() if isinstance(e, subprocess.CalledProcessError) else e
        raise GrammarError("cannot read the grammar: %s" % detail)


def self_test():
    grammar = r"""
        grammar T; options { language = Cpp; }
        // a comment with ; and |
        sql_stmt_core: select_stmt | create_table_stmt | alter_table_stmt | drop_view_stmt;
        select_stmt: SELECT expr FROM table_ref;  /* shared: ; */
        expr: ID | expr PLUS expr;
        table_ref: ID;
        create_table_stmt: CREATE (OR REPLACE)? (TABLE | TEMP TABLE) (IF NOT EXISTS)? table_ref
            LPAREN entry (COMMA entry)* COMMA? RPAREN with_settings? (AS select_stmt)?;
        entry: column | INDEX ID (GLOBAL | LOCAL)?;
        column: ID ID (DEFAULT expr)?;
        with_settings: WITH LPAREN ID EQUALS expr RPAREN;
        alter_table_stmt: ALTER TABLE table_ref action (COMMA action)*;
        action: ADD column | DROP COLUMN? ID;
        drop_view_stmt: DROP VIEW (IF EXISTS)? table_ref;
        SEMI: ';'; QUOTE: '\''; fragment X: [a-z;] ~('\n') @PLACEHOLDER@; WS: ' ' -> channel(HIDDEN);
    """
    rules = parse_rules(grammar)
    assert list(rules) == ["sql_stmt_core", "select_stmt", "expr", "table_ref", "create_table_stmt", "entry",
                           "column", "with_settings", "alter_table_stmt", "action", "drop_view_stmt"], list(rules)
    assert render(rules["action"]) == "ADD column | DROP COLUMN? ID"
    feats, required = features(rules["create_table_stmt"])
    assert list(feats) == ["[OR REPLACE]", "TABLE", "TEMP TABLE", "[IF NOT EXISTS]", "[with_settings]",
                           "[AS select_stmt]"], list(feats)
    assert required == {"table_ref", "entry"} and feats["[AS select_stmt]"] == {"select_stmt"}
    assert list(features(rules["entry"])[0]) == ["column", "INDEX ID (GLOBAL | LOCAL)?"]
    for bad in ("sql_stmt_core: a=b;", "sql_stmt_core: (a;", "other: A;", "sql_stmt_core: A ?? ;"):
        try:
            parse_rules(bad)
            raise AssertionError("accepted " + bad)
        except GrammarError:
            pass

    model = extract(rules, {"select_stmt"})
    # expr, table_ref and select_stmt are reachable from the out-of-scope statement: not tracked
    assert list(model) == ["sql_stmt_core", "action", "alter_table_stmt", "column", "create_table_stmt",
                           "drop_view_stmt", "entry", "with_settings"], list(model)
    mapping = {
        "sql_stmt_core :: select_stmt": ("out-of-scope", "", ""),
        "sql_stmt_core :: create_table_stmt": ("partial", "G", ""),
        "sql_stmt_core :: alter_table_stmt": ("not-generated", "", ""),
        "sql_stmt_core :: drop_view_stmt": ("not-generated", "", ""),
        "create_table_stmt :: TABLE": ("covered", "G", ""),
        "create_table_stmt :: [with_settings]": ("covered", "G", ""),
        "entry :: column": ("covered", "G", ""),
        "gone :: X": ("covered", "", ""),
    }
    rows, inherited, missing, stale = coverage(model, mapping)
    # live: create_table_stmt and, through it, entry and column; alter_table_stmt and action are inherited
    assert missing == ["create_table_stmt :: [OR REPLACE]", "create_table_stmt :: TEMP TABLE",
                       "create_table_stmt :: [IF NOT EXISTS]", "create_table_stmt :: [AS select_stmt]",
                       "entry :: INDEX ID (GLOBAL | LOCAL)?", "column :: [DEFAULT expr]"], missing
    assert inherited == ["action :: ADD column", "action :: DROP COLUMN? ID", "drop_view_stmt :: [IF EXISTS]"]
    assert stale == ["gone :: X"] and len(rows) == 13
    assert "| `entry :: INDEX ID (GLOBAL \\| LOCAL)?` | MISSING |" in report(model, mapping, "fixture")
    assert out_of_scope_statements(mapping) == {"select_stmt"}

    old = snapshot_lines(model)
    assert diff(["# comment", ""] + old, old) == ([], [], [])
    changed = grammar.replace("| drop_view_stmt;", "| drop_view_stmt | truncate_stmt;\n truncate_stmt: TRUNCATE ID;")
    changed = changed.replace("DROP COLUMN? ID", "DROP COLUMN? ID | RENAME TO ID").replace("(IF EXISTS)? ", "")
    changed = changed.replace("WITH LPAREN ID", "WITH LPAREN ID COLON ID")
    added, removed, modified = diff(old, snapshot_lines(extract(parse_rules(changed), {"select_stmt"})))
    assert added == ["sql_stmt_core :: truncate_stmt", "action :: RENAME TO ID", "rule truncate_stmt"], added
    assert removed == ["drop_view_stmt :: [IF EXISTS]"], removed
    assert [m[0] for m in modified] == ["sql_stmt_core", "action", "drop_view_stmt", "with_settings"], modified
    print("self-test passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--grammar", metavar="PATH|URL", help="the grammar file; default: fetched from GitHub")
    parser.add_argument("--repo", metavar="PATH", help="a local clone of ydb: the grammar is read with git show")
    parser.add_argument("--ref", default="main", help="git ref of ydb-platform/ydb or of --repo (default: main)")
    parser.add_argument("--mapping", default=HERE / "ddl-coverage.tsv", help="default: next to the script")
    parser.add_argument("--snapshot", default=HERE / "ddl-grammar-snapshot.txt", help="default: next to the script")
    parser.add_argument("--diff", action="store_true", help="compare the grammar with the snapshot")
    parser.add_argument("--update-snapshot", action="store_true", help="write the snapshot")
    parser.add_argument("--out", metavar="FILE", help="write the report here instead of stdout")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    try:
        mapping = read_mapping(args.mapping)
        old_lines = Path(args.snapshot).read_text(encoding="utf-8").splitlines() if args.diff else []
        text, source = load_grammar(args)
        model = extract(parse_rules(text), out_of_scope_statements(mapping))
    except (GrammarError, OSError) as e:
        print("error: %s" % e, file=sys.stderr)
        return 2
    lines = snapshot_lines(model)
    failed = False

    if args.diff:
        added, removed, changed = diff(old_lines, lines)
        failed = bool(added or removed or changed)
        print("Grammar (%s) against the snapshot: %d added, %d removed, %d changed"
              % (source, len(added), len(removed), len(changed)))
        for construct in added:
            print("+ " + construct)
        for construct in removed:
            print("- " + construct)
        for name, old, new in changed:
            if len(old) + len(new) > 400:  # a long list of alternatives: only the tokens that differ
                delta = [t for t in difflib.ndiff(old.split(), new.split()) if t[0] in "+-"]
                print("~ rule %s: %s" % (name, " ".join(t[0] + t[2:] for t in delta)))
            else:
                print("~ rule %s\n    was: %s\n    now: %s" % (name, old, new))
    if args.update_snapshot:
        header = "# Generated by scripts/ydb/ddl-coverage.py --update-snapshot; do not edit.\n"
        Path(args.snapshot).write_text(header + "\n".join(lines) + "\n", encoding="utf-8")
        print("snapshot written: %d lines" % len(lines), file=sys.stderr)
        failed = False
    if args.out:
        Path(args.out).write_text(report(model, mapping, source) + "\n", encoding="utf-8")
    elif not args.diff and not args.update_snapshot:
        print(report(model, mapping, source))

    _, _, missing, stale = coverage(model, mapping)
    for construct in missing:
        print("not in the mapping: " + construct, file=sys.stderr)
    for construct in stale:
        print("warning: in the mapping, not in the grammar: " + construct, file=sys.stderr)
    return 1 if failed or missing else 0


if __name__ == "__main__":
    sys.exit(main())
