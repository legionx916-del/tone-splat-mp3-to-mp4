import type { EffectKind, LayerDefinition, LayerParamValue, StudioProject } from '@tonesplat/engine-core';
import { numParam, strParam } from '@tonesplat/engine-core';

interface Props {
  project: StudioProject;
  selectedLayerId: string;
  onSelect: (layerId: string) => void;
  onUpdate: (layerId: string, patch: Partial<LayerDefinition>, paramsPatch?: Record<string, LayerParamValue>) => void;
}

interface ParamSpec {
  key: string;
  label: string;
  min: number;
  max: number;
  step: number;
  hint?: string;
}

const PARAMS: Record<EffectKind, ParamSpec[]> = {
  impasto: [
    { key: 'strength', label: 'Relief strength', min: 0, max: 1.5, step: 0.01 },
    { key: 'lightAngle', label: 'Raking light angle', min: -3.14, max: 3.14, step: 0.01, hint: 'radians' },
    { key: 'ridge', label: 'Ridge / specular', min: 0, max: 2, step: 0.01 },
    { key: 'displacement', label: 'Paint displacement', min: 0, max: 0.05, step: 0.001 },
  ],
  ripples: [
    { key: 'frequency', label: 'Ring frequency', min: 4, max: 80, step: 0.5 },
    { key: 'amplitude', label: 'Warp amplitude', min: 0, max: 0.06, step: 0.001 },
    { key: 'centerX', label: 'Origin X', min: 0, max: 1, step: 0.01 },
    { key: 'centerY', label: 'Origin Y', min: 0, max: 1, step: 0.01 },
    { key: 'beatWarp', label: 'Beat-phase warp', min: 0, max: 1.5, step: 0.01 },
  ],
  splat: [
    { key: 'rings', label: 'Ring train', min: 1, max: 6, step: 0.1 },
    { key: 'frequency', label: 'Radial frequency', min: 2, max: 18, step: 0.1 },
    { key: 'width', label: 'Shockwave width', min: 0.02, max: 0.3, step: 0.005 },
    { key: 'amplitude', label: 'Splat displacement', min: 0, max: 0.08, step: 0.001 },
    { key: 'glow', label: 'Ember glow', min: 0, max: 1.5, step: 0.01 },
  ],
  particles: [
    { key: 'density', label: 'Fleck density', min: 6, max: 64, step: 1 },
    { key: 'speed', label: 'Drift speed', min: 0, max: 1.5, step: 0.01 },
    { key: 'size', label: 'Fleck size', min: 0.001, max: 0.012, step: 0.0002 },
    { key: 'edgeGate', label: 'Edge gate', min: 0, max: 1, step: 0.01, hint: '1 = only from high-contrast edges' },
  ],
  feedback: [
    { key: 'zoom', label: 'Trail zoom', min: 0, max: 0.04, step: 0.001 },
    { key: 'swirl', label: 'Trail swirl', min: -0.5, max: 0.5, step: 0.01 },
    { key: 'decay', label: 'Trail decay', min: 0, max: 0.95, step: 0.01 },
    { key: 'chroma', label: 'Colour split', min: 0, max: 0.6, step: 0.01 },
  ],
  cameraWarp: [
    { key: 'warp', label: 'Warp amount', min: 0, max: 0.08, step: 0.001 },
    { key: 'opacity', label: 'Layer opacity', min: 0, max: 1, step: 0.01 },
    { key: 'mirror', label: 'Mirror camera', min: 0, max: 1, step: 1 },
  ],
  lyrics: [
    { key: 'opacity', label: 'Overlay opacity', min: 0, max: 1, step: 0.01 },
    { key: 'scale', label: 'Type scale', min: 0.5, max: 1.4, step: 0.01 },
    { key: 'highlight', label: 'Word glow / highlight', min: 0, max: 1, step: 0.01 },
  ],
  colorEmission: [
    { key: 'hueShift', label: 'Hue drift', min: -0.5, max: 0.5, step: 0.01 },
    { key: 'saturation', label: 'Saturation', min: 0.5, max: 1.6, step: 0.01 },
    { key: 'contrast', label: 'Contrast', min: 0.6, max: 1.6, step: 0.01 },
    { key: 'glow', label: 'Tint emission', min: 0, max: 1.2, step: 0.01 },
    { key: 'tintR', label: 'Tint · red', min: 0, max: 1, step: 0.01 },
    { key: 'tintG', label: 'Tint · green', min: 0, max: 1, step: 0.01 },
    { key: 'tintB', label: 'Tint · blue', min: 0, max: 1, step: 0.01 },
  ],
};

const DESCRIPTIONS: Record<EffectKind, string> = {
  impasto: 'Derived height and normal maps catch raking light; edge and focal pins keep paint ridges locked.',
  ripples: 'Concentric radial ripples bend the artwork. Bass or another band drives the warp depth.',
  splat: 'Expanding transient shockwaves add ember light and radial displacement from the focal origin.',
  particles: 'Flecks spawn in high-contrast regions and stream outward. Gate them by the edge pin mask.',
  feedback: 'Ping-pong FBO trails copy the previous rendered frame through zoom, swirl, and colour split.',
  cameraWarp: 'Live camera or the saved alpha snapshot blends in NORMAL, ADD, SCREEN, or MASKED mode.',
  lyrics: 'Word-level lyric texture burns into preview and export at the same position and opacity.',
  colorEmission: 'Hue drift, grade, and tinted emission respond to the chosen band without touching source pixels.',
};

const BAND_LABELS: Record<string, string> = {
  bass: 'Bass · 20–250 Hz',
  mids: 'Mids · 250–2000 Hz',
  highs: 'Highs · 2–16 kHz',
  rms: 'RMS · full mix level',
  transient: 'Transient · spectral flux',
  beatPhase: 'Beat phase · 0→1',
};

const PIN_LABELS: Record<string, string> = {
  none: 'No pin mask',
  edges: 'Edges pinned',
  focal: 'Focal centre pinned',
  edgeFocal: 'Edges + focal pinned',
  border: 'Border pinned',
};

const BLEND_LABELS: Record<string, string> = {
  NORMAL: 'NORMAL',
  ADD: 'ADD',
  SCREEN: 'SCREEN',
  MASKED: 'MASKED',
};

function fmt(v: number, step: number): string {
  if (step >= 1) return String(Math.round(v));
  if (step >= 0.1) return v.toFixed(1);
  if (step >= 0.01) return v.toFixed(2);
  if (step >= 0.001) return v.toFixed(3);
  return v.toFixed(4);
}

export function LayerInspector({ project, selectedLayerId, onSelect, onUpdate }: Props) {
  const selected = project.layers.find((l) => l.layerId === selectedLayerId) ?? project.layers[0];
  const specs = PARAMS[selected.kind];

  return (
    <div className="layer-inspector">
      <div className="inspector-intro">
        <span className="eyebrow">MODULATION STACK</span>
        <p>Every effect reads one <code>LayerModulation</code> record. Timing comes only from the shared frame envelope.</p>
      </div>

      <div className="layer-list" role="listbox" aria-label="Effect layers">
        {project.layers.map((layer) => (
          <div
            key={layer.layerId}
            role="option"
            aria-selected={layer.layerId === selected.layerId}
            tabIndex={0}
            className={`layer-row ${layer.layerId === selected.layerId ? 'is-selected' : ''} ${layer.enabled ? '' : 'is-off'}`}
            onClick={() => onSelect(layer.layerId)}
            onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onSelect(layer.layerId); } }}
          >
            <span className="layer-dot" data-kind={layer.kind} />
            <span className="layer-row-copy">
              <span className="layer-row-name">{layer.name}</span>
              <span className="layer-row-meta">{layer.bandSource} · {layer.blendMode}{layer.exportVisible ? '' : ' · preview only'}</span>
            </span>
            <button
              type="button"
              className={`switch ${layer.enabled ? 'is-on' : ''}`}
              aria-label={`${layer.enabled ? 'Disable' : 'Enable'} ${layer.name}`}
              aria-pressed={layer.enabled}
              onClick={(e) => { e.stopPropagation(); onUpdate(layer.layerId, { enabled: !layer.enabled }); }}
            >
              <span />
            </button>
          </div>
        ))}
      </div>

      <div className="layer-editor">
        <div className="layer-editor-head">
          <div>
            <h3>{selected.name}</h3>
            <p>{DESCRIPTIONS[selected.kind]}</p>
          </div>
          <span className="kind-tag">{selected.kind}</span>
        </div>

        <div className="control-grid">
          <label className="field">
            <span className="field-label">Band source</span>
            <select className="select" value={selected.bandSource} onChange={(e) => onUpdate(selected.layerId, { bandSource: e.target.value as LayerDefinition['bandSource'] })}>
              {Object.entries(BAND_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field-label">Blend mode</span>
            <select className="select" value={selected.blendMode} onChange={(e) => onUpdate(selected.layerId, { blendMode: e.target.value as LayerDefinition['blendMode'] })}>
              {Object.entries(BLEND_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field-label">Pin mask</span>
            <select className="select" value={selected.pinMaskId} onChange={(e) => onUpdate(selected.layerId, { pinMaskId: e.target.value as LayerDefinition['pinMaskId'] })}>
              {Object.entries(PIN_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field-label">Flow speed</span>
            <div className="slider-wrap">
              <input type="range" min={-1.5} max={1.5} step={0.01} value={selected.flowSpeed} onChange={(e) => onUpdate(selected.layerId, { flowSpeed: Number(e.target.value) })} />
              <output>{selected.flowSpeed.toFixed(2)}</output>
            </div>
          </label>
        </div>

        <label className="field intensity-field">
          <span className="field-label">Intensity <em>{selected.intensity.toFixed(2)}</em></span>
          <input type="range" min={0} max={1} step={0.01} value={selected.intensity} onChange={(e) => onUpdate(selected.layerId, { intensity: Number(e.target.value) })} />
        </label>

        <div className="param-stack">
          {selected.kind === 'lyrics' && (
            <label className="field">
              <span className="field-label">Karaoke style</span>
              <select className="select" value={strParam(selected, 'style', 'editorial')} onChange={(e) => onUpdate(selected.layerId, {}, { style: e.target.value })}>
                <option value="editorial">Editorial — large serif</option>
                <option value="bold">Bold — uppercase statement</option>
                <option value="minimal">Minimal — quiet lower third</option>
                <option value="neon">Neon — cyan / pink glow</option>
              </select>
            </label>
          )}
          {specs.map((spec) => {
            const value = numParam(selected, spec.key, (spec.min + spec.max) / 2);
            return (
              <label className="field" key={spec.key}>
                <span className="field-label">{spec.label} <em>{spec.hint ?? ''}</em></span>
                <div className="slider-wrap">
                  <input type="range" min={spec.min} max={spec.max} step={spec.step} value={value} onChange={(e) => onUpdate(selected.layerId, {}, { [spec.key]: Number(e.target.value) })} />
                  <output>{fmt(value, spec.step)}</output>
                </div>
              </label>
            );
          })}
        </div>

        <div className="layer-foot">
          <label className="check-line">
            <input type="checkbox" checked={selected.exportVisible} onChange={(e) => onUpdate(selected.layerId, { exportVisible: e.target.checked })} />
            <span>Include in MP4 export</span>
          </label>
          <label className="seed-field">
            <span className="field-label">Seed</span>
            <input className="text-input text-input--num" type="number" step={1} value={selected.seed} onChange={(e) => onUpdate(selected.layerId, { seed: Math.round(Number(e.target.value) || 0) })} />
          </label>
        </div>
      </div>
    </div>
  );
}
