import { browser } from 'wxt/browser';

import { hashtagKey } from '../../lib/hashtags';
import {
  pendingPickedLabels,
  type PickedLabel,
} from '../../lib/pending-capture';

import type { listLabels } from '../../lib/notes';

export function createLabelPicker(reportDraftError: () => void) {
  const row = document.querySelector<HTMLElement>('#label-row');
  const toggle = document.querySelector<HTMLButtonElement>('#toggle-labels');
  const chips = document.querySelector<HTMLElement>('#picked-labels');
  const panel = document.querySelector<HTMLElement>('#label-picker');
  const search = document.querySelector<HTMLInputElement>('#label-search');
  const options = document.querySelector<HTMLElement>('#label-options');
  const status = document.querySelector<HTMLElement>('#label-status');
  if (!row || !toggle || !chips || !panel || !search || !options || !status) {
    throw new Error('Futaba label picker controls are missing.');
  }

  let uid: string | undefined;
  let labels: Awaited<ReturnType<typeof listLabels>> | undefined;
  let loading = false;
  let picked: PickedLabel[] = [];
  let pendingRevision: Promise<string | undefined> = Promise.resolve(undefined);
  let choices: HTMLButtonElement[] = [];
  let active = 0;

  const renderChips = (): void => {
    chips.replaceChildren();
    for (const label of picked) {
      const chip = document.createElement('button');
      chip.type = 'button';
      chip.className = 'picked-label';
      chip.setAttribute('aria-label', `${label.name}を外す`);
      const pill = document.createElement('span');
      const name = document.createElement('span');
      name.textContent = `#${label.name}`;
      pill.append(name);
      chip.append(pill);
      chip.addEventListener('click', () => {
        changeSelection(label);
        (panel.hidden ? toggle : search).focus();
      });
      chips.append(chip);
    }
  };

  const highlight = (index: number): void => {
    choices[active]?.removeAttribute('data-active');
    active = index;
    const option = choices[active];
    if (option) {
      option.setAttribute('data-active', '');
      search.setAttribute('aria-activedescendant', option.id);
      option.scrollIntoView({ block: 'nearest' });
    } else {
      search.removeAttribute('aria-activedescendant');
    }
  };

  const renderOptions = (index = 0): void => {
    const term = search.value.trim();
    const key = hashtagKey(term);
    const rows: { label: PickedLabel; color: string }[] = [];
    for (const { id, name, color } of labels ?? []) {
      if (hashtagKey(name).includes(key)) {
        rows.push({ label: { kind: 'existing', id, name }, color });
      }
    }
    if (
      labels &&
      term &&
      !labels.some(({ name }) => hashtagKey(name) === key)
    ) {
      rows.push({ label: { kind: 'new', name: term }, color: '' });
    }
    choices = rows.map(({ label, color }, position) => {
      const option = document.createElement('button');
      option.type = 'button';
      option.tabIndex = -1;
      option.id = `label-option-${position}`;
      option.className = 'label-option';
      option.setAttribute('role', 'option');
      option.setAttribute(
        'aria-selected',
        String(
          picked.some(
            ({ name }) => hashtagKey(name) === hashtagKey(label.name),
          ),
        ),
      );
      const dot = document.createElement('span');
      dot.className = label.kind === 'new' ? 'label-plus' : 'label-dot';
      dot.setAttribute('aria-hidden', 'true');
      if (/^#[\da-f]{6}$/iu.test(color)) dot.style.backgroundColor = color;
      const name = document.createElement('span');
      name.textContent =
        label.kind === 'new'
          ? `「${label.name}」を新しいラベルにする`
          : label.name;
      option.append(dot, name);
      option.addEventListener('pointerdown', (event) => event.preventDefault());
      option.addEventListener('click', () => {
        changeSelection(label, position);
        search.focus();
      });
      return option;
    });
    options.replaceChildren(...choices);
    highlight(index);
  };

  const changeSelection = (label: PickedLabel, index = active): void => {
    if (!uid || toggle.disabled) return;
    const key = hashtagKey(label.name);
    const remaining = picked.filter(({ name }) => hashtagKey(name) !== key);
    picked =
      remaining.length === picked.length ? [...picked, label] : remaining;
    const nextRevision = crypto.randomUUID();
    pendingRevision = browser.runtime
      .sendMessage({
        type: 'futaba:pick-labels',
        uid,
        revision: nextRevision,
        labels: picked,
      })
      .then((saved: unknown) => {
        if (saved !== true)
          throw new Error('Futaba could not defer the labels.');
        return nextRevision;
      })
      .catch((error: unknown) => {
        console.error('Futaba could not store the picked labels.', error);
        reportDraftError();
        return undefined;
      });
    renderChips();
    if (!panel.hidden) renderOptions(index);
  };

  const close = (): void => {
    panel.hidden = true;
    toggle.setAttribute('aria-expanded', 'false');
    search.setAttribute('aria-expanded', 'false');
  };

  toggle.addEventListener('click', async () => {
    if (!uid || toggle.disabled) return;
    if (!panel.hidden) {
      close();
      return;
    }
    panel.hidden = false;
    toggle.setAttribute('aria-expanded', 'true');
    search.setAttribute('aria-expanded', 'true');
    search.value = '';
    search.focus();
    renderOptions();
    if (labels || loading) return;
    loading = true;
    status.textContent = 'ラベルを読み込んでいます…';
    try {
      const result: typeof labels =
        await browser.runtime.sendMessage('futaba:list-labels');
      if (!Array.isArray(result))
        throw new Error('Futaba could not load labels.');
      labels = result;
      status.textContent = '';
      if (!panel.hidden) renderOptions();
    } catch (error) {
      console.error('Futaba could not load labels.', error);
      status.textContent =
        'ラベルを読み込めませんでした。開き直して再試行できます。';
    } finally {
      loading = false;
    }
  });

  search.addEventListener('input', () => renderOptions());
  search.addEventListener('keydown', (event) => {
    if (event.isComposing) return;
    switch (event.key) {
      case 'ArrowDown':
      case 'ArrowUp':
        event.preventDefault();
        if (choices.length) {
          const step = event.key === 'ArrowDown' ? 1 : -1;
          highlight((active + step + choices.length) % choices.length);
        }
        break;
      case 'Enter':
        event.preventDefault();
        choices[active]?.click();
        break;
      case 'Escape':
        event.preventDefault();
        close();
        toggle.focus();
        break;
    }
  });

  return {
    async restore(userId: string): Promise<void> {
      uid = userId;
      try {
        const draft = await pendingPickedLabels.getValue();
        if (draft?.uid === uid) {
          picked = draft.labels;
          pendingRevision = Promise.resolve(draft.revision);
        }
      } finally {
        renderChips();
        row.hidden = false;
      }
    },
    setSaving(saving: boolean): void {
      if (saving) close();
      toggle.disabled = saving;
      for (const chip of chips.querySelectorAll('button'))
        chip.disabled = saving;
    },
    async selection() {
      return {
        uid,
        revision: await pendingRevision,
        picked: {
          labelIds: picked.flatMap((label) =>
            label.kind === 'existing' ? [label.id] : [],
          ),
          newNames: picked.flatMap((label) =>
            label.kind === 'new' ? [label.name] : [],
          ),
        },
      };
    },
    clear(): void {
      picked = [];
      pendingRevision = Promise.resolve(undefined);
      labels = undefined;
      renderChips();
    },
  };
}
