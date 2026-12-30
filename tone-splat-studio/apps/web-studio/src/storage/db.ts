/** Local IndexedDB asset store. Assets are immutable; refs are content-addressed and read-only. */
const DB_NAME = 'tonesplat-studio';
const DB_VERSION = 1;
const ASSETS = 'assets';
const KV = 'kv';

export interface AssetMeta {
  ref: string;
  blob: Blob;
  mime: string;
  size: number;
  sha256?: string;
  createdAt: string;
  immutable: boolean;
  kind: 'artwork' | 'audio' | 'derived' | 'camera' | 'clip';
}

let dbPromise: Promise<IDBDatabase> | null = null;

function openDb(): Promise<IDBDatabase> {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(ASSETS)) db.createObjectStore(ASSETS, { keyPath: 'ref' });
      if (!db.objectStoreNames.contains(KV)) db.createObjectStore(KV);
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('Could not open local project storage'));
  });
  return dbPromise;
}

function requestToPromise<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('IndexedDB request failed'));
  });
}

export async function putAsset(record: AssetMeta): Promise<void> {
  const db = await openDb();
  const tx = db.transaction(ASSETS, 'readwrite');
  await requestToPromise(tx.objectStore(ASSETS).put(record));
  await new Promise<void>((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error ?? new Error('Could not save asset'));
    tx.onabort = () => reject(tx.error ?? new Error('Asset save aborted'));
  });
}

/** Artwork and audio records are immutable. Refuse to overwrite an existing source. */
export async function putImmutableAsset(record: AssetMeta): Promise<void> {
  const db = await openDb();
  const existing = await requestToPromise(db.transaction(ASSETS, 'readonly').objectStore(ASSETS).get(record.ref));
  if (existing) {
    if (record.sha256 && (existing as AssetMeta).sha256 && (existing as AssetMeta).sha256 !== record.sha256) {
      throw new Error(`Refusing to overwrite immutable asset ${record.ref} with different bytes.`);
    }
    return;
  }
  await putAsset(record);
}

export async function getAsset(ref: string): Promise<AssetMeta | null> {
  const db = await openDb();
  return (await requestToPromise(db.transaction(ASSETS, 'readonly').objectStore(ASSETS).get(ref))) ?? null;
}

export async function getAssetBlob(ref: string): Promise<Blob> {
  const rec = await getAsset(ref);
  if (!rec) throw new Error(`Missing project asset: ${ref}`);
  return rec.blob;
}

export async function kvSet<T>(key: string, value: T): Promise<void> {
  const db = await openDb();
  const tx = db.transaction(KV, 'readwrite');
  await requestToPromise(tx.objectStore(KV).put(value, key));
  await new Promise<void>((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error ?? new Error('Could not save project'));
  });
}

export async function kvGet<T>(key: string): Promise<T | null> {
  const db = await openDb();
  const value = await requestToPromise(db.transaction(KV, 'readonly').objectStore(KV).get(key));
  return (value as T) ?? null;
}
