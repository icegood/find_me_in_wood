---
name: add-ui-string
description: Add or change a user-visible UI string in find me in wood, the l10n way (edit scripts/l10n/<module>.<lang>.txt for every language, then run the generator). Use when adding, renaming or translating any text shown in the app, or when editing strings.xml.
---

# Add a UI string

Never edit the generated `res/values*/strings.xml` by hand.

1. Add the key to the English source `scripts/l10n/<module>.en.txt` (`app` or `map`
   for `feature/map`).
   - `key=value` is a translatable string.
   - `key!=value` is not translatable (English only).
   - `key[]=a|b` is a string array.
2. Add the same key, with the same placeholders, to every `<module>.<lang>.txt` file.
   Use a real translation; don't copy English into other languages unless it is a
   proper name or a technical term.
3. Run the generator from the repo root: `python3 scripts/l10n/gen.py`.
   It fails if any language is missing a key or has different placeholders. Fix the
   file it names and rerun.
4. Check the generated diff in `res/values*/strings.xml` shows only your change.

Then run the `verify-before-push` skill's build before pushing.
