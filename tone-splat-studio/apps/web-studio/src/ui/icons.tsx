import type { ReactElement, SVGProps } from 'react';

export type IconName =
  | 'play' | 'pause' | 'restart' | 'upload' | 'music' | 'image' | 'camera' | 'download'
  | 'folder' | 'save' | 'sparkles' | 'x' | 'sliders' | 'mic' | 'wave' | 'check' | 'trash'
  | 'plus' | 'film' | 'lock' | 'chevron' | 'snapshot' | 'file';

const PATHS: Record<IconName, ReactElement> = {
  play: <path d="M8 5.5v13l11-6.5-11-6.5Z" fill="currentColor" stroke="none" />,
  pause: <><rect x="6.5" y="5" width="4" height="14" rx="1" fill="currentColor" stroke="none" /><rect x="13.5" y="5" width="4" height="14" rx="1" fill="currentColor" stroke="none" /></>,
  restart: <><path d="M4 12a8 8 0 1 0 2.6-5.9" /><path d="M4 4.5V9h4.5" /></>,
  upload: <><path d="M12 16V4" /><path d="m7.5 8.5 4.5-4.5 4.5 4.5" /><path d="M5 15v3.5A1.5 1.5 0 0 0 6.5 20h11a1.5 1.5 0 0 0 1.5-1.5V15" /></>,
  music: <><path d="M9 18V6l10-2v12" /><circle cx="6.5" cy="18" r="2.5" /><circle cx="16.5" cy="16" r="2.5" /></>,
  image: <><rect x="3.5" y="4.5" width="17" height="15" rx="2.5" /><circle cx="9" cy="9.5" r="1.6" /><path d="m4.5 17 5-5 3.5 3.5 2.5-2.3 4 3.8" /></>,
  camera: <><path d="M4 8.5h3l1.5-2.5h7L17 8.5h3v10.5H4V8.5Z" /><circle cx="12" cy="13.5" r="3.4" /></>,
  download: <><path d="M12 4v12" /><path d="m7.5 11.5 4.5 4.5 4.5-4.5" /><path d="M5 19.5h14" /></>,
  folder: <path d="M3.5 7A2.5 2.5 0 0 1 6 4.5h4l2 2.5h6A2.5 2.5 0 0 1 20.5 9.5v8A2 2 0 0 1 18.5 19.5h-13a2 2 0 0 1-2-2V7Z" />,
  save: <><path d="M5 4h11l3 3v13H5V4Z" /><path d="M8 4v5h7V4" /><rect x="8" y="13" width="8" height="4.5" /></>,
  sparkles: <><path d="m12 3 1.7 5.3L19 10l-5.3 1.7L12 17l-1.7-5.3L5 10l5.3-1.7L12 3Z" /><path d="m18.5 15 .7 2.3 2.3.7-2.3.7-.7 2.3-.7-2.3-2.3-.7 2.3-.7.7-2.3Z" /></>,
  x: <><path d="m6 6 12 12" /><path d="m18 6-12 12" /></>,
  sliders: <><path d="M4 7h9" /><path d="M17 7h3" /><circle cx="15" cy="7" r="2" /><path d="M4 17h3" /><path d="M11 17h9" /><circle cx="9" cy="17" r="2" /></>,
  mic: <><rect x="9" y="3.5" width="6" height="11" rx="3" /><path d="M5.5 11.5a6.5 6.5 0 0 0 13 0" /><path d="M12 18v3" /></>,
  wave: <><path d="M3 12h2.5l2-6 3 12 2.5-9 2.5 7 2-4H21" /></>,
  check: <path d="m5 12.5 4.5 4.5L19 7" />,
  trash: <><path d="M5 7h14" /><path d="M9 7V4.5h6V7" /><path d="M7 7l1 13h8l1-13" /><path d="M10.5 10.5v6M13.5 10.5v6" /></>,
  plus: <><path d="M12 5v14" /><path d="M5 12h14" /></>,
  film: <><rect x="3.5" y="5" width="17" height="14" rx="2" /><path d="M8 5v14M16 5v14M3.5 9.5H8M3.5 14.5H8M16 9.5h4.5M16 14.5h4.5" /></>,
  lock: <><rect x="5" y="10.5" width="14" height="9.5" rx="2" /><path d="M8.5 10.5V8a3.5 3.5 0 0 1 7 0v2.5" /></>,
  chevron: <path d="m9 6 6 6-6 6" />,
  snapshot: <><path d="M4 8.5h3l1.5-2.5h7L17 8.5h3v10.5H4V8.5Z" /><circle cx="12" cy="13.5" r="3.2" /><path d="M18 5v3M16.5 6.5h3" /></>,
  file: <><path d="M6 3.5h8l4 4v13H6v-17Z" /><path d="M14 3.5v4h4" /></>,
};

export function Icon({ name, size = 18, ...rest }: { name: IconName; size?: number } & SVGProps<SVGSVGElement>) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.7"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      {...rest}
    >
      {PATHS[name]}
    </svg>
  );
}

export function BrandMark({ size = 34 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 48 48" aria-hidden="true" className="brand-mark">
      <defs>
        <radialGradient id="ts-brand-gradient" cx="42%" cy="40%" r="68%">
          <stop offset="0" stopColor="#ffc56d" />
          <stop offset="0.42" stopColor="#ff6a3d" />
          <stop offset="0.82" stopColor="#7b2147" />
          <stop offset="1" stopColor="#17131d" />
        </radialGradient>
      </defs>
      <circle cx="24" cy="24" r="22" fill="url(#ts-brand-gradient)" />
      <circle cx="24" cy="24" r="16.5" fill="none" stroke="rgba(13,12,17,0.36)" strokeWidth="1.2" />
      <path d="M7.5 24c4.2-8 8.2-8 12.3 0s8.2 8 12.3 0 6-6 8.4-1.8" fill="none" stroke="#fff4e5" strokeWidth="2.8" strokeLinecap="round" />
      <circle cx="24" cy="24" r="2.4" fill="#e8ff62" stroke="#0d0c11" strokeWidth="0.8" />
    </svg>
  );
}
