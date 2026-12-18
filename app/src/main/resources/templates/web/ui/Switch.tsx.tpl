'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface SwitchProps {
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  label?: string;
  disabled?: boolean;
  className?: string;
}

export function Switch({ checked, onCheckedChange, label, disabled = false, className }: SwitchProps) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label || 'Toggle'}
      disabled={disabled}
      onClick={() => onCheckedChange(!checked)}
      className={cn(
        'adam-interactive inline-flex min-h-[44px] items-center gap-2.5 disabled:pointer-events-none disabled:opacity-50',
        className,
      )}
    >
      <span
        className={cn(
          'relative inline-flex h-6 w-11 shrink-0 items-center rounded-full border transition-colors',
          checked
            ? 'border-transparent bg-[var(--accent)]'
            : 'border-[var(--border)] bg-[var(--surface-elevated)]',
        )}
      >
        <span
          className={cn(
            'inline-block h-4.5 w-4.5 rounded-full bg-white shadow-sm transition-transform duration-150',
            checked ? 'translate-x-5' : 'translate-x-0.5',
          )}
        />
      </span>
      {label ? <span className="text-sm text-[var(--ink)]">{label}</span> : null}
    </button>
  );
}
