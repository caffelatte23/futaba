import {
  appendPendingCapture,
  buildCaptureText,
  firstUrl,
  linkForTab,
  type NoteLink,
  remainingPendingCapture,
} from '../lib/capture-text';
import { currentUser, signIn } from '../lib/firebase';
import { addNote, listLabels } from '../lib/notes';
import {
  pendingCapture,
  pendingPickedLabels,
  type PickedLabel,
} from '../lib/pending-capture';
import { signedInFlag } from '../lib/signed-in-flag';

import type { NoteLabelSelection } from '../lib/note-documents';

const captureMenuId = 'futaba:add-note';
let pendingCaptureUpdate = Promise.resolve();
let pickedLabelsUpdate: Promise<unknown> = Promise.resolve();

function updatePickedLabels<T>(update: () => Promise<T>): Promise<T> {
  const result = pickedLabelsUpdate.then(update);
  pickedLabelsUpdate = result.catch(() => {});
  return result;
}

function isPickedLabel(value: unknown): value is PickedLabel {
  return (
    typeof value === 'object' &&
    value !== null &&
    'name' in value &&
    typeof value.name === 'string' &&
    value.name.trim() !== '' &&
    'kind' in value &&
    (value.kind === 'new' ||
      (value.kind === 'existing' &&
        'id' in value &&
        typeof value.id === 'string'))
  );
}

function isNoteLink(value: unknown): value is NoteLink {
  return (
    typeof value === 'object' &&
    value !== null &&
    'url' in value &&
    typeof value.url === 'string' &&
    firstUrl(value.url) === value.url &&
    'title' in value &&
    typeof value.title === 'string' &&
    value.title.trim() !== ''
  );
}

function updatePendingCapture(
  update: (existing: string | null) => string | null,
): Promise<void> {
  const result = pendingCaptureUpdate.then(async () => {
    const existing = await pendingCapture.getValue();
    const next = update(existing);
    if (next === existing) {
      return;
    }
    if (next === null) {
      await pendingCapture.removeValue();
    } else {
      await pendingCapture.setValue(next);
    }
  });
  // Leave the queue usable after a storage error. The caller handles the error.
  pendingCaptureUpdate = result.catch(() => {});
  return result;
}

async function captureFromMenu(text: string, link?: NoteLink): Promise<void> {
  try {
    if (await currentUser()) {
      await addNote(text, undefined, link);
      return;
    }
  } catch (error) {
    console.error('Futaba context menu capture failed.', error);
  }

  await updatePendingCapture((existing) =>
    appendPendingCapture(existing, text),
  );
  try {
    await browser.action.openPopup?.();
  } catch (error) {
    console.error('Futaba could not open the popup.', error);
  }
}

function isStringList(value: unknown): value is string[] {
  return (
    Array.isArray(value) &&
    value.every(
      (item: unknown) => typeof item === 'string' && item.trim() !== '',
    )
  );
}

async function saveFromPopup(
  text: string,
  pending: unknown,
  picked: unknown,
  uid: unknown,
  revision: unknown,
  link: unknown,
): Promise<void> {
  let selection: NoteLabelSelection | undefined;
  if (picked !== undefined) {
    if (
      typeof picked !== 'object' ||
      picked === null ||
      !('labelIds' in picked) ||
      !isStringList(picked.labelIds) ||
      !('newNames' in picked) ||
      !isStringList(picked.newNames)
    ) {
      throw new Error('Futaba received an invalid label selection.');
    }
    selection = { labelIds: picked.labelIds, newNames: picked.newNames };
  }

  let savedRevision = typeof revision === 'string' ? revision : undefined;
  if (typeof uid === 'string' && savedRevision === undefined) {
    try {
      // A failed draft write can leave an earlier revision on disk.
      const draft = await updatePickedLabels(() =>
        pendingPickedLabels.getValue(),
      );
      if (draft?.uid === uid) savedRevision = draft.revision;
    } catch (error) {
      console.error('Futaba could not read the saved label selection.', error);
    }
  }

  await (isNoteLink(link)
    ? addNote(text, selection, link)
    : addNote(text, selection));
  try {
    if (typeof pending === 'string') {
      await updatePendingCapture((existing) =>
        remainingPendingCapture(existing, pending),
      );
    }
  } catch (error) {
    console.error('Futaba could not clear the saved capture.', error);
  }
  if (typeof uid === 'string' && savedRevision !== undefined) {
    try {
      await updatePickedLabels(async () => {
        const draft = await pendingPickedLabels.getValue();
        if (draft?.uid === uid && draft.revision === savedRevision) {
          await pendingPickedLabels.removeValue();
        }
      });
    } catch (error) {
      console.error('Futaba could not clear the saved label selection.', error);
    }
  }
}

async function signInFromPopup(): Promise<string> {
  const { uid } = await signIn();
  try {
    await signedInFlag.setValue(true);
  } catch (error) {
    console.error('Futaba could not store the sign-in flag.', error);
  }
  return uid;
}

export default defineBackground(() => {
  let activeSignIn: Promise<string> | undefined;

  browser.runtime.onInstalled.addListener(() => {
    browser.contextMenus.removeAll(() => {
      browser.contextMenus.create(
        {
          id: captureMenuId,
          title: 'Futabaに追加',
          contexts: ['selection', 'page'],
        },
        () => {
          if (browser.runtime.lastError) {
            console.error(
              'Futaba could not register the context menu.',
              browser.runtime.lastError,
            );
          }
        },
      );
    });
  });

  browser.contextMenus.onClicked.addListener(
    ({ menuItemId, selectionText, pageUrl }, tab) => {
      if (menuItemId !== captureMenuId) {
        return;
      }
      const text = buildCaptureText(selectionText, pageUrl || tab?.url);
      if (!text) {
        console.warn('Futaba capture requires selected text or a page URL.');
        return;
      }
      void captureFromMenu(
        text,
        linkForTab(text, { url: pageUrl || tab?.url, title: tab?.title }),
      ).catch((error: unknown) => {
        console.error('Futaba could not store the pending capture.', error);
      });
    },
  );

  browser.runtime.onMessage.addListener(
    (message: unknown, _sender, sendResponse) => {
      if (message === 'futaba:list-labels') {
        void currentUser()
          .then((user) => (user ? listLabels(user.uid) : null))
          .then(sendResponse, (error: unknown) => {
            console.error('Futaba could not load labels.', error);
            sendResponse(null);
          });
        return true;
      }
      if (
        typeof message === 'object' &&
        message !== null &&
        'type' in message &&
        message.type === 'futaba:pick-labels'
      ) {
        if (
          !('uid' in message) ||
          typeof message.uid !== 'string' ||
          !('revision' in message) ||
          typeof message.revision !== 'string' ||
          !('labels' in message) ||
          !Array.isArray(message.labels) ||
          !message.labels.every(isPickedLabel)
        ) {
          sendResponse(false);
          return;
        }
        const { uid, revision, labels } = message;
        void updatePickedLabels(() =>
          pendingPickedLabels.setValue({ uid, revision, labels }),
        ).then(
          () => sendResponse(true),
          (error: unknown) => {
            console.error('Futaba could not store the picked labels.', error);
            sendResponse(false);
          },
        );
        return true;
      }
      if (
        typeof message === 'object' &&
        message !== null &&
        'type' in message &&
        (message.type === 'futaba:save-note' ||
          message.type === 'futaba:defer-capture')
      ) {
        if (
          !('text' in message) ||
          typeof message.text !== 'string' ||
          !message.text.trim()
        ) {
          sendResponse(false);
          return;
        }
        const text = message.text;
        const result =
          message.type === 'futaba:defer-capture'
            ? updatePendingCapture((existing) =>
                appendPendingCapture(existing, text),
              )
            : saveFromPopup(
                text,
                'pending' in message ? message.pending : null,
                'picked' in message ? message.picked : undefined,
                'uid' in message ? message.uid : undefined,
                'revision' in message ? message.revision : undefined,
                'link' in message ? message.link : undefined,
              );
        void result.then(
          () => sendResponse(true),
          (error: unknown) => {
            console.error('Futaba could not save the capture.', error);
            sendResponse(false);
          },
        );
        return true;
      }
      if (message !== 'futaba:sign-in') {
        return;
      }

      // The popup can close when Chrome opens the Google sign-in window.
      activeSignIn ??= signInFromPopup().finally(() => {
        activeSignIn = undefined;
      });
      void activeSignIn.then(sendResponse, (error: unknown) => {
        console.error('Futaba Google sign-in failed.', error);
        sendResponse(false);
      });
      return true;
    },
  );
});
