'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface TextareaProps extends React.TextareaHTMLAttributes<HTMLTextAreaElement> {
  label?: string;
  error?: string;
}

export function Textarea({ label, error, id, className, rows = 4, ...props }: TextareaProps) {
  const inputId = id || React.useId();
  return (
    <div className="space-y-1.5 w-full">
      {label ? (
        <label htmlFor={inputId} className="block text-xs font-medium text-[var(--ink-muted)]">
          {label}
        </label>
      ) : null}
      <textarea
        id={inputId}
        rows={rows}
        {...props}
        className={cn(
          'w-full min-h-[96px] rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2.5 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] transition-colors focus:border-[var(--accent)] focus:outline-none',
          error ? 'border-rose-500' : '',
          className,
        )}
      />
      {error ? <p className="text-xs text-rose-600 dark:text-rose-400">{error}</p> : null}
    </div>
  );
}
