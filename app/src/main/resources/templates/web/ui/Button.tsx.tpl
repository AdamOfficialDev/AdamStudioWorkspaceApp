'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'secondary' | 'outline' | 'ghost' | 'danger';
  size?: 'sm' | 'md' | 'lg' | 'icon';
}

const variantStyles: Record<NonNullable<ButtonProps['variant']>, string> = {
  primary: 'bg-[var(--accent)] text-[var(--accent-foreground)] border border-transparent hover:opacity-90 shadow-soft',
  secondary: 'bg-[var(--surface-elevated)] text-[var(--ink)] border border-[var(--border)] hover:bg-[var(--surface-subtle)]',
  outline: 'bg-[var(--surface)] text-[var(--ink)] border border-[var(--border)] hover:bg-[var(--surface-elevated)]',
  ghost: 'bg-transparent text-[var(--ink-muted)] border border-transparent hover:bg-[var(--surface-elevated)] hover:text-[var(--ink)]',
  danger: 'bg-rose-600 text-white border border-transparent hover:bg-rose-700',
};

const sizeStyles: Record<NonNullable<ButtonProps['size']>, string> = {
  sm: 'min-h-[44px] sm:min-h-[38px] px-3 py-1.5 text-xs',
  md: 'min-h-[44px] px-4 py-2 text-sm',
  lg: 'min-h-[46px] px-5 py-2.5 text-sm',
  icon: 'min-h-[44px] min-w-[44px] p-2',
};

export function Button({
  variant = 'primary',
  size = 'md',
  className,
  children,
  ...props
}: ButtonProps) {
  return (
    <button
      {...props}
      className={cn(
        'adam-interactive inline-flex items-center justify-center gap-2 rounded-[var(--radius-control)] font-semibold tracking-tight disabled:pointer-events-none disabled:opacity-50',
        variantStyles[variant],
        sizeStyles[size],
        className,
      )}
    >
      {children}
    </button>
  );
}
