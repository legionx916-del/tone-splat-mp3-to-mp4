import { strFromU8, strToU8, unzipSync, zipSync, type Zippable } from 'fflate';
import { assertValidProject, validateProject, type StudioProject } from '@tonesplat/engine-core';
import { getAsset, getAssetBlob, kvGet, kvSet, putAsset, putImmutableAsset, type AssetMeta } from './db';
import { sha256Hex } from '../audio/decoder';

export const PROJECT_JSON_NAME = 'studio-project.v1.json';
const LOCAL_KEY = 'project.v1';

export function collectAssetRefs(project: StudioProject): string[] {
  const refs = [
    project.sourceArtworkRef,
    project.derivedAssets.heightMapRef,
    project.derivedAssets.normalMapRef,
    project.derivedAssets.pinMaskRef,
    project.audioSidecarRef,
  ];
  if (project.cameraSnapshotRef) refs.push(project.cameraSnapshotRef);
  for (const clip of project.timeline?.clips ?? []) refs.push(clip.assetRef);
  return [...new Set(refs)];
}

function kindForRef(project: StudioProject, ref: string): AssetMeta['kind'] {
  if (ref === project.sourceArtworkRef) return 'artwork';
  if (ref === project.audioSidecarRef) return 'audio';
  if (ref === project.cameraSnapshotRef) return 'camera';
  if ((project.timeline?.clips ?? []).some((c) => c.assetRef === ref)) return 'clip';
  return 'derived';
}

function isSafeRef(ref: string): boolean {
  return /^[A-Za-z0-9._/-]+$/.test(ref) && !ref.startsWith('/') && !ref.includes('..') && !ref.includes('\\');
}

/** Serialize a portable .tsplat ZIP: studio-project.v1.json plus every referenced asset. */
export async function exportProjectBundle(project: StudioProject): Promise<Blob> {
  const valid = validateProject(project);
  if (!valid.ok) throw new Error(`Cannot bundle an invalid project:\n${valid.errors.join('\n')}`);
  const files: Zippable = {};
  files[PROJECT_JSON_NAME] = [strToU8(JSON.stringify(project, null, 2)), { level: 6 }];
  for (const ref of collectAssetRefs(project)) {
    if (!isSafeRef(ref)) throw new Error(`Unsafe asset ref: ${ref}`);
    const blob = await getAssetBlob(ref);
    files[ref] = [new Uint8Array(await blob.arrayBuffer()), { level: 0 }];
  }
  const zipped = zipSync(files);
  return new Blob([zipped], { type: 'application/zip' });
}

export interface ImportedBundle {
  project: StudioProject;
  store: AssetMeta[];
}

/** Read a .tsplat ZIP, verify immutable hashes, and return validated assets for IndexedDB. */
export async function importProjectBundle(data: ArrayBuffer | Uint8Array): Promise<ImportedBundle> {
  let entries: Record<string, Uint8Array>;
  try {
    entries = unzipSync(data instanceof Uint8Array ? data : new Uint8Array(data));
  } catch (err) {
    throw new Error(`Project file is not a valid .tsplat archive: ${err instanceof Error ? err.message : String(err)}`);
  }
  const projectBytes = entries[PROJECT_JSON_NAME];
  if (!projectBytes) throw new Error(`Project archive is missing ${PROJECT_JSON_NAME}`);
  let raw: unknown;
  try {
    raw = JSON.parse(strFromU8(projectBytes));
  } catch {
    throw new Error(`${PROJECT_JSON_NAME} is not valid JSON`);
  }
  assertValidProject(raw);
  const project = raw;
  const store: AssetMeta[] = [];
  for (const ref of collectAssetRefs(project)) {
    if (!isSafeRef(ref)) throw new Error(`Unsafe asset ref in project: ${ref}`);
    const bytes = entries[ref];
    if (!bytes) throw new Error(`Project archive is missing referenced asset: ${ref}`);
    const copy = bytes.slice();
    const kind = kindForRef(project, ref);
    const sha256 = await sha256Hex(copy);
    if (ref === project.sourceArtworkRef && sha256 !== project.sourceArtworkSha256) {
      throw new Error('Artwork hash mismatch: source artwork bytes do not match sourceArtworkSha256.');
    }
    if (ref === project.audioSidecarRef && sha256 !== project.audioSha256) {
      throw new Error('Audio hash mismatch: sidecar audio bytes do not match audioSha256.');
    }
    const clip = (project.timeline?.clips ?? []).find((c) => c.assetRef === ref);
    const mime = clip
      ? clip.mediaType === 'video'
        ? ref.endsWith('.mp4') ? 'video/mp4' : 'video/webm'
        : ref.endsWith('.png') ? 'image/png' : ref.endsWith('.webp') ? 'image/webp' : 'image/jpeg'
      : ref === project.sourceArtworkRef || ref === project.cameraSnapshotRef
        ? ref.endsWith('.png') ? 'image/png' : ref.endsWith('.webp') ? 'image/webp' : 'image/jpeg'
        : ref === project.audioSidecarRef
          ? project.audioMime
          : 'image/png';
    store.push({
      ref,
      blob: new Blob([copy], { type: mime }),
      mime,
      size: copy.byteLength,
      sha256,
      createdAt: new Date().toISOString(),
      immutable: kind !== 'derived',
      kind,
    });
  }
  return { project, store };
}

export async function persistImportedBundle(imported: ImportedBundle): Promise<StudioProject> {
  for (const asset of imported.store) {
    if (asset.immutable) await putImmutableAsset(asset);
    else await putAsset(asset);
  }
  await saveProjectLocal(imported.project);
  return imported.project;
}

export async function saveProjectLocal(project: StudioProject): Promise<void> {
  await kvSet(LOCAL_KEY, project);
}

export async function loadProjectLocal(): Promise<StudioProject | null> {
  const raw = await kvGet<StudioProject>(LOCAL_KEY);
  if (!raw) return null;
  const valid = validateProject(raw);
  if (!valid.ok) {
    console.warn('Local project failed validation; ignoring it.', valid.errors);
    return null;
  }
  return raw;
}

export async function hasAllAssets(project: StudioProject): Promise<boolean> {
  for (const ref of collectAssetRefs(project)) {
    if (!(await getAsset(ref))) return false;
  }
  return true;
}

export async function loadAssetBlobMap(project: StudioProject): Promise<Record<string, Blob>> {
  const out: Record<string, Blob> = {};
  for (const ref of collectAssetRefs(project)) out[ref] = await getAssetBlob(ref);
  return out;
}

export async function readBlobSha(blob: Blob): Promise<string> {
  return sha256Hex(await blob.arrayBuffer());
}
