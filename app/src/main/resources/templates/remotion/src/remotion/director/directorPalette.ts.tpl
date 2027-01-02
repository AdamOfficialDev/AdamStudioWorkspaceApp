export interface ScenePaletteValidationResult {
  valid: boolean;
  uniqueColors: string[];
  colorCount: number;
  maxColors: number;
  reason?: string;
}

export interface ContrastGradientValidationResult {
  valid: boolean;
  stops: string[];
  contrastRatio: number;
  luminanceDelta: number;
  reason?: string;
}

const HEX_COLOR_REGEX = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i;

export function normalizeHexColor(input: string): string | null {
  const trimmed = (input ?? '').trim().toLowerCase();
  const match = HEX_COLOR_REGEX.exec(trimmed);
  if (!match) return null;
  const body = match[1];
  if (body.length === 3) {
    return `#${body[0]}${body[0]}${body[1]}${body[1]}${body[2]}${body[2]}`;
  }
  return `#${body}`;
}

export function parseHexRgb(hex: string): [number, number, number] | null {
  const normalized = normalizeHexColor(hex);
  if (!normalized) return null;
  const r = parseInt(normalized.slice(1, 3), 16);
  const g = parseInt(normalized.slice(3, 5), 16);
  const b = parseInt(normalized.slice(5, 7), 16);
  return [r, g, b];
}

const srgbToLinear = (channel: number): number => {
  const c = channel / 255;
  return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
};

export function parseHexLuminance(hex: string): number {
  const rgb = parseHexRgb(hex);
  if (!rgb) return 0;
  return (
    0.2126 * srgbToLinear(rgb[0]) +
    0.7152 * srgbToLinear(rgb[1]) +
    0.0722 * srgbToLinear(rgb[2])
  );
}

export function computeContrastRatio(hexA: string, hexB: string): number {
  const l1 = parseHexLuminance(hexA);
  const l2 = parseHexLuminance(hexB);
  const bright = Math.max(l1, l2);
  const dark = Math.min(l1, l2);
  return (bright + 0.05) / (dark + 0.05);
}

/**
 * Enforces strict max 3 unique colors per scene:
 * 1 dominant + 1 high-contrast accent + 1 neutral/background.
 */
export function validateScenePalette(
  colors: readonly string[],
  maxColors = 3,
): ScenePaletteValidationResult {
  const limit = Math.max(1, Math.round(maxColors));
  const seen = new Set<string>();
  const uniqueColors: string[] = [];
  for (let i = 0; i < colors.length; i += 1) {
    const norm = normalizeHexColor(colors[i]);
    if (!norm || seen.has(norm)) continue;
    seen.add(norm);
    uniqueColors.push(norm);
  }
  if (uniqueColors.length > limit) {
    return {
      valid: false,
      uniqueColors,
      colorCount: uniqueColors.length,
      maxColors: limit,
      reason: `Palet scene memakai ${uniqueColors.length} warna unik (maks ${limit}: 1 dominan + 1 aksen + 1 netral/bg).`,
    };
  }
  return {
    valid: true,
    uniqueColors,
    colorCount: uniqueColors.length,
    maxColors: limit,
  };
}

/**
 * Validates a gradient against the studio rule:
 * - Maximum 2 color stops (no 3+ stop rainbow / AI slop gradients)
 * - Stops must have high contrast (contrastRatio >= 3.0 OR luminanceDelta >= 0.22)
 *   so muddy dark-to-dark or near-identical washes are rejected.
 */
export function validateContrastGradient(
  stops: readonly string[],
  minContrastRatio = 3.0,
  minLuminanceDelta = 0.22,
): ContrastGradientValidationResult {
  const normalizedStops = stops
    .map((s) => normalizeHexColor(s))
    .filter((s): s is string => s !== null);

  if (normalizedStops.length < 2) {
    return {
      valid: false,
      stops: normalizedStops,
      contrastRatio: 1,
      luminanceDelta: 0,
      reason: 'Gradient membutuhkan tepat 2 stop warna hex kontras tinggi.',
    };
  }
  if (normalizedStops.length > 2) {
    return {
      valid: false,
      stops: normalizedStops,
      contrastRatio: 1,
      luminanceDelta: 0,
      reason: `Gradient memiliki ${normalizedStops.length} stop warna (maks 2 stop — hindari gradasi pelangi 3+ warna).`,
    };
  }
  const [a, b] = normalizedStops;
  const lumA = parseHexLuminance(a);
  const lumB = parseHexLuminance(b);
  const luminanceDelta = Math.abs(lumA - lumB);
  const contrastRatio = computeContrastRatio(a, b);
  const passesContrast =
    contrastRatio >= minContrastRatio || luminanceDelta >= minLuminanceDelta;

  if (!passesContrast) {
    return {
      valid: false,
      stops: [a, b],
      contrastRatio: Number(contrastRatio.toFixed(2)),
      luminanceDelta: Number(luminanceDelta.toFixed(3)),
      reason: `Kontras gradient terlalu rendah (${contrastRatio.toFixed(2)}:1, delta lum ${luminanceDelta.toFixed(2)}) — tolak gradasi gelap-ke-gelap/kusam.`,
    };
  }

  return {
    valid: true,
    stops: [a, b],
    contrastRatio: Number(contrastRatio.toFixed(2)),
    luminanceDelta: Number(luminanceDelta.toFixed(3)),
  };
}

/**
 * Returns a clean CSS 2-stop high-contrast linear-gradient string when valid,
 * or safely falls back to crisp solid `stopA` when contrast/stop count fails.
 */
export function buildTwoStopContrastGradient(
  stopA: string,
  stopB: string,
  angleDeg = 135,
): string {
  const check = validateContrastGradient([stopA, stopB]);
  if (!check.valid) {
    return normalizeHexColor(stopA) ?? '#0b0f1c';
  }
  const safeAngle = Number.isFinite(angleDeg) ? Math.round(angleDeg) : 135;
  return `linear-gradient(${safeAngle}deg, ${check.stops[0]} 0%, ${check.stops[1]} 100%)`;
}
