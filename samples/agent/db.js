// IndexedDB: the only place chats, settings and the encrypted key live. Two stores, "kv" (settings) and "chats".
const NAME = 'barebone-agent';
let opening = null;

function open() {
  opening ||= new Promise((resolve, reject) => {
    const req = indexedDB.open(NAME, 1);
    req.onupgradeneeded = () => {
      req.result.createObjectStore('kv');
      req.result.createObjectStore('chats', { keyPath: 'id' });
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  return opening;
}

async function tx(store, mode, fn) {
  const db = await open();
  return new Promise((resolve, reject) => {
    const t = db.transaction(store, mode);
    const r = fn(t.objectStore(store));
    t.oncomplete = () => resolve(r?.result);
    t.onerror = () => reject(t.error);
    t.onabort = () => reject(t.error);
  });
}

export const getKv = (key) => tx('kv', 'readonly', (s) => s.get(key));
export const setKv = (key, value) => tx('kv', 'readwrite', (s) => s.put(value, key));
export const delKv = (key) => tx('kv', 'readwrite', (s) => s.delete(key));
export const allChats = () => tx('chats', 'readonly', (s) => s.getAll());
export const putChat = (chat) => tx('chats', 'readwrite', (s) => s.put(structuredClone(chat)));
export const delChat = (id) => tx('chats', 'readwrite', (s) => s.delete(id));
