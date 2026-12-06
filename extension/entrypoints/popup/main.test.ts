import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { defineBackground } from 'wxt/utils/define-background';

import popupHtml from './index.html?raw';

const currentUser = vi.fn();
const signIn = vi.fn();
const getFlag = vi.fn();
const setFlag = vi.fn();
const getPending = vi.fn();
const setPending = vi.fn();
const onMessage = vi.fn();
const sendMessage = vi.fn();
const tabsQuery = vi.fn();
const onMenuClicked = vi.fn();
const listLabels = vi.fn();
const addNote = vi.fn();
const getPicked = vi.fn();
const setPicked = vi.fn();
const removePicked = vi.fn();

vi.mock('../../lib/firebase', () => ({
  currentUser,
  signIn,
  FirebaseConfigError: Error,
}));
vi.mock('../../lib/notes', () => ({ addNote, listLabels }));
vi.mock('wxt/utils/storage', () => ({
  storage: {
    defineItem: (key: string, options?: { fallback: boolean }) =>
      key === 'local:signedIn'
        ? {
            getValue: () => getFlag() ?? options?.fallback,
            setValue: setFlag,
          }
        : key === 'local:pendingPickedLabels'
          ? {
              getValue: getPicked,
              setValue: setPicked,
              removeValue: removePicked,
            }
          : { getValue: getPending, setValue: setPending },
  },
}));
vi.mock('wxt/browser', () => ({
  browser: { runtime: { sendMessage }, tabs: { query: tabsQuery } },
}));

class Control extends EventTarget {
  hidden = false;
  disabled = false;
  readOnly = false;
  value = '';
  private text = '';
  selectionStart = 0;
  selectionEnd = 0;
  selectionDirection = 'none';
  focus = vi.fn();
  setSelectionRange = vi.fn();
  scrollIntoView = vi.fn();
  children: Control[] = [];
  attributes = new Map<string, string>();

  get textContent(): string {
    return this.text + this.children.map((child) => child.textContent).join('');
  }

  set textContent(value: string) {
    this.text = value;
  }

  querySelectorAll() {
    return this.children;
  }

  setAttribute(name: string, value: string) {
    this.attributes.set(name, value);
  }

  removeAttribute(name: string) {
    this.attributes.delete(name);
  }

  append(...children: Control[]) {
    this.children.push(...children);
  }

  replaceChildren(...children: Control[]) {
    this.children = children;
  }

  click() {
    this.dispatchEvent(new Event('click'));
  }
}

function popupControls() {
  const controls = {
    '#signed-out': new Control(),
    '#sign-in': new Control(),
    '#capture': new Control(),
    '#note': new Control(),
    '#save': new Control(),
    '#status': new Control(),
    '#label-row': new Control(),
    '#toggle-labels': new Control(),
    '#picked-labels': new Control(),
    '#label-picker': new Control(),
    '#label-search': new Control(),
    '#label-options': new Control(),
    '#label-status': new Control(),
  };
  for (const [selector, control] of Object.entries(controls)) {
    const tag = popupHtml.match(
      new RegExp(`<[^>]+id="${selector.slice(1)}"[^>]*>`),
    );
    if (tag) {
      control.disabled = /\bdisabled\b/u.test(tag[0]);
      control.hidden = /\bhidden\b/u.test(tag[0]);
      const content = popupHtml.slice((tag.index ?? 0) + tag[0].length);
      control.textContent =
        /^(?:\s*<span>)?([^<]*)/u.exec(content)?.[1]?.trim() ?? '';
    }
  }
  vi.stubGlobal('document', {
    querySelector: (selector: keyof typeof controls) => controls[selector],
    createElement: () => new Control(),
  });
  return controls;
}

async function startBackground() {
  vi.stubGlobal('defineBackground', defineBackground);
  vi.stubGlobal('browser', {
    runtime: {
      onInstalled: { addListener: vi.fn() },
      onMessage: { addListener: onMessage },
    },
    contextMenus: { onClicked: { addListener: onMenuClicked } },
  });
  const { default: background } = await import('../background');
  background.main();
  sendMessage.mockImplementation(
    (message: unknown) =>
      new Promise((resolve) =>
        onMessage.mock.lastCall?.[0](message, {}, resolve),
      ),
  );
}

describe('popup sign-in state', () => {
  beforeEach(() => {
    vi.resetModules();
    vi.resetAllMocks();
    getPending.mockResolvedValue(null);
    tabsQuery.mockResolvedValue([]);
    setFlag.mockResolvedValue(undefined);
    setPending.mockResolvedValue(undefined);
    getPicked.mockResolvedValue(null);
    setPicked.mockImplementation((draft: unknown) => {
      getPicked.mockResolvedValue(draft);
      return Promise.resolve();
    });
    removePicked.mockImplementation(() => {
      getPicked.mockResolvedValue(null);
      return Promise.resolve();
    });
    listLabels.mockResolvedValue([
      { id: 'work', name: '仕事', color: '', order: 0 },
      { id: 'ideas', name: 'アイデア', color: '', order: 1 },
    ]);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('flagSetShowsCaptureBeforeAuthCheck', async () => {
    const auth = Promise.withResolvers<object | null>();
    currentUser.mockReturnValue(auth.promise);
    getFlag.mockResolvedValue(true);
    const controls = popupControls();

    const started = import('./main');
    await vi.waitFor(() => expect(currentUser).toHaveBeenCalledTimes(1));
    const beforeAuth = {
      hidden: controls['#capture'].hidden,
      focusCalls: controls['#note'].focus.mock.calls.length,
    };
    auth.resolve({ uid: 'user' });
    await started;

    expect(beforeAuth).toEqual({ hidden: false, focusCalls: 1 });
  });

  it('staleSignedInFlagKeepsTypedText', async () => {
    const auth = Promise.withResolvers<null>();
    currentUser.mockReturnValue(auth.promise);
    getFlag.mockResolvedValue(true);
    getPending.mockResolvedValue('右クリックで保留したメモ');
    await startBackground();
    const controls = popupControls();

    const started = import('./main');
    await vi.waitFor(() => expect(currentUser).toHaveBeenCalledTimes(1));
    controls['#note'].value = '  入力中のアイデア  ';
    controls['#note'].dispatchEvent(new Event('input'));
    const saveDisabled = controls['#save'].disabled;
    auth.resolve(null);
    await started;

    expect(setPending).toHaveBeenCalledExactlyOnceWith(
      '右クリックで保留したメモ\n\n  入力中のアイデア  ',
    );
    expect(setFlag).toHaveBeenCalledExactlyOnceWith(false);
    expect(saveDisabled).toBe(true);
    expect(controls['#capture'].hidden).toBe(true);
    expect(controls['#signed-out'].hidden).toBe(false);
    expect(controls['#sign-in'].hidden).toBe(false);
    expect(controls['#sign-in'].disabled).toBe(false);
  });

  it('noFlagShowsSignedOutWithoutCheckingText', async () => {
    const auth = Promise.withResolvers<null>();
    currentUser.mockReturnValue(auth.promise);
    getFlag.mockResolvedValue(false);
    const controls = popupControls();
    const initialStatus = controls['#status'].textContent;

    const started = import('./main');
    await vi.waitFor(() => expect(currentUser).toHaveBeenCalledTimes(1));
    const beforeAuth = {
      signedOutHidden: controls['#signed-out'].hidden,
      captureHidden: controls['#capture'].hidden,
      signInDisabled: controls['#sign-in'].disabled,
      status: controls['#status'].textContent,
    };
    auth.resolve(null);
    await started;

    expect(initialStatus).toBe('');
    expect(beforeAuth).toEqual({
      signedOutHidden: false,
      captureHidden: true,
      signInDisabled: true,
      status: '',
    });
    expect(controls['#sign-in'].disabled).toBe(false);
  });

  it('signInSetsFlag', async () => {
    const auth = Promise.withResolvers<{ uid: string }>();
    signIn.mockReturnValue(auth.promise);
    await startBackground();

    const response = sendMessage('futaba:sign-in');
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(setFlag).not.toHaveBeenCalled();
    auth.resolve({ uid: 'user' });

    await expect(response).resolves.toBe('user');
    expect(setFlag).toHaveBeenCalledExactlyOnceWith(true);
  });

  it('restores picked labels immediately after popup sign-in', async () => {
    currentUser.mockResolvedValue(null);
    signIn.mockResolvedValue({ uid: 'user' });
    getPicked.mockResolvedValue({
      uid: 'user',
      revision: 'draft',
      labels: [{ kind: 'new', name: '議事録' }],
    });
    await startBackground();
    const controls = popupControls();
    await import('./main');

    controls['#sign-in'].click();
    await vi.waitFor(() => {
      expect(controls['#label-row'].hidden).toBe(false);
      expect(controls['#picked-labels'].children[0]?.textContent).toBe(
        '#議事録',
      );
    });
    expect(listLabels).not.toHaveBeenCalled();
  });

  it('keeps early input when the pending capture finishes loading', async () => {
    const auth = Promise.withResolvers<object>();
    const pending = Promise.withResolvers<string>();
    currentUser.mockReturnValue(auth.promise);
    getFlag.mockResolvedValue(true);
    getPending.mockReturnValue(pending.promise);
    const controls = popupControls();

    const started = import('./main');
    await vi.waitFor(() => expect(currentUser).toHaveBeenCalledTimes(1));
    controls['#note'].value = '新しいアイデア';
    controls['#note'].dispatchEvent(new Event('input'));
    auth.resolve({ uid: 'user' });
    await vi.waitFor(() => expect(getPending).toHaveBeenCalledTimes(1));
    pending.resolve('保留中のメモ');
    await started;

    expect(controls['#note'].value).toBe('保留中のメモ\n\n新しいアイデア');
    expect(controls['#save'].disabled).toBe(false);
    expect(controls['#note'].focus).toHaveBeenCalledTimes(1);
  });

  async function signedInPopup() {
    currentUser.mockResolvedValue({ uid: 'user' });
    getFlag.mockResolvedValue(true);
    const controls = popupControls();
    await import('./main');
    return controls;
  }

  async function openPicker(controls: ReturnType<typeof popupControls>) {
    expect(controls['#toggle-labels'].textContent).toContain('ラベル');
    controls['#toggle-labels'].click();
    await vi.waitFor(() =>
      expect(controls['#label-picker'].hidden).toBe(false),
    );
  }

  function key(control: Control, value: string) {
    const event = new Event('keydown', { cancelable: true });
    Object.defineProperty(event, 'key', { value });
    control.dispatchEvent(event);
  }

  it('popupKeepsPickedLabelsInPending', async () => {
    await startBackground();
    const controls = await signedInPopup();
    expect(listLabels).not.toHaveBeenCalled();
    await openPicker(controls);
    await vi.waitFor(() =>
      expect(controls['#label-options'].children).toHaveLength(2),
    );
    controls['#label-options'].children[0]?.click();
    await vi.waitFor(() => expect(setPicked).toHaveBeenCalledTimes(1));

    vi.resetModules();
    const reopened = await signedInPopup();
    expect(reopened['#picked-labels'].children[0]?.textContent).toContain(
      '#仕事',
    );
    expect(listLabels).toHaveBeenCalledTimes(1);
  });

  it('pickerKeyboardTogglesWithEnterAndClosesWithEsc', async () => {
    await startBackground();
    const controls = await signedInPopup();
    await openPicker(controls);
    await vi.waitFor(() =>
      expect(controls['#label-options'].children).toHaveLength(2),
    );
    const search = controls['#label-search'];

    key(search, 'ArrowDown');
    key(search, 'Enter');
    expect(controls['#picked-labels'].children[0]?.textContent).toContain(
      '#アイデア',
    );
    key(search, 'Enter');
    expect(controls['#picked-labels'].children).toHaveLength(0);
    key(search, 'Escape');
    expect(controls['#label-picker'].hidden).toBe(true);
    expect(controls['#toggle-labels'].focus).toHaveBeenCalledTimes(1);
    await vi.waitFor(() =>
      expect(getPicked()).resolves.toMatchObject({
        labels: [],
      }),
    );
  });

  it('contextMenuStoresTabTitle', async () => {
    currentUser.mockResolvedValue({ uid: 'u1' });
    addNote.mockResolvedValue(undefined);
    await startBackground();
    const url = 'https://example.com/a';
    const click = onMenuClicked.mock.lastCall?.[0];

    click(
      { menuItemId: 'futaba:add-note', selectionText: '抜粋', pageUrl: url },
      { url, title: 'Example A' },
    );
    await vi.waitFor(() =>
      expect(addNote).toHaveBeenCalledExactlyOnceWith(
        `抜粋
${url}`,
        undefined,
        { url, title: 'Example A' },
      ),
    );
  });

  it('popupStoresTabTitleWhenTextHasTabUrl', async () => {
    const url = 'https://example.com/a';
    tabsQuery.mockResolvedValue([{ url, title: 'Example A' }]);
    await startBackground();
    const controls = await signedInPopup();

    controls['#note'].value = `メモ ${url}`;
    controls['#note'].dispatchEvent(new Event('input'));
    controls['#capture'].dispatchEvent(
      new Event('submit', { cancelable: true }),
    );
    await vi.waitFor(() =>
      expect(controls['#status'].textContent).toBe('追加しました'),
    );
    expect(addNote).toHaveBeenCalledExactlyOnceWith(
      `メモ ${url}`,
      { labelIds: [], newNames: [] },
      { url, title: 'Example A' },
    );
  });

  it('newLabelCreatedOnlyOnAdd', async () => {
    await startBackground();
    const controls = await signedInPopup();
    await openPicker(controls);
    await vi.waitFor(() =>
      expect(controls['#label-options'].children).toHaveLength(2),
    );
    const search = controls['#label-search'];
    search.value = '議事録';
    search.dispatchEvent(new Event('input'));
    key(search, 'Enter');
    expect(controls['#picked-labels'].children[0]?.textContent).toContain(
      '#議事録',
    );
    expect(addNote).not.toHaveBeenCalled();

    controls['#note'].value = 'メモ';
    controls['#note'].dispatchEvent(new Event('input'));
    controls['#capture'].dispatchEvent(
      new Event('submit', { cancelable: true }),
    );
    await vi.waitFor(() =>
      expect(controls['#status'].textContent).toBe('追加しました'),
    );
    expect(addNote).toHaveBeenCalledExactlyOnceWith('メモ', {
      labelIds: [],
      newNames: ['議事録'],
    });
    expect(controls['#picked-labels'].children).toHaveLength(0);
    await expect(getPicked()).resolves.toBeNull();
  });

  it('clears a saved selection after Add when the new draft write fails', async () => {
    const draftWrite = Promise.withResolvers<void>();
    const draft = {
      uid: 'user',
      revision: 'previous-popup',
      labels: [{ kind: 'existing', id: 'ideas', name: 'アイデア' }],
    };
    setPicked.mockImplementationOnce(async () => {
      await draftWrite.promise;
      getPicked.mockResolvedValue(draft);
    });
    await startBackground();
    const previousWrite = sendMessage({ type: 'futaba:pick-labels', ...draft });
    const controls = await signedInPopup();
    expect(controls['#picked-labels'].children).toHaveLength(0);
    draftWrite.resolve();
    await expect(previousWrite).resolves.toBe(true);

    await openPicker(controls);
    await vi.waitFor(() =>
      expect(controls['#label-options'].children).toHaveLength(2),
    );
    setPicked.mockRejectedValueOnce(new Error('Draft storage failed'));
    controls['#label-options'].children[0]?.click();

    controls['#note'].value = 'メモ';
    controls['#note'].dispatchEvent(new Event('input'));
    controls['#capture'].dispatchEvent(
      new Event('submit', { cancelable: true }),
    );
    await vi.waitFor(() =>
      expect(controls['#status'].textContent).toBe('追加しました'),
    );
    expect(addNote).toHaveBeenCalledExactlyOnceWith('メモ', {
      labelIds: ['work'],
      newNames: [],
    });
    expect(controls['#picked-labels'].children).toHaveLength(0);

    vi.resetModules();
    const reopened = await signedInPopup();
    expect(reopened['#picked-labels'].children).toHaveLength(0);
    await expect(getPicked()).resolves.toBeNull();
  });

  it('keeps a newer draft written while Add is in flight', async () => {
    const noteWrite = Promise.withResolvers<void>();
    const oldDraft = { uid: 'user', revision: 'old', labels: [] };
    const newDraft = {
      uid: 'user',
      revision: 'new',
      labels: [{ kind: 'new', name: 'new pick' }],
    };
    getPicked.mockResolvedValue(oldDraft);
    addNote.mockReturnValue(noteWrite.promise);
    await startBackground();

    const saved = sendMessage({
      type: 'futaba:save-note',
      uid: 'user',
      text: 'memo',
      picked: { labelIds: [], newNames: [] },
    });
    await vi.waitFor(() => expect(addNote).toHaveBeenCalledTimes(1));
    await expect(
      sendMessage({ type: 'futaba:pick-labels', ...newDraft }),
    ).resolves.toBe(true);
    noteWrite.resolve();

    await expect(saved).resolves.toBe(true);
    await expect(getPicked()).resolves.toEqual(newDraft);
  });
});
