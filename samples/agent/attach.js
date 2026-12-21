// Attachments for the next message: a photo from the system picker (files.pickMedia), a recent photo from the
// gallery (media.query, media.thumbnail, media.read) or a text file (a plain file input). Images are shrunk to a
// JPEG data URL so a vision model gets them and the chat stays small; text files are inlined for the model as data.
import { call } from '/_barebone/v1/bridge.js';

export const staged = [];
const MAX_EDGE = 1280;
const MAX_TEXT = 60000;

async function fromImage(blob, name) {
  const bmp = await createImageBitmap(blob);
  const draw = (edge) => {
    const s = Math.min(1, edge / Math.max(bmp.width, bmp.height));
    const c = document.createElement('canvas');
    c.width = Math.max(1, Math.round(bmp.width * s));
    c.height = Math.max(1, Math.round(bmp.height * s));
    c.getContext('2d').drawImage(bmp, 0, 0, c.width, c.height);
    return c.toDataURL('image/jpeg', 0.8);
  };
  const out = { id: crypto.randomUUID(), name, kind: 'image', dataUrl: draw(MAX_EDGE), thumb: draw(112) };
  bmp.close();
  return out;
}

export async function addPickedPhoto() {
  const { url } = await call('files.pickMedia', { mime: 'image/*' });
  const blob = await (await fetch(url)).blob();
  staged.push(await fromImage(blob, 'Photo'));
}

export async function addGalleryPhoto(item) {
  const { data, mime } = await call('media.read', { id: item.id, kind: 'images' });
  staged.push(await fromImage(new Blob([data], { type: mime }), item.name || 'Photo'));
}

/** Newest photos with a small preview each; throws the bridge's error (no access, not on screen). */
export async function recentPhotos(limit = 24) {
  const rows = await call('media.query', { kind: 'images', limit });
  return Promise.all(rows.map(async (r) => {
    try {
      const { data } = await call('media.thumbnail', { id: r.id, kind: 'images', size: 160 });
      return { ...r, preview: URL.createObjectURL(new Blob([data], { type: 'image/jpeg' })) };
    } catch (e) {
      return { ...r, preview: '' };
    }
  }));
}

export async function addTextFile(file) {
  const text = await file.text();
  staged.push({ id: crypto.randomUUID(), name: file.name, kind: 'text', text: text.length > MAX_TEXT ? `${text.slice(0, MAX_TEXT)}\n[cut: file continues]` : text });
}

export const unstage = (id) => { const i = staged.findIndex((s) => s.id === id); if (i >= 0) staged.splice(i, 1); };
export const takeStaged = () => staged.splice(0);
