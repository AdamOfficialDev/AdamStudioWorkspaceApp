'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface TabItem {
  value: string;
  label: string;
}

export interface TabsProps {
  value: string;
  onChange: (value: string) => void;
  items: TabItem[];
  className?: string;
}

export function Tabs({ value, onChange, items, className }: TabsProps) {
  return (
    <div
      role="tablist"
      className={cn(
        'inline-flex flex-wrap items-center gap-1 rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface-elevated)] p-1',
        className,
      )}
    >
      {items.map((item) => {
        const active = item.value === value;
        return (
          <button
            key={item.value}
            type="button"
            role="tab"
            aria-selected={active}
            onClick={() => onChange(item.value)}
            className={cn(
              'adam-interactive min-h-[44px] sm:min-h-[36px] rounded-lg px-3 py-1.5 text-xs font-semibold',
              active
                ? 'bg-[var(--surface)] text-[var(--ink)] shadow-soft'
                : 'text-[var(--ink-muted)] hover:text-[var(--ink)]',
            )}
          >
            {item.label}
          </button>
        );
      })}
    </div>
  );
}
