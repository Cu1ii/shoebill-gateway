export function formatUsd(value: number): string {
  const safe = Number.isFinite(value) && value > 0 ? value : 0;
  if (safe === 0) return '$0.00';
  if (safe < 0.01) return `$${safe.toFixed(6)}`;
  if (safe < 1) return `$${safe.toFixed(4)}`;
  const fixed4 = safe.toFixed(4).replace(/0+$/, '');
  const parts = fixed4.split('.');
  if (!parts[1] || parts[1].length < 2) {
    return `$${safe.toFixed(2)}`;
  }
  return `$${fixed4}`;
}

export function formatUsdExact(value: number): string {
  const safe = Number.isFinite(value) && value > 0 ? value : 0;
  return `$${safe.toFixed(6)}`;
}

export function formatPricePerMillion(value: number): string {
  const safe = Number.isFinite(value) && value > 0 ? value : 0;
  if (safe === 0) return '$0';
  if (safe >= 1) {
    const trimmed = safe.toFixed(6).replace(/0+$/, '').replace(/\.$/, '');
    return `$${trimmed}`;
  }
  return `$${safe.toFixed(6).replace(/0+$/, '').replace(/\.$/, '')}`;
}

export function hasAtMostDecimals(value: number, maxDecimals: number): boolean {
  if (!Number.isFinite(value)) return false;
  const str = String(value);
  if (/e/i.test(str)) {
    const fixed = value.toFixed(maxDecimals);
    return Math.abs(Number(fixed) - value) < 1e-12;
  }
  const dot = str.indexOf('.');
  if (dot < 0) return true;
  return str.length - dot - 1 <= maxDecimals;
}
