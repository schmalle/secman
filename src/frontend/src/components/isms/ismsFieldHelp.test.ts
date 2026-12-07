import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';

/**
 * Every ISMS form control explains itself on mouse-over. Source scan because Node cannot render
 * JSX: a `Field` carries `help` (and covers the controls inside it), anything else carries `title`.
 */

const dir = new URL('./', import.meta.url);
const files = readdirSync(dir).filter((name) => name.endsWith('.tsx') && name !== 'IsmsShared.tsx');

/** The opening tag starting at `from`; a `>` inside `{...}` (arrow functions) does not end it. */
function openingTag(source: string, from: number): string {
  let depth = 0;
  for (let i = from; i < source.length; i++) {
    if (source[i] === '{') depth++;
    else if (source[i] === '}') depth--;
    else if (source[i] === '>' && depth === 0) return source.slice(from, i + 1);
  }
  return source.slice(from);
}

function tags(source: string, names: string): string[] {
  return [...source.matchAll(new RegExp(`<(?:${names})(?![\\w<])`, 'g'))]
    // Resume after the match so the `>` of `<SelectInput<string>` is not read as the end of the tag.
    .map((match) => match[0] + openingTag(source, match.index + match[0].length));
}

const missing = (file: string, found: string[], attribute: RegExp) =>
  found.filter((tag) => !attribute.test(tag)).map((tag) => `${file}: ${tag.slice(0, 90)}`);

test('every ISMS form field has a mouse-over explanation', () => {
  const offenders = files.flatMap((file) => {
    const source = readFileSync(new URL(file, dir), 'utf8');
    const outsideFields = source.replace(/<Field\b[\s\S]*?<\/Field>/g, '');
    return [
      ...missing(file, tags(source, 'Field|MultiPicker'), /\shelp=/),
      ...missing(file, tags(outsideFields, 'input|select|textarea|SelectInput(?:<string>)?'), /\stitle=/),
    ];
  });
  assert.deepEqual(offenders, []);
});
