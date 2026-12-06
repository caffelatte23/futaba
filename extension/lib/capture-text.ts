const captureSeparator = '\n\n';

export interface NoteLink {
  url: string;
  title: string;
}

// Same rule as the Android app: first http(s) URL, trailing punctuation not part of it.
const urlPattern = /https?:\/\/[^\s<>"]+/u;
const trailingPunctuation = /[.,;:!?)\]}'"、。，．！？）」』】]+$/u;

export function firstUrl(text: string): string | undefined {
  const match = urlPattern.exec(text)?.[0].replace(trailingPunctuation, '');
  return match && /^https?:\/\/./u.test(match) ? match : undefined;
}

/** The tab's title as the note's link, only when the note's first URL is that tab's URL. */
export function linkForTab(
  text: string,
  tab?: { url?: string; title?: string },
): NoteLink | undefined {
  const title = tab?.title?.trim();
  const url = firstUrl(text);
  return title && url && url === tab?.url ? { url, title } : undefined;
}
export function buildCaptureText(selection?: string, url?: string): string {
  return [selection, url].filter((part) => part?.trim()).join('\n');
}

export function appendPendingCapture(
  existing: string | null,
  text: string,
): string {
  return existing ? `${existing}${captureSeparator}${text}` : text;
}

export function remainingPendingCapture(
  existing: string | null,
  saved: string,
): string | null {
  if (existing === saved) {
    return null;
  }
  const savedPrefix = saved + captureSeparator;
  if (existing?.startsWith(savedPrefix)) {
    return existing.slice(savedPrefix.length);
  }
  return existing;
}
