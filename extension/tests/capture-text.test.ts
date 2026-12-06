import { expect, it } from 'vitest';

import {
  appendPendingCapture,
  buildCaptureText,
  firstUrl,
  linkForTab,
  remainingPendingCapture,
} from '../lib/capture-text';

it('starts a pending draft with the first capture', () => {
  expect(appendPendingCapture(null, 'first')).toBe('first');
  expect(appendPendingCapture('', 'first')).toBe('first');
});

it('appends captures in order with a blank line between them', () => {
  const pending = appendPendingCapture('first\nsecond line', 'second');
  expect(appendPendingCapture(pending, 'third')).toBe(
    'first\nsecond line\n\nsecond\n\nthird',
  );
});

it('clears only the saved part of a pending draft', () => {
  const saved = 'first\n\nsecond';
  expect(remainingPendingCapture(saved, saved)).toBeNull();
  expect(remainingPendingCapture(`${saved}\n\nthird`, saved)).toBe('third');
  expect(remainingPendingCapture(`${saved} more`, saved)).toBe(`${saved} more`);
});

it.each([
  [
    'selected text',
    'https://example.com/',
    'selected text\nhttps://example.com/',
  ],
  [undefined, 'https://example.com/', 'https://example.com/'],
  ['  ', 'https://example.com/', 'https://example.com/'],
  ['selected text', undefined, 'selected text'],
  [undefined, undefined, ''],
])('formats selection %s and URL %s', (selection, url, expected) => {
  expect(buildCaptureText(selection, url)).toBe(expected);
});

it('linkForTabNeedsMatchingFirstUrl', () => {
  const url = 'https://example.com/articles/a';
  const text = buildCaptureText('selected', url);
  expect(linkForTab(text, { url, title: ' Article A ' })).toEqual({
    url,
    title: 'Article A',
  });
  // The first URL belongs to something else, or the tab has no title.
  expect(
    linkForTab('see https://other.example/\n' + url, { url, title: 'A' }),
  ).toBeUndefined();
  expect(linkForTab(text, { url, title: ' ' })).toBeUndefined();
  expect(linkForTab('no url', { url, title: 'A' })).toBeUndefined();
});

it('finds the first https URL without trailing punctuation', () => {
  expect(firstUrl('見て（https://example.com/a?b=1）。 https://x.test')).toBe(
    'https://example.com/a?b=1',
  );
  expect(firstUrl('http://plain.test then https://secure.test')).toBe(
    'https://secure.test',
  );
  expect(firstUrl('http://plain.test only')).toBeUndefined();
  expect(firstUrl('ftp://example.com or https://')).toBeUndefined();
});
