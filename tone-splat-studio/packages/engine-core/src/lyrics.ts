import type { LyricEvent, LyricWord, LyricsTrack } from './types';

export interface TimedToken {
  text: string;
  startMs: number;
  endMs: number;
  confidence?: number;
}

const WORD_RE = /[\p{L}\p{N}]+(?:['’\-][\p{L}\p{N}]+)*|[^\s\p{L}\p{N}]/gu;

/** Split lyric text into display words and punctuation tokens. Punctuation stays glued to words. */
export function splitWords(text: string): string[] {
  const raw = text.trim().match(WORD_RE) ?? [];
  const words: string[] = [];
  for (let i = 0; i < raw.length; i++) {
    const token = raw[i];
    const next = raw[i + 1];
    const isPunct = !/[\p{L}\p{N}]/u.test(token);
    if (!isPunct) {
      if (next && !/[\p{L}\p{N}]/u.test(next)) {
        words.push(token + next);
        i++;
      } else {
        words.push(token);
      }
    } else if (words.length) {
      words[words.length - 1] += token;
    } else {
      words.push(token);
    }
  }
  return words;
}

/** Relative display weight for a word. Used only when a line has no word timestamps. */
function wordWeight(word: string): number {
  const letters = word.replace(/[^\p{L}\p{N}]/gu, '').length;
  const vowelGroups = word.toLowerCase().match(/[aeiouy]+/g)?.length ?? 1;
  return Math.max(1, letters * 0.55 + vowelGroups * 0.8);
}

/** Deterministic start/end split for a single line. Real timings come from the ASR worker. */
export function splitLineTiming(text: string, startMs: number, endMs: number): Array<{ text: string; startMs: number; endMs: number }> {
  const parts = splitWords(text);
  if (!parts.length) return [];
  const total = Math.max(parts.length * 40, endMs - startMs);
  const weights = parts.map(wordWeight);
  const weightSum = weights.reduce((a, b) => a + b, 0);
  let cursor = Math.max(0, Math.round(startMs));
  const end = Math.round(startMs) + Math.round(total);
  return parts.map((part, i) => {
    const dur = i === parts.length - 1 ? end - cursor : Math.max(40, Math.round((total * weights[i]) / weightSum));
    const w = { text: part, startMs: cursor, endMs: cursor + dur };
    cursor = w.endMs;
    return w;
  });
}

export function reindexEvents(events: LyricEvent[]): LyricEvent[] {
  let index = 0;
  return events
    .slice()
    .sort((a, b) => a.startMs - b.startMs)
    .map((event, ei) => {
      const words: LyricWord[] = event.words
        .slice()
        .sort((a, b) => a.startMs - b.startMs)
        .map((w) => ({ ...w, index: index++ }));
      const startMs = words.length ? Math.min(event.startMs, words[0].startMs) : event.startMs;
      const endMs = words.length ? Math.max(event.endMs, words[words.length - 1].endMs) : event.endMs;
      return {
        id: event.id || `line-${ei + 1}`,
        startMs,
        endMs: Math.max(endMs, startMs + 1),
        text: words.length ? words.map((w) => w.text).join(' ').replace(/\s+([,.!?;:])/g, '$1') : event.text,
        words,
      };
    });
}

/**
 * Group ASR word tokens into readable lyric lines. Tokens come from local Whisper
 * or the Android sherpa-onnx recognizer, never from a mock text generator.
 */
export function eventsFromTokens(
  tokens: readonly TimedToken[],
  options: { maxWordsPerLine?: number; maxLineMs?: number; gapBreakMs?: number } = {},
): LyricEvent[] {
  const maxWords = options.maxWordsPerLine ?? 7;
  const maxLineMs = options.maxLineMs ?? 5000;
  const gapBreak = options.gapBreakMs ?? 700;
  const clean = tokens
    .map((t) => ({ ...t, text: t.text.replace(/\s+/g, ' ').trim() }))
    .filter((t) => t.text.length > 0 && Number.isFinite(t.startMs) && Number.isFinite(t.endMs))
    .map((t) => ({ ...t, startMs: Math.max(0, Math.round(t.startMs)), endMs: Math.max(0, Math.round(t.endMs)) }))
    .sort((a, b) => a.startMs - b.startMs || a.endMs - b.endMs);

  const lines: TimedToken[][] = [];
  let current: TimedToken[] = [];
  const flush = () => {
    if (current.length) lines.push(current);
    current = [];
  };
  for (const token of clean) {
    if (current.length) {
      const prev = current[current.length - 1];
      const first = current[0];
      const gap = token.startMs - prev.endMs;
      const endsSentence = /[.!?…]["')\]]*$/.test(prev.text);
      const tooLong = token.endMs - first.startMs > maxLineMs;
      const tooMany = current.length >= maxWords;
      // A comma break is allowed once the line already has three words.
      const commaBreak = /,$/.test(prev.text) && current.length >= 3;
      if (gap > gapBreak || endsSentence || tooLong || tooMany || commaBreak) flush();
    }
    current.push(token);
  }
  flush();

  let runningStart = 0;
  const events: LyricEvent[] = lines.map((line, li) => {
    const words: LyricWord[] = line.map((t, wi) => {
      let startMs = Math.max(t.startMs, wi > 0 ? line[wi - 1].endMs : t.startMs);
      let endMs = Math.max(t.endMs, startMs + 20);
      if (wi < line.length - 1) {
        const nextStart = line[wi + 1].startMs;
        if (nextStart > startMs) endMs = Math.min(Math.max(endMs, startMs + 20), nextStart);
        else endMs = startMs + 20;
      }
      runningStart = Math.max(runningStart, startMs);
      return {
        index: 0,
        text: t.text,
        startMs,
        endMs,
        confidence: t.confidence ?? 1,
      };
    });
    // Guarantee monotonic word times even when token timestamps overlap.
    for (let i = 0; i < words.length; i++) {
      if (i > 0 && words[i].startMs < words[i - 1].endMs) {
        words[i].startMs = words[i - 1].endMs;
        if (words[i].endMs <= words[i].startMs) words[i].endMs = words[i].startMs + 20;
      }
    }
    return {
      id: `line-${li + 1}`,
      startMs: words[0].startMs,
      endMs: words[words.length - 1].endMs,
      text: line.map((t) => t.text).join(' ').replace(/\s+([,.!?;:])/g, '$1'),
      words,
    };
  });
  return reindexEvents(events);
}

function canonicalIndexes(events: LyricEvent[]): number[] {
  // Map each event's local word index to its global index. ASR tokens grouped after indexing
  // may already carry local order 0..n-1; this helper keeps lookups correct either way.
  const map: number[] = [];
  for (const e of events) for (const w of e.words) map[w.index] = w.index;
  return map;
}

export interface ActiveLyric {
  event: LyricEvent | null;
  word: LyricWord | null;
  eventIndex: number;
  progress: number;
}

export function activeLyricAt(track: LyricsTrack, timeMs: number): ActiveLyric {
  if (!track.enabled || !track.events.length) return { event: null, word: null, eventIndex: -1, progress: 0 };
  const t = timeMs - track.offsetMs;
  let eventIndex = -1;
  for (let i = 0; i < track.events.length; i++) {
    const e = track.events[i];
    if (t >= e.startMs && t < e.endMs) {
      eventIndex = i;
      break;
    }
  }
  if (eventIndex < 0) return { event: null, word: null, eventIndex: -1, progress: 0 };
  const event = track.events[eventIndex];
  const word = event.words.find((w) => t >= w.startMs && t < w.endMs) ?? null;
  const progress = Math.max(0, Math.min(1, (t - event.startMs) / Math.max(1, event.endMs - event.startMs)));
  return { event, word, eventIndex, progress };
}

export function activeWordAt(track: LyricsTrack, timeMs: number): number {
  return activeLyricAt(track, timeMs).word?.index ?? -1;
}

function ts(ms: number): string {
  const safe = Math.max(0, Math.round(ms));
  const minutes = Math.floor(safe / 60000);
  const seconds = Math.floor((safe % 60000) / 1000);
  const centis = Math.floor((safe % 1000) / 10);
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}.${String(centis).padStart(2, '0')}`;
}

function parseTs(text: string): number {
  const m = /^(\d+):(\d{1,2})(?:[.:](\d{1,3}))?$/.exec(text.trim());
  if (!m) return NaN;
  const minutes = Number(m[1]);
  const seconds = Number(m[2]);
  const frac = m[3] ? Number(m[3].padEnd(3, '0')) : 0;
  return minutes * 60000 + seconds * 1000 + frac;
}

/** Word-level enhanced LRC: [mm:ss.xx]<mm:ss.xx>Word <mm:ss.xx>next */
export function formatLrc(track: LyricsTrack): string {
  const lines: string[] = [];
  if (track.offsetMs) lines.push(`[offset:${Math.round(-track.offsetMs)}]`);
  for (const event of track.events) {
    // A closing empty word timestamp records the line end, so a round-trip keeps the last word's endMs.
    const enh = event.words.length
      ? event.words.map((w) => `<${ts(w.startMs)}>${w.text}`).join(' ') + `<${ts(event.endMs)}>`
      : event.text;
    lines.push(`[${ts(event.startMs)}]${enh}`);
  }
  return lines.join('\n') + '\n';
}

/**
 * Parse plain or enhanced LRC. Word tags give true word times. Plain lines get a
 * deterministic split between line boundaries, clearly marked with confidence 0.
 */
export function parseLrc(lrc: string): { offsetMs: number; events: LyricEvent[] } {
  let offsetMs = 0;
  const rawLines = lrc.replace(/\r\n?/g, '\n').split('\n');
  interface Pending { startMs: number; body: string }
  const pending: Pending[] = [];
  for (const raw of rawLines) {
    const line = raw.trim();
    if (!line) continue;
    const offsetMatch = /^\[offset:([+-]?\d+)\]$/i.exec(line);
    if (offsetMatch) {
      offsetMs = -Number(offsetMatch[1]);
      continue;
    }
    const lineMatch = /^((?:\[[^\]]+\])+)(.*)$/.exec(line);
    if (!lineMatch) continue;
    const stamps = [...lineMatch[1].matchAll(/\[([^\]]+)\]/g)].map((m) => parseTs(m[1])).filter((n) => Number.isFinite(n));
    if (!stamps.length) continue;
    for (const startMs of stamps) pending.push({ startMs, body: lineMatch[2].trim() });
  }
  pending.sort((a, b) => a.startMs - b.startMs || a.body.localeCompare(b.body));

  const events: LyricEvent[] = [];
  for (let i = 0; i < pending.length; i++) {
    const { startMs, body } = pending[i];
    const nextStart = i + 1 < pending.length ? pending[i + 1].startMs : startMs + Math.max(2500, splitWords(body).length * 420);
    let eventEnd = Math.max(startMs + 1, nextStart);
    const tags = [...body.matchAll(/<(\d+:\d{1,2}(?:[.:]\d{1,3})?)>/g)];
    if (tags.length) {
      const last = tags[tags.length - 1];
      const trailing = body.slice((last.index ?? 0) + last[0].length).trim();
      if (!trailing) {
        const closeMs = parseTs(last[1]);
        if (closeMs > startMs) eventEnd = closeMs;
      }
    }
    let words: LyricWord[] = [];
    let text = body;
    if (tags.length) {
      const starts = tags.map((m) => ({ pos: m.index ?? 0, len: m[0].length, ms: parseTs(m[1]) }));
      for (let t = 0; t < starts.length; t++) {
        const from = starts[t].pos + starts[t].len;
        const to = t + 1 < starts.length ? starts[t + 1].pos : body.length;
        const wordText = body.slice(from, to).trim();
        if (!wordText) continue;
        const s = starts[t].ms;
        const e = t + 1 < starts.length ? Math.max(s + 20, starts[t + 1].ms) : Math.max(s + 20, Math.min(eventEnd, s + 600));
        words.push({ index: 0, text: wordText, startMs: s, endMs: e, confidence: 1 });
      }
      text = words.map((w) => w.text).join(' ').replace(/\s+([,.!?;:])/g, '$1');
    } else {
      text = body.replace(/<[^>]+>/g, '').trim();
      words = splitLineTiming(text, startMs, eventEnd).map((w) => ({
        ...w,
        index: 0,
        confidence: 0,
      }));
    }
    events.push({
      id: `line-${events.length + 1}`,
      startMs,
      endMs: text ? Math.max(eventEnd, words[words.length - 1]?.endMs ?? eventEnd) : eventEnd,
      text,
      words,
    });
  }
  return { offsetMs, events: reindexEvents(events) };
}

export function exportLyricsJson(track: LyricsTrack): string {
  return JSON.stringify({ format: 'tone-splat-lyrics.v1', ...track }, null, 2);
}

export function importLyricsJson(text: string): LyricsTrack {
  const raw = JSON.parse(text);
  if (!raw || !Array.isArray(raw.events)) throw new Error('Lyrics JSON has no events array');
  const events: LyricEvent[] = raw.events.map((e: Partial<LyricEvent>, i: number) => {
    const words: LyricWord[] = Array.isArray(e.words)
      ? e.words.map((w: Partial<LyricWord>) => ({
          index: 0,
          text: String(w.text ?? ''),
          startMs: Math.round(Number(w.startMs ?? 0)),
          endMs: Math.round(Number(w.endMs ?? 0)),
          confidence: Number.isFinite(Number(w.confidence)) ? Number(w.confidence) : 1,
        }))
      : [];
    return {
      id: String(e.id ?? `line-${i + 1}`),
      startMs: Math.round(Number(e.startMs ?? words[0]?.startMs ?? 0)),
      endMs: Math.round(Number(e.endMs ?? words[words.length - 1]?.endMs ?? 1)),
      text: String(e.text ?? ''),
      words,
    };
  });
  return {
    enabled: raw.enabled !== false,
    offsetMs: Number.isFinite(Number(raw.offsetMs)) ? Number(raw.offsetMs) : 0,
    styleId: String(raw.styleId ?? 'editorial'),
    exportVisible: raw.exportVisible !== false,
    events: reindexEvents(events),
  };
}

/** Global word index lookup with explicit word.index; activeLyricAt uses this mapping. */
export function wordIsActive(track: LyricsTrack, timeMs: number, word: LyricWord): boolean {
  const active = activeLyricAt(track, timeMs);
  return active.word !== null && active.word.index === word.index && active.word.text === word.text;
}

export { canonicalIndexes };
