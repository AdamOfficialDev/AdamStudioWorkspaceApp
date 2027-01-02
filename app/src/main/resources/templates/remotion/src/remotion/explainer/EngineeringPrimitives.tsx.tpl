import React from 'react';
import { interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';

export interface DiagramCameraFocus {
  /** Target center X in SVG viewBox coordinates (0..width). */
  focusX: number;
  /** Target center Y in SVG viewBox coordinates (0..height). */
  focusY: number;
  /** Zoom magnification (1 = full frame, 2.2 = close-up inspection). */
  zoom: number;
}

export interface DiagramCameraRigProps {
  width: number;
  height: number;
  focus: DiagramCameraFocus;
  backgroundHex?: string;
  children: React.ReactNode;
}

/**
 * Shared SVG camera rig that smoothly pans and zooms onto any mechanical sub-assembly.
 */
export const DiagramCameraRig: React.FC<DiagramCameraRigProps> = ({
  width,
  height,
  focus,
  backgroundHex = '#0b1120',
  children,
}) => {
  const safeZoom = Math.max(0.6, Math.min(4, Number.isFinite(focus.zoom) ? focus.zoom : 1));
  const cx = width * 0.5;
  const cy = height * 0.5;
  const tx = cx - focus.focusX * safeZoom;
  const ty = cy - focus.focusY * safeZoom;
  return (
    <svg
      width="100%"
      height="100%"
      viewBox={`0 0 ${Math.max(1, width)} ${Math.max(1, height)}`}
      style={{ display: 'block', backgroundColor: backgroundHex, overflow: 'hidden' }}
    >
      <g transform={`translate(${tx.toFixed(1)} ${ty.toFixed(1)}) scale(${safeZoom.toFixed(3)})`}>
        {children}
      </g>
    </svg>
  );
};

export interface CutawayPeelProps {
  /** 0 = closed shell, 1 = fully peeled cutaway revealing internal mechanism. */
  revealProgress: number;
  x: number;
  y: number;
  width: number;
  height: number;
  shellColor: string;
  strokeColor: string;
  rx?: number;
  label?: string;
}

/**
 * Animated outer shell casing that peels away cleanly along a horizontal clip plane.
 */
export const CutawayPeel: React.FC<CutawayPeelProps> = ({
  revealProgress,
  x,
  y,
  width,
  height,
  shellColor,
  strokeColor,
  rx = 22,
  label,
}) => {
  const p = Math.max(0, Math.min(1, revealProgress));
  const remainingWidth = width * (1 - p);
  const peelOffsetX = p * 26;
  const shellOpacity = Math.max(0, 1 - p * 0.15);
  return (
    <g opacity={shellOpacity}>
      {remainingWidth > 2 ? (
        <g transform={`translate(${peelOffsetX.toFixed(1)} 0)`}>
          <rect
            x={x + width * p}
            y={y}
            width={remainingWidth}
            height={height}
            rx={rx}
            fill={shellColor}
            stroke={strokeColor}
            strokeWidth={5}
          />
          {label && p < 0.4 ? (
            <text
              x={x + width * 0.5}
              y={y + height * 0.5}
              textAnchor="middle"
              dominantBaseline="middle"
              fill={strokeColor}
              fontSize={28}
              fontWeight={800}
            >
              {label}
            </text>
          ) : null}
        </g>
      ) : null}
      {/* Crisp cutaway seam line */}
      {p > 0.04 && p < 0.98 ? (
        <line
          x1={x + width * p + peelOffsetX * 0.4}
          y1={y - 6}
          x2={x + width * p + peelOffsetX * 0.4}
          y2={y + height + 6}
          stroke={strokeColor}
          strokeWidth={4}
          strokeDasharray="10 8"
        />
      ) : null}
    </g>
  );
};

export type RotatingAssemblyKind = 'gear' | 'drum' | 'pulley' | 'fan' | 'piston';

export interface RotatingAssemblyProps {
  kind: RotatingAssemblyKind;
  cx: number;
  cy: number;
  radius: number;
  rpm: number;
  color: string;
  accentColor: string;
  teeth?: number;
  direction?: 1 | -1;
  phaseOffsetDeg?: number;
  /** Optional pre-integrated cumulative angle in degrees (prevents jumps on RPM/direction changes). */
  angleDeg?: number;
}

/**
 * Deterministically integrates angular velocity (deg/s) from frame 0..`frame`
 * using midpoint sampling so random-access Remotion rendering never teleports
 * when RPM ramps or rotation direction reverses.
 */
export function computeIntegratedRotationDeg(
  frame: number,
  fps: number,
  sampleVelocityDegPerSec: (frameIdx: number) => number,
  phaseOffsetDeg = 0,
): number {
  const safeFps = Math.max(1, fps || 30);
  const clampedFrame = Math.max(0, Math.floor(Number.isFinite(frame) ? frame : 0));
  const dt = 1 / safeFps;
  let angle = phaseOffsetDeg;
  for (let i = 0; i < clampedFrame; i += 1) {
    const vMid = sampleVelocityDegPerSec(i + 0.5);
    if (Number.isFinite(vMid)) {
      angle += vMid * dt;
    }
  }
  return angle;
}

/**
 * Physics-synced rotating mechanical element driven by actual RPM and composition frame/fps.
 */
export const RotatingAssembly: React.FC<RotatingAssemblyProps> = ({
  kind,
  cx,
  cy,
  radius,
  rpm,
  color,
  accentColor,
  teeth = 12,
  direction = 1,
  phaseOffsetDeg = 0,
  angleDeg,
}) => {
  const frame = useCurrentFrame();
  const { fps } = useVideoConfig();
  const timeSec = frame / Math.max(1, fps);
  const degPerSec = (rpm / 60) * 360 * direction;
  const angle = typeof angleDeg === 'number' && Number.isFinite(angleDeg)
    ? angleDeg
    : phaseOffsetDeg + timeSec * degPerSec;

  if (kind === 'piston') {
    const stroke = Math.sin((angle * Math.PI) / 180) * radius * 0.52;
    return (
      <g transform={`translate(${cx} ${cy})`}>
        <rect
          x={-radius * 0.48}
          y={-radius}
          width={radius * 0.96}
          height={radius * 2}
          rx={10}
          fill="none"
          stroke={accentColor}
          strokeWidth={5}
        />
        <rect
          x={-radius * 0.4}
          y={stroke - radius * 0.25}
          width={radius * 0.8}
          height={radius * 0.5}
          rx={6}
          fill={color}
          stroke={accentColor}
          strokeWidth={4}
        />
        <line
          x1={0}
          y1={stroke + radius * 0.25}
          x2={0}
          y2={radius * 1.15}
          stroke={accentColor}
          strokeWidth={8}
          strokeLinecap="round"
        />
      </g>
    );
  }

  return (
    <g transform={`translate(${cx} ${cy}) rotate(${angle.toFixed(2)})`}>
      {kind === 'gear' ? (
        <>
          {Array.from({ length: Math.max(6, teeth) }).map((_, i) => {
            const tAngle = (360 / Math.max(6, teeth)) * i;
            return (
              <rect
                key={i}
                x={-radius * 0.14}
                y={-radius * 1.16}
                width={radius * 0.28}
                height={radius * 0.34}
                rx={4}
                fill={color}
                stroke={accentColor}
                strokeWidth={3}
                transform={`rotate(${tAngle})`}
              />
            );
          })}
          <circle cx={0} cy={0} r={radius * 0.88} fill={color} stroke={accentColor} strokeWidth={5} />
          <circle cx={0} cy={0} r={radius * 0.34} fill="#0b1120" stroke={accentColor} strokeWidth={4} />
        </>
      ) : null}

      {kind === 'drum' ? (
        <>
          <circle cx={0} cy={0} r={radius} fill={color} stroke={accentColor} strokeWidth={7} />
          <circle cx={0} cy={0} r={radius * 0.82} fill="none" stroke={accentColor} strokeWidth={3} strokeDasharray="16 10" />
          {[0, 120, 240].map((deg) => (
            <path
              key={deg}
              d={`M ${-radius * 0.12} ${-radius * 0.8} L ${radius * 0.12} ${-radius * 0.8} L 0 ${-radius * 0.56} Z`}
              fill={accentColor}
              transform={`rotate(${deg})`}
            />
          ))}
          {Array.from({ length: 12 }).map((_, i) => {
            const a = (i / 12) * Math.PI * 2;
            const px = Math.cos(a) * radius * 0.54;
            const py = Math.sin(a) * radius * 0.54;
            return <circle key={i} cx={px} cy={py} r={radius * 0.05} fill={accentColor} opacity={0.72} />;
          })}
        </>
      ) : null}

      {kind === 'pulley' ? (
        <>
          <circle cx={0} cy={0} r={radius} fill={color} stroke={accentColor} strokeWidth={6} />
          <line x1={-radius * 0.82} y1={0} x2={radius * 0.82} y2={0} stroke={accentColor} strokeWidth={6} />
          <line x1={0} y1={-radius * 0.82} x2={0} y2={radius * 0.82} stroke={accentColor} strokeWidth={6} />
          <circle cx={0} cy={0} r={radius * 0.24} fill={accentColor} />
        </>
      ) : null}

      {kind === 'fan' ? (
        <>
          {[0, 90, 180, 270].map((deg) => (
            <ellipse
              key={deg}
              cx={0}
              cy={-radius * 0.55}
              rx={radius * 0.24}
              ry={radius * 0.44}
              fill={color}
              stroke={accentColor}
              strokeWidth={4}
              transform={`rotate(${deg})`}
            />
          ))}
          <circle cx={0} cy={0} r={radius * 0.22} fill={accentColor} />
        </>
      ) : null}
    </g>
  );
};

export type ParticleFlowKind = 'water' | 'foam' | 'drain' | 'electric' | 'heat' | 'sound-wave';

export interface ParticleFlowSystemProps {
  kind: ParticleFlowKind;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  count?: number;
  speed?: number;
  color: string;
  active?: boolean;
}

/**
 * Deterministic CPU-safe particle stream connecting two diagram nodes.
 */
export const ParticleFlowSystem: React.FC<ParticleFlowSystemProps> = ({
  kind,
  x1,
  y1,
  x2,
  y2,
  count = 10,
  speed = 0.035,
  color,
  active = true,
}) => {
  const frame = useCurrentFrame();
  if (!active) return null;
  const safeCount = Math.max(2, Math.min(36, count));
  const dx = x2 - x1;
  const dy = y2 - y1;
  const len = Math.max(1, Math.hypot(dx, dy));
  const nx = -dy / len;
  const ny = dx / len;

  return (
    <g>
      <line
        x1={x1}
        y1={y1}
        x2={x2}
        y2={y2}
        stroke={color}
        strokeWidth={kind === 'electric' ? 3 : 6}
        strokeDasharray={kind === 'drain' ? '12 10' : undefined}
        opacity={0.28}
        strokeLinecap="round"
      />
      {Array.from({ length: safeCount }).map((_, idx) => {
        const t = ((idx / safeCount) + frame * speed) % 1;
        const wobble =
          kind === 'heat' || kind === 'sound-wave'
            ? Math.sin(t * Math.PI * 4 + idx) * 10
            : kind === 'foam'
              ? Math.cos(t * Math.PI * 3 + idx * 1.4) * 8
              : 0;
        const px = x1 + dx * t + nx * wobble;
        const py = y1 + dy * t + ny * wobble;
        const radius =
          kind === 'foam' ? 9 + (idx % 3) * 3 : kind === 'water' || kind === 'drain' ? 7 : 6;
        if (kind === 'sound-wave') {
          return (
            <circle
              key={idx}
              cx={px}
              cy={py}
              r={10 + t * 22}
              fill="none"
              stroke={color}
              strokeWidth={3}
              opacity={1 - t}
            />
          );
        }
        return (
          <circle
            key={idx}
            cx={px}
            cy={py}
            r={radius}
            fill={color}
            opacity={Math.max(0.2, Math.sin(t * Math.PI))}
          />
        );
      })}
    </g>
  );
};

export interface ForceArrowAndGaugeProps {
  x: number;
  y: number;
  valueLabel: string;
  title: string;
  /** Progress ratio 0..1 controlling gauge arc fill. */
  ratio: number;
  color: string;
  neutralColor?: string;
}

/**
 * Clean telemetry gauge + force readout chip for engineering explainers.
 */
export const ForceArrowAndGauge: React.FC<ForceArrowAndGaugeProps> = ({
  x,
  y,
  valueLabel,
  title,
  ratio,
  color,
  neutralColor = '#f8fafc',
}) => {
  const clamped = Math.max(0, Math.min(1, ratio));
  const arcR = 52;
  const halfCirc = Math.PI * arcR;
  const dashOffset = halfCirc * (1 - clamped);
  return (
    <g transform={`translate(${x} ${y})`}>
      <rect x={-78} y={-68} width={156} height={116} rx={16} fill="#111827" stroke={color} strokeWidth={3} />
      <path
        d={`M ${-arcR} 8 A ${arcR} ${arcR} 0 0 1 ${arcR} 8`}
        fill="none"
        stroke="rgba(255,255,255,0.16)"
        strokeWidth={11}
        strokeLinecap="round"
      />
      <path
        d={`M ${-arcR} 8 A ${arcR} ${arcR} 0 0 1 ${arcR} 8`}
        fill="none"
        stroke={color}
        strokeWidth={11}
        strokeLinecap="round"
        strokeDasharray={halfCirc}
        strokeDashoffset={dashOffset}
      />
      <text x={0} y={2} textAnchor="middle" fill={neutralColor} fontSize={26} fontWeight={900}>
        {valueLabel}
      </text>
      <text x={0} y={32} textAnchor="middle" fill={color} fontSize={14} fontWeight={800}>
        {title.toUpperCase()}
      </text>
    </g>
  );
};

export interface TrackedCalloutLineProps {
  targetX: number;
  targetY: number;
  labelX: number;
  labelY: number;
  title: string;
  subtitle?: string;
  color: string;
  textColor?: string;
  progress?: number;
}

/**
 * Leader-line callout anchored to a mechanical component coordinate.
 */
export const TrackedCalloutLine: React.FC<TrackedCalloutLineProps> = ({
  targetX,
  targetY,
  labelX,
  labelY,
  title,
  subtitle,
  color,
  textColor = '#f8fafc',
  progress = 1,
}) => {
  const p = Math.max(0, Math.min(1, progress));
  if (p <= 0.02) return null;
  const elbowX = targetX + (labelX - targetX) * 0.48;
  const alignRight = labelX < targetX;
  const anchor = alignRight ? 'end' : 'start';
  const textPadX = alignRight ? labelX - 12 : labelX + 12;
  return (
    <g opacity={p}>
      <circle cx={targetX} cy={targetY} r={10} fill={color} />
      <circle cx={targetX} cy={targetY} r={18} fill="none" stroke={color} strokeWidth={3} opacity={0.5} />
      <polyline
        points={`${targetX},${targetY} ${elbowX},${labelY} ${labelX},${labelY}`}
        fill="none"
        stroke={color}
        strokeWidth={4}
        strokeLinejoin="round"
        strokeLinecap="round"
      />
      <text x={textPadX} y={labelY - 6} textAnchor={anchor} fill={textColor} fontSize={26} fontWeight={900}>
        {title}
      </text>
      {subtitle ? (
        <text x={textPadX} y={labelY + 22} textAnchor={anchor} fill={color} fontSize={18} fontWeight={700}>
          {subtitle}
        </text>
      ) : null}
    </g>
  );
};

export interface WashingMachineExplainerDemoProps {
  /** Normalized phase progress 0..1 across the washing machine cycle. */
  accentHex?: string;
  secondaryHex?: string;
  backgroundHex?: string;
  title?: string;
  subtitle?: string;
}

/**
 * Reference showcase demonstrating all EngineeringPrimitives together:
 * cutaway peel -> water intake -> wash tumble -> centrifugal spin dry.
 * Strictly obeys max 3-color scene budget (background + accent + neutral).
 */
export const WashingMachineExplainerDemo: React.FC<WashingMachineExplainerDemoProps> = ({
  accentHex = '#38bdf8',
  backgroundHex = '#0b1120',
  title = 'Cara Kerja Mesin Cuci',
  subtitle = 'Intake Air • Putaran Drum • Gaya Sentrifugal',
}) => {
  const frame = useCurrentFrame();
  const { fps, durationInFrames } = useVideoConfig();
  const safeDur = Math.max(30, durationInFrames || 180);
  const progress = Math.max(0, Math.min(1, frame / Math.max(1, safeDur - 1)));

  const reveal = spring({ frame: Math.max(0, frame - 8), fps, config: { damping: 14, stiffness: 90 } });
  const isIntake = progress >= 0.16 && progress < 0.45;
  const isWash = progress >= 0.35 && progress < 0.72;
  const isSpin = progress >= 0.72;

  const rpm = isSpin ? 1200 : isWash ? 58 : 0;
  const cameraZoom = interpolate(progress, [0, 0.35, 0.7, 1], [1.0, 1.18, 1.08, 1.0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const cameraFocusY = interpolate(progress, [0, 0.35, 0.7, 1], [540, 480, 560, 540], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

  const sampleDrumVelDegPerSec = (fIdx: number): number => {
    const p = Math.max(0, Math.min(1, fIdx / Math.max(1, safeDur - 1)));
    if (p < 0.35) return 0;
    if (p < 0.72) {
      // Smooth reciprocating wash agitation (zero-crossing sinusoid, never jumps)
      const rampIn = interpolate(p, [0.35, 0.42], [0, 1], { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' });
      const washWave = Math.sin(((fIdx - safeDur * 0.35) / Math.max(12, fps * 1.5)) * Math.PI);
      const washRpm = 58 * 0.25 * rampIn * washWave;
      return (washRpm / 60) * 360;
    }
    const spinRamp = interpolate(p, [0.72, 0.84], [0, 1], { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' });
    const spinRpm = (58 + (1200 - 58) * spinRamp) * 0.25;
    return (Math.min(260, spinRpm) / 60) * 360;
  };
  const drumAngleDeg = computeIntegratedRotationDeg(frame, fps, sampleDrumVelDegPerSec, 0);
  const pulleyAngleDeg = computeIntegratedRotationDeg(frame, fps, (fIdx) => sampleDrumVelDegPerSec(fIdx) * 1.4, 0);

  const stageLabel = isSpin
    ? '4. Spin Kering (1200 RPM)'
    : isWash
      ? '3. Pencucian Bolak-Balik'
      : isIntake
        ? '2. Intake Air & Deterjen'
        : '1. Casing & Struktur Dalam';

  return (
    <div style={{ width: '100%', height: '100%', backgroundColor: backgroundHex, position: 'relative' }}>
      <DiagramCameraRig
        width={1080}
        height={1080}
        focus={{ focusX: 540, focusY: cameraFocusY, zoom: cameraZoom }}
        backgroundHex={backgroundHex}
      >
        {/* Outer machine frame */}
        <rect x={280} y={180} width={520} height={680} rx={36} fill="#111827" stroke="#f8fafc" strokeWidth={8} />
        <rect x={316} y={214} width={448} height={84} rx={16} fill="#0b1120" stroke={accentHex} strokeWidth={4} />
        <text x={540} y={266} textAnchor="middle" fill="#f8fafc" fontSize={28} fontWeight={900}>
          {stageLabel}
        </text>

        {/* Internal drum assembly */}
        <RotatingAssembly
          kind="drum"
          cx={540}
          cy={580}
          radius={196}
          rpm={rpm > 0 ? Math.min(260, rpm * 0.25) : 0}
          color="#1e293b"
          accentColor={accentHex}
          angleDeg={drumAngleDeg}
        />

        {/* Motor pulley at bottom */}
        <RotatingAssembly
          kind="pulley"
          cx={540}
          cy={806}
          radius={44}
          rpm={rpm > 0 ? Math.min(360, rpm * 0.4) : 0}
          color="#0f172a"
          accentColor={accentHex}
          angleDeg={pulleyAngleDeg}
        />
        <line x1={502} y1={806} x2={440} y2={680} stroke="#f8fafc" strokeWidth={5} />
        <line x1={578} y1={806} x2={640} y2={680} stroke="#f8fafc" strokeWidth={5} />

        {/* Particle fluid simulation */}
        <ParticleFlowSystem
          kind="water"
          x1={230}
          y1={360}
          x2={450}
          y2={460}
          color={accentHex}
          active={isIntake || isWash}
          count={12}
          speed={0.04}
        />
        <ParticleFlowSystem
          kind="foam"
          x1={420}
          y1={640}
          x2={660}
          y2={640}
          color="#f8fafc"
          active={isWash}
          count={8}
          speed={0.025}
        />
        <ParticleFlowSystem
          kind="drain"
          x1={630}
          y1={720}
          x2={860}
          y2={840}
          color={accentHex}
          active={isSpin}
          count={10}
          speed={0.055}
        />

        {/* Cutaway shell peeling open */}
        <CutawayPeel
          revealProgress={Math.min(1, reveal)}
          x={280}
          y={180}
          width={520}
          height={680}
          rx={36}
          shellColor="#1e293b"
          strokeColor="#f8fafc"
          label="MESIN CUCI"
        />

        {/* Telemetry gauge */}
        <ForceArrowAndGauge
          x={880}
          y={380}
          title="Kecepatan"
          valueLabel={`${rpm} RPM`}
          ratio={rpm / 1200}
          color={accentHex}
        />

        {/* Leader-line annotations */}
        <TrackedCalloutLine
          targetX={540}
          targetY={420}
          labelX={210}
          labelY={270}
          title="DRUM STAINLESS"
          subtitle="Lubang mikro buang air"
          color={accentHex}
          progress={Math.min(1, reveal)}
        />
        <TrackedCalloutLine
          targetX={540}
          targetY={806}
          labelX={830}
          labelY={670}
          title="MOTOR & PULLEY"
          subtitle="Penggerak dua arah"
          color={accentHex}
          progress={Math.min(1, reveal)}
        />
      </DiagramCameraRig>

      {/* Header bar */}
      <div
        style={{
          position: 'absolute',
          top: 40,
          left: 48,
          right: 48,
          pointerEvents: 'none',
          display: 'flex',
          flexDirection: 'column',
          gap: 6,
        }}
      >
        <span style={{ color: accentHex, fontSize: 22, fontWeight: 800, letterSpacing: '0.08em', textTransform: 'uppercase' }}>
          {subtitle}
        </span>
        <span style={{ color: '#f8fafc', fontSize: 52, fontWeight: 900, lineHeight: 1.08 }}>
          {title}
        </span>
      </div>
    </div>
  );
};
